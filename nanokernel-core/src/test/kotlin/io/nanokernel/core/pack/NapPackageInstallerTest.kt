package io.nanokernel.core.pack

import io.nanokernel.security.crypto.Ed25519CryptoVerifier
import io.nanokernel.security.model.NanoResult
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NapPackageInstallerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val verifier = Ed25519CryptoVerifier()
    private lateinit var privateKey: Ed25519PrivateKeyParameters
    private lateinit var publicKey: ByteArray
    private lateinit var appsRoot: File
    private lateinit var installer: NapPackageInstaller

    private val assets = mapOf(
        "index.html" to "<html>coffee</html>".toByteArray(),
        "js/app.js" to "console.log(1)".toByteArray()
    )

    @Before
    fun setUp() {
        val generator = Ed25519KeyPairGenerator().apply { init(Ed25519KeyGenerationParameters(SecureRandom())) }
        val keyPair = generator.generateKeyPair()
        privateKey = keyPair.private as Ed25519PrivateKeyParameters
        publicKey = (keyPair.public as Ed25519PublicKeyParameters).encoded
        appsRoot = File(tempFolder.root, "nanokernel/apps")
        installer = NapPackageInstaller(appsRoot)
    }

    @Test
    fun `installs signed package into appId version directory`() {
        val result = installer.install(buildPackage(), publicKey)

        assertTrue(result is NanoResult.Success)
        val installed = (result as NanoResult.Success).data
        assertEquals("com.demo.coffee", installed.manifest.appId)
        assertEquals(listOf("scope.location"), installed.manifest.permissions)
        assertEquals(File(appsRoot, "com.demo.coffee/1.0.0").canonicalPath, installed.installDir.canonicalPath)
        assertEquals("console.log(1)", File(installed.assetsDir, "js/app.js").readText())
        assertEquals(listOf("1.0.0"), File(appsRoot, "com.demo.coffee").list()?.toList())
    }

    @Test
    fun `rejects package signed by another key without writing to disk`() {
        val otherKey = Ed25519KeyPairGenerator().apply { init(Ed25519KeyGenerationParameters(SecureRandom())) }
            .generateKeyPair().private as Ed25519PrivateKeyParameters

        val result = installer.install(buildPackage(signingKey = otherKey), publicKey)

        assertEquals(PackageInstallError.SignatureInvalid, (result as NanoResult.Error).error)
        assertFalse(appsRoot.exists())
    }

    @Test
    fun `rejects tampered asset without writing to disk`() {
        val tampered = assets + ("js/app.js" to "steal()".toByteArray())

        val result = installer.install(buildPackage(packedAssets = tampered), publicKey)

        assertEquals(PackageInstallError.AssetDigestMismatch, (result as NanoResult.Error).error)
        assertFalse(appsRoot.exists())
    }

    @Test
    fun `rejects zip slip and unexpected root entries before verification`() {
        val slip = installer.install(buildPackage(extra = "assets/../../evil.sh" to "x"), publicKey)
        val root = installer.install(buildPackage(extra = "evil.sh" to "x"), publicKey)

        assertEquals(PackageInstallError.UnexpectedEntry("assets/../../evil.sh"), (slip as NanoResult.Error).error)
        assertEquals(PackageInstallError.UnexpectedEntry("evil.sh"), (root as NanoResult.Error).error)
        assertFalse(appsRoot.exists())
    }

    @Test
    fun `rejects duplicate manifest entry`() {
        // ZipOutputStream refuses duplicate names, so rename a placeholder entry in the raw bytes.
        val bytes = buildPackage(extra = "manifest.jsoX" to "{}")
        val patched = String(bytes, Charsets.ISO_8859_1).replace("manifest.jsoX", "manifest.json")
            .toByteArray(Charsets.ISO_8859_1)

        val result = installer.install(patched, publicKey)

        assertEquals(PackageInstallError.DuplicateEntry("manifest.json"), (result as NanoResult.Error).error)
    }

    @Test
    fun `rejects signed manifest with unsafe appId`() {
        val result = installer.install(buildPackage(appId = "../escape"), publicKey)

        assertTrue((result as NanoResult.Error).error is PackageInstallError.ManifestInvalid)
        assertFalse(appsRoot.exists())
    }

    @Test
    fun `isSafeRelativePath rejects newlines so assetDigest framing cannot be spoofed`() {
        assertFalse(MiniAppManifest.isSafeRelativePath("a\nb"))
        assertFalse(MiniAppManifest.isSafeRelativePath("a\rb"))
        assertTrue(MiniAppManifest.isSafeRelativePath("assets/index.html"))
    }

    @Test
    fun `rejects signed manifest with an unknown permission scope`() {
        val result = installer.install(buildPackage(permissions = "\"scope.location\",\"scope.contacts\""), publicKey)

        assertEquals(
            PackageInstallError.ManifestInvalid("Unknown permission scope: scope.contacts"),
            (result as NanoResult.Error).error
        )
        assertFalse(appsRoot.exists())
    }

    @Test
    fun `rejects reinstall of an existing version`() {
        installer.install(buildPackage(), publicKey)

        val result = installer.install(buildPackage(), publicKey)

        assertEquals(
            PackageInstallError.VersionAlreadyInstalled("com.demo.coffee", "1.0.0"),
            (result as NanoResult.Error).error
        )
    }

    @Test
    fun `rejects package over size cap`() {
        val small = NapPackageInstaller(appsRoot, maxUncompressedBytes = 16)

        val result = small.install(buildPackage(), publicKey)

        assertEquals(PackageInstallError.PackageTooLarge, (result as NanoResult.Error).error)
    }

    @Test
    fun `assetDigest golden values match nanopack`() {
        // Same inputs and hex as tooling/nanopack/src/nap.test.ts; a change on either side breaks both.
        assertEquals(
            "08c46bd88d9969b8486deee874dc393e7a705d531212792507cff2af376ab7e6",
            NapPackageInstaller.computeAssetDigest(assets, verifier)
        )
        val sortCase = mapOf(
            "b.txt" to "b".toByteArray(),
            "B.txt" to "B".toByteArray(),
            "caf\u00e9/x.js" to "x".toByteArray(),
            "a/b.css" to ByteArray(0)
        )
        assertEquals(
            "264e1ccee7b048e7c75cfe1eaa83da570ff0cc91d551b0b5ef7c88051ec0d4c6",
            NapPackageInstaller.computeAssetDigest(sortCase, verifier)
        )
    }

    private fun buildPackage(
        appId: String = "com.demo.coffee",
        signingKey: Ed25519PrivateKeyParameters = privateKey,
        packedAssets: Map<String, ByteArray> = assets,
        extra: Pair<String, String>? = null,
        permissions: String = "\"scope.location\""
    ): ByteArray {
        val digest = NapPackageInstaller.computeAssetDigest(assets, verifier)
        val manifest = """{"appId":"$appId","version":"1.0.0","versionCode":100,"name":"Coffee",
            |"entry":"index.html","permissions":[$permissions],"assetDigest":"$digest"}""".trimMargin()
            .toByteArray()
        val signature = Ed25519Signer().run {
            init(true, signingKey)
            val hash = verifier.computeSha256(manifest)
            update(hash, 0, hash.size)
            generateSignature()
        }

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            put("manifest.json", manifest)
            put("signature.sig", signature)
            packedAssets.forEach { (path, bytes) -> put("assets/$path", bytes) }
            extra?.let { put(it.first, it.second.toByteArray()) }
        }
        return out.toByteArray()
    }
}
