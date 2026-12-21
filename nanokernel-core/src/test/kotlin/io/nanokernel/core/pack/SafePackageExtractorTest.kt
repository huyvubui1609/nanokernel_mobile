package io.nanokernel.core.pack

import io.nanokernel.security.model.NanoResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SafePackageExtractorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var extractor: SafePackageExtractor
    private lateinit var targetDir: File

    @Before
    fun setUp() {
        extractor = SafePackageExtractor()
        targetDir = tempFolder.newFolder("extracted_app")
    }

    @Test
    fun `extracts valid archive containing manifest and index file`() {
        val zipBytes = createZipArchive(
            "manifest.json" to """{"appId":"demo","version":"1.0.0"}""",
            "index.html" to "<html><body>NanoKernel</body></html>"
        )

        val result = extractor.extract(ByteArrayInputStream(zipBytes), targetDir)

        assertTrue(result is NanoResult.Success)
        val extractedDir = (result as NanoResult.Success).data
        assertTrue(File(extractedDir, "manifest.json").exists())
        assertTrue(File(extractedDir, "index.html").exists())
        assertEquals("<html><body>NanoKernel</body></html>", File(extractedDir, "index.html").readText())
    }

    @Test
    fun `detects and rejects zip slip path traversal attempt`() {
        val zipBytes = createZipArchive(
            "manifest.json" to """{"appId":"demo"}""",
            "../evil.txt" to "malicious payload"
        )

        val result = extractor.extract(ByteArrayInputStream(zipBytes), targetDir)

        assertTrue(result is NanoResult.Error)
        val error = (result as NanoResult.Error).error
        assertTrue(error is PackageExtractionError.ZipSlipDetected)
        assertEquals("../evil.txt", (error as PackageExtractionError.ZipSlipDetected).entryName)
    }

    @Test
    fun `rejects archive when manifest json is missing`() {
        val zipBytes = createZipArchive(
            "index.html" to "<html><body>Missing Manifest</body></html>"
        )

        val result = extractor.extract(ByteArrayInputStream(zipBytes), targetDir)

        assertTrue(result is NanoResult.Error)
        val error = (result as NanoResult.Error).error
        assertTrue(error is PackageExtractionError.ManifestMissing)
    }

    private fun createZipArchive(vararg entries: Pair<String, String>): ByteArray {
        val byteStream = ByteArrayOutputStream()
        ZipOutputStream(byteStream).use { zipOut ->
            for ((name, content) in entries) {
                val entry = ZipEntry(name)
                zipOut.putNextEntry(entry)
                zipOut.write(content.toByteArray(Charsets.UTF_8))
                zipOut.closeEntry()
            }
        }
        return byteStream.toByteArray()
    }
}
