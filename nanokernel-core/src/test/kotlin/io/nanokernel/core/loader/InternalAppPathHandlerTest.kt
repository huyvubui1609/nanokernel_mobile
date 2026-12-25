package io.nanokernel.core.loader

import android.net.Uri
import io.nanokernel.bridge.transport.MiniAppOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        assertTrue(headers?.get("Content-Security-Policy")?.contains("default-src 'self';") == true)
        assertEquals("nosniff", headers?.get("X-Content-Type-Options"))
        assertEquals("DENY", headers?.get("X-Frame-Options"))
        assertNull(headers?.get("Access-Control-Allow-Origin"))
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
    fun `returns 403 and blocks path traversal attempts`() {
        val response = handler.handle("../secret.txt")

        assertNotNull(response)
        assertEquals(403, response?.statusCode)
    }

    @Test
    fun `csp blocks inline scripts`() {
        val csp = handler.handle("index.html")?.responseHeaders?.get("Content-Security-Policy")

        assertTrue(csp?.contains("script-src 'self';") == true)
    }

    @Test
    fun `asset loader serves only its own per-app https origin`() {
        val loader = createMiniAppAssetLoader("com.demo.coffee", appDir)
        val own = MiniAppOrigin.host("com.demo.coffee")
        val other = MiniAppOrigin.host("com.demo.other")

        assertEquals(200, loader.shouldInterceptRequest(Uri.parse("https://$own/index.html"))?.statusCode)
        assertNull(loader.shouldInterceptRequest(Uri.parse("https://$other/index.html")))
        assertNull(loader.shouldInterceptRequest(Uri.parse("https://nanokernel.internal/com.demo.coffee/index.html")))
        assertNull(loader.shouldInterceptRequest(Uri.parse("http://$own/index.html")))
        assertNull(loader.shouldInterceptRequest(Uri.parse("https://evil.example/index.html")))
    }

    @Test
    fun `csp connect-src adds https allowedDomains and drops values that could inject directives`() {
        val withDomains = InternalAppPathHandler(appDir, allowedDomains = listOf("API.Coffee-Express.com", "x.com; script-src *", "cdn.example"))
        val csp = withDomains.handle("index.html")?.responseHeaders?.get("Content-Security-Policy")

        assertTrue(csp!!.contains("connect-src 'self' https://api.coffee-express.com https://cdn.example;"))
        assertTrue(!csp.contains("script-src *"))
        assertTrue(handler.handle("index.html")?.responseHeaders?.get("Content-Security-Policy")!!.contains("connect-src 'self';"))
        // Error responses carry the same policy.
        assertEquals(csp, withDomains.handle("missing.html")?.responseHeaders?.get("Content-Security-Policy"))
    }

    @Test
    fun `serves bridge script fallback only when provided`() {
        assertEquals(404, handler.handle("__nanokernel/bridge.js")?.statusCode)

        val withScript = InternalAppPathHandler(appDir, "/*bridge*/")
        val response = withScript.handle("__nanokernel/bridge.js")

        assertEquals(200, response?.statusCode)
        assertEquals("application/javascript", response?.mimeType)
        assertEquals("/*bridge*/", response?.data?.bufferedReader()?.readText())
    }
}
