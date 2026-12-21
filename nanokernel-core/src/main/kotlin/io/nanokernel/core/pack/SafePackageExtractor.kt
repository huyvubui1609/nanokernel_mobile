package io.nanokernel.core.pack

import io.nanokernel.security.model.NanoResult
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

class SafePackageExtractor : PackageExtractor {

    companion object {
        private const val BUFFER_SIZE = 8 * 1024
        private const val MANIFEST_FILE_NAME = "manifest.json"
    }

    override fun extract(
        packageStream: InputStream,
        destinationDir: File
    ): NanoResult<File, PackageExtractionError> {
        val canonicalDest = destinationDir.canonicalFile
        if (!canonicalDest.exists() && !canonicalDest.mkdirs()) {
            return NanoResult.Error(PackageExtractionError.IoError("Failed to create destination: ${canonicalDest.path}"))
        }

        var manifestFound = false

        try {
            ZipInputStream(packageStream).use { zipIn ->
                var entry: ZipEntry? = zipIn.nextEntry
                while (entry != null) {
                    val entryName = entry.name
                    if (entryName.isNotBlank() && entryName != ".") {
                        val targetFile = File(canonicalDest, entryName).canonicalFile

                        // Strict Zip Slip boundary verification
                        if (!targetFile.path.startsWith(canonicalDest.path + File.separator)) {
                            return NanoResult.Error(PackageExtractionError.ZipSlipDetected(entryName))
                        }

                        if (entry.isDirectory) {
                            if (!targetFile.exists()) targetFile.mkdirs()
                            setPrivatePermissions(targetFile, isDirectory = true)
                        } else {
                            targetFile.parentFile?.let { parent ->
                                if (!parent.exists()) parent.mkdirs()
                                setPrivatePermissions(parent, isDirectory = true)
                            }

                            FileOutputStream(targetFile).use { out ->
                                val buffer = ByteArray(BUFFER_SIZE)
                                var read: Int
                                while (zipIn.read(buffer).also { read = it } != -1) {
                                    out.write(buffer, 0, read)
                                }
                            }
                            setPrivatePermissions(targetFile, isDirectory = false)

                            if (entryName == MANIFEST_FILE_NAME || targetFile.name == MANIFEST_FILE_NAME) {
                                manifestFound = true
                            }
                        }
                    }
                    zipIn.closeEntry()
                    entry = zipIn.nextEntry
                }
            }
        } catch (e: ZipException) {
            return NanoResult.Error(PackageExtractionError.CorruptedArchive("Corrupted ZIP archive", e))
        } catch (e: IOException) {
            return NanoResult.Error(PackageExtractionError.IoError("I/O error during extraction", e))
        }

        val manifestFile = File(canonicalDest, MANIFEST_FILE_NAME)
        if (!manifestFound && !manifestFile.exists()) {
            return NanoResult.Error(PackageExtractionError.ManifestMissing())
        }

        return NanoResult.Success(canonicalDest)
    }

    private fun setPrivatePermissions(file: File, isDirectory: Boolean) {
        file.setReadable(true, true)
        file.setWritable(true, true)
        if (isDirectory) {
            file.setExecutable(true, true)
        }
    }
}
