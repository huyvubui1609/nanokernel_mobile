package io.nanokernel.core.view

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import io.nanokernel.bridge.transport.MiniAppOrigin
import io.nanokernel.core.loader.createMiniAppAssetLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NanoKernelWebViewClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val webView = WebView(ApplicationProvider.getApplicationContext<Context>())
    private val origin = MiniAppOrigin.of("app.a")

    private val client by lazy {
        val assets = tempFolder.newFolder("assets").apply { resolve("index.html").writeText("<html></html>") }
        NanoKernelWebViewClient("app.a", createMiniAppAssetLoader("app.a", assets), listOf("API.Coffee.com"))
    }

    private fun request(url: String, mainFrame: Boolean) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = mainFrame
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    private fun intercept(url: String, mainFrame: Boolean = false) =
        client.shouldInterceptRequest(webView, request(url, mainFrame))

    @Test
    fun `own origin navigation is allowed and served from the asset loader`() {
        assertFalse(client.shouldOverrideUrlLoading(webView, request("$origin/index.html", true)))
        assertEquals(200, intercept("$origin/index.html", mainFrame = true)?.statusCode)
        assertEquals(404, intercept("$origin/missing.js")?.statusCode)
    }

    @Test
    fun `off-origin main frame navigation is always refused`() {
        listOf("https://evil.example/", "https://api.coffee.com/", "http://${MiniAppOrigin.host("app.a")}/", "file:///sdcard/x")
            .forEach { url ->
                assertTrue(url, client.shouldOverrideUrlLoading(webView, request(url, true)))
                assertEquals(url, 403, intercept(url, mainFrame = true)?.statusCode)
            }
    }

    @Test
    fun `off-origin subresources load only from allowedDomains over https`() {
        assertNull(intercept("https://api.coffee.com/menu.json"))
        assertEquals(403, intercept("http://api.coffee.com/menu.json")?.statusCode)
        assertEquals(403, intercept("https://cdn.evil.example/x.js")?.statusCode)
        assertEquals(403, intercept("https://sub.api.coffee.com/x.js")?.statusCode)
    }

    @Test
    fun `another app's origin is blocked`() {
        val other = MiniAppOrigin.of("app.b")

        assertTrue(client.shouldOverrideUrlLoading(webView, request("$other/index.html", true)))
        assertEquals(403, intercept("$other/index.html", mainFrame = true)?.statusCode)
        assertEquals(403, intercept("$other/app.js")?.statusCode)
    }

    @Test
    fun `hardenWebView applies the SDD settings`() {
        hardenWebView(webView)

        with(webView.settings) {
            assertTrue(javaScriptEnabled)
            assertTrue(domStorageEnabled)
            assertFalse(allowFileAccess)
            assertFalse(allowContentAccess)
            assertEquals(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW, mixedContentMode)
        }
    }
}
