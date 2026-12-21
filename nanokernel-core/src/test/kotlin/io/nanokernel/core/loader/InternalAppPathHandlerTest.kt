package io.nanokernel.core.loader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InternalAppPathHandlerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var appDir: File
    private lateinit var handler: InternalAppPathHandler

    @Before
    fun setUp() {
        appDir = tempFolder.newFolder("app_root")
        File(appDir, "index.html").writeText("<!DOCTYPE html><html><body>Test</body></html>")
        File(appDir, "app.js").writeText("console.log('nanokernel');")

        val subDir = File(appDir, "static").apply { mkdirs() }
        File(subDir, "style.css").writeText("body { margin: 0; }")

        handler = InternalAppPathHandler(appDir)
    }

    @Test
    fun `returns 200 with text html and security headers for index html`() {
        val response = handler.handle("index.html")

        assertNotNull(response)
        assertEquals(200, response?.statusCode)
        assertEquals("text/html", response?.mimeType)
        assertEquals("UTF-8", response?.encoding)

        val headers = response?.responseHeaders
        assertNotNull(headers)
        assertTrue(headers?.containsKey("Content-Security-Policy") == true)
        assertTrue(headers?.get("Content-Security-Policy")?.contains("default-src 'self' https://nanokernel.internal") == true)
        assertEquals("nosniff", headers?.get("X-Content-Type-Options"))
        assertEquals("DENY", headers?.get("X-Frame-Options"))
        assertEquals("https://nanokernel.internal", headers?.get("Access-Control-Allow-Origin"))
    }

    @Test
    fun `returns 200 with javascript mime type for app js`() {
        val response = handler.handle("app.js")

        assertNotNull(response)
        assertEquals(200, response?.statusCode)
        assertEquals("application/javascript", response?.mimeType)
    }

    @Test
    fun `returns 200 for subpath asset`() {
        val response = handler.handle("static/style.css")

        assertNotNull(response)
        assertEquals(200, response?.statusCode)
        assertEquals("text/css", response?.mimeType)
    }

    @Test
    fun `returns 404 for non existent file`() {
        val response = handler.handle("non_existent.html")

        assertNotNull(response)
        assertEquals(404, response?.statusCode)
    }

    @Test
    fun `returns 404 and blocks path traversal attempts`() {
        val response = handler.handle("../secret.txt")

        assertNotNull(response)
        assertEquals(404, response?.statusCode)
    }
}
