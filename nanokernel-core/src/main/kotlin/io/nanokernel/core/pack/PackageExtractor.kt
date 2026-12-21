package io.nanokernel.core.pack

import io.nanokernel.security.model.NanoResult
import java.io.File
import java.io.InputStream

sealed class PackageExtractionError {
    data class ZipSlipDetected(val entryName: String) : PackageExtractionError()
    data class CorruptedArchive(val message: String, val cause: Throwable? = null) : PackageExtractionError()
    data class IoError(val message: String, val cause: Throwable? = null) : PackageExtractionError()
    data class ManifestMissing(val message: String = "manifest.json is missing in package") : PackageExtractionError()
}

interface PackageExtractor {
    fun extract(
        packageStream: InputStream,
        destinationDir: File
    ): NanoResult<File, PackageExtractionError>
}
