package io.nanokernel.core.pack

import io.nanokernel.security.crypto.CryptoVerifier
import io.nanokernel.security.crypto.Ed25519CryptoVerifier
import io.nanokernel.security.model.NanoResult
import io.nanokernel.security.model.SecurityError
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

sealed class PackageInstallError {
    data class Archive(val cause: PackageExtractionError) : PackageInstallError()
    data class UnexpectedEntry(val entryName: String) : PackageInstallError()
    data class DuplicateEntry(val entryName: String) : PackageInstallError()
    data object PackageTooLarge : PackageInstallError()
    data object SignatureMissing : PackageInstallError()
    data object SignatureInvalid : PackageInstallError()
    data class Crypto(val cause: SecurityError) : PackageInstallError()
    data object AssetDigestMismatch : PackageInstallError()
    data class ManifestInvalid(val reason: String) : PackageInstallError()
    data class VersionAlreadyInstalled(val appId: String, val version: String) : PackageInstallError()
    data class IoError(val message: String, val cause: Throwable? = null) : PackageInstallError()
}

data class InstalledPackage(val manifest: MiniAppManifest, val installDir: File) {
    val assetsDir: File get() = File(installDir, NapPackageInstaller.ASSETS_PREFIX)
}

/**
 * Verifies a `.nap` archive fully in memory, then extracts it to `{appsRoot}/{appId}/{version}/`.
 *
 * Nothing touches disk until the Ed25519 signature over SHA-256(manifest.json) and the
 * manifest `assetDigest` both check out. See SDD §3.2 for the `assetDigest` algorithm.
 */
class NapPackageInstaller(
    private val appsRoot: File,
    private val verifier: CryptoVerifier = Ed25519CryptoVerifier(),
    private val extractor: PackageExtractor = SafePackageExtractor(),
    private val maxUncompressedBytes: Long = DEFAULT_MAX_UNCOMPRESSED_BYTES
) {

    companion object {
        const val MANIFEST = "manifest.json"
        const val SIGNATURE = "signature.sig"
        const val ASSETS_PREFIX = "assets/"
        // shortcut: fixed caps against zip bombs, make configurable if real Mini-Apps outgrow them
        const val DEFAULT_MAX_UNCOMPRESSED_BYTES = 32L * 1024 * 1024
        private const val MAX_ENTRIES = 4096
        private const val BUFFER_SIZE = 8 * 1024

        /** SHA-256 hex over lines `"<sha256hex(content)>  <path>\n"`, sorted by path relative to `assets/`. */
        fun computeAssetDigest(assets: Map<String, ByteArray>, verifier: CryptoVerifier): String {
            val listing = buildString {
                assets.toSortedMap().forEach { (path, bytes) ->
                    append(verifier.computeSha256(bytes).toHex()).append("  ").append(path).append('\n')
                }
            }
            return verifier.computeSha256(listing.toByteArray(Charsets.UTF_8)).toHex()
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }

    fun install(
        packageBytes: ByteArray,
        trustedPublicKey: ByteArray
    ): NanoResult<InstalledPackage, PackageInstallError> {
        if (packageBytes.size > maxUncompressedBytes) return NanoResult.Error(PackageInstallError.PackageTooLarge)

        val entries = when (val read = readEntries(packageBytes)) {
            is NanoResult.Success -> read.data
            is NanoResult.Error -> return read
        }
        val manifestBytes = entries[MANIFEST]
            ?: return NanoResult.Error(PackageInstallError.Archive(PackageExtractionError.ManifestMissing()))
        val signature = entries[SIGNATURE] ?: return NanoResult.Error(PackageInstallError.SignatureMissing)

        when (val v = verifier.verifyEd25519(verifier.computeSha256(manifestBytes), signature, trustedPublicKey)) {
            is NanoResult.Error -> return NanoResult.Error(
                if (v.error == SecurityError.InvalidSignature) PackageInstallError.SignatureInvalid
                else PackageInstallError.Crypto(v.error)
            )
            is NanoResult.Success -> if (!v.data) return NanoResult.Error(PackageInstallError.SignatureInvalid)
        }

        // Only parse the manifest after its signature is trusted.
        val manifest = when (val parsed = MiniAppManifest.parse(manifestBytes)) {
            is NanoResult.Success -> parsed.data
            is NanoResult.Error -> return NanoResult.Error(PackageInstallError.ManifestInvalid(parsed.error))
        }

        val assets = entries.filterKeys { it.startsWith(ASSETS_PREFIX) }.mapKeys { it.key.removePrefix(ASSETS_PREFIX) }
        if (computeAssetDigest(assets, verifier) != manifest.assetDigest) {
            return NanoResult.Error(PackageInstallError.AssetDigestMismatch)
        }
        if (manifest.entry !in assets) {
            return NanoResult.Error(PackageInstallError.ManifestInvalid("Entry file not found in assets: ${manifest.entry}"))
        }

        return writeVerified(packageBytes, manifest)
    }

    private fun readEntries(packageBytes: ByteArray): NanoResult<Map<String, ByteArray>, PackageInstallError> {
        val entries = HashMap<String, ByteArray>()
        var totalBytes = 0L
        try {
            ZipInputStream(ByteArrayInputStream(packageBytes)).use { zipIn ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val entry = zipIn.nextEntry ?: break
                    val name = entry.name
                    if (!isAllowedEntryName(name)) return NanoResult.Error(PackageInstallError.UnexpectedEntry(name))
                    if (entry.isDirectory) continue
                    // A second copy of a verified file could overwrite it during extraction.
                    if (name in entries) return NanoResult.Error(PackageInstallError.DuplicateEntry(name))
                    if (entries.size >= MAX_ENTRIES) return NanoResult.Error(PackageInstallError.PackageTooLarge)

                    val out = ByteArrayOutputStream()
                    while (true) {
                        val read = zipIn.read(buffer)
                        if (read == -1) break
                        totalBytes += read
                        if (totalBytes > maxUncompressedBytes) return NanoResult.Error(PackageInstallError.PackageTooLarge)
                        out.write(buffer, 0, read)
                    }
                    entries[name] = out.toByteArray()
                }
            }
        } catch (e: ZipException) {
            return NanoResult.Error(PackageInstallError.Archive(PackageExtractionError.CorruptedArchive("Corrupted ZIP archive", e)))
        } catch (e: IOException) {
            return NanoResult.Error(PackageInstallError.IoError("I/O error while reading package", e))
        }
        return NanoResult.Success(entries)
    }

    private fun isAllowedEntryName(name: String): Boolean = when {
        name == MANIFEST || name == SIGNATURE || name == ASSETS_PREFIX -> true
        !name.startsWith(ASSETS_PREFIX) -> false
        else -> MiniAppManifest.isSafeRelativePath(name.removePrefix(ASSETS_PREFIX).removeSuffix("/"))
    }

    private fun writeVerified(
        packageBytes: ByteArray,
        manifest: MiniAppManifest
    ): NanoResult<InstalledPackage, PackageInstallError> {
        val appDir = File(appsRoot, manifest.appId)
        val target = File(appDir, manifest.version)
        if (target.exists()) {
            return NanoResult.Error(PackageInstallError.VersionAlreadyInstalled(manifest.appId, manifest.version))
        }
        // shortcut: no package registry marks the active version yet, the Phase 3 engine owns that
        val staging = File(appDir, ".staging-${manifest.version}-${System.nanoTime()}")

        return when (val extracted = extractor.extract(ByteArrayInputStream(packageBytes), staging)) {
            is NanoResult.Error -> {
                staging.deleteRecursively()
                NanoResult.Error(PackageInstallError.Archive(extracted.error))
            }
            is NanoResult.Success -> {
                SafePackageExtractor.setPrivatePermissions(appsRoot, isDirectory = true)
                SafePackageExtractor.setPrivatePermissions(appDir, isDirectory = true)
                if (staging.renameTo(target)) {
                    NanoResult.Success(InstalledPackage(manifest, target))
                } else {
                    staging.deleteRecursively()
                    NanoResult.Error(PackageInstallError.IoError("Failed to move package into ${target.path}"))
                }
            }
        }
    }
}
