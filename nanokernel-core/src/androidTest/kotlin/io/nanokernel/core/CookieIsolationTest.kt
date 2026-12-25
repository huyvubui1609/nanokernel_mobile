package io.nanokernel.core

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nanokernel.bridge.transport.MiniAppOrigin
import io.nanokernel.core.loader.createMiniAppAssetLoader
import io.nanokernel.core.view.NanoKernelWebViewClient
import io.nanokernel.core.view.hardenWebView
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** SDD 3.1 cookie edge: a cookie app A scopes to the parent domain must not reach app B. Real Chromium only. */
@RunWith(AndroidJUnit4::class)
class CookieIsolationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val webViews = mutableListOf<WebView>()

    @After
    fun tearDown() {
        instrumentation.runOnMainSync {
            webViews.forEach { it.destroy() }
            CookieManager.getInstance().removeAllCookies(null)
        }
    }

    private fun open(appId: String): WebView {
        val assets = File(context.cacheDir, "cookie-test/$appId").apply {
            mkdirs()
            resolve("index.html").writeText("<html><body>$appId</body></html>")
        }
        val loaded = CountDownLatch(1)
        lateinit var webView: WebView
        instrumentation.runOnMainSync {
            webView = WebView(context).also(webViews::add)
            hardenWebView(webView)
            webView.webViewClient = NanoKernelWebViewClient(appId, createMiniAppAssetLoader(appId, assets), emptyList()) {
                loaded.countDown()
            }
            webView.loadUrl(MiniAppOrigin.of(appId) + "/index.html")
        }
        check(loaded.await(10, TimeUnit.SECONDS)) { "$appId did not load" }
        return webView
    }

    private fun WebView.eval(script: String): String {
        val done = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync { evaluateJavascript(script) { result = it; done.countDown() } }
        check(done.await(5, TimeUnit.SECONDS)) { "script timed out" }
        return JSONArray("[$result]").getString(0) // unquote the JSON string result
    }

    @Test
    fun parentDomainCookieFromAppADoesNotReachAppB() {
        val a = open("app.a")
        a.eval("document.cookie = 'shared=1; Domain=${MiniAppOrigin.PARENT_DOMAIN}; Path=/'; document.cookie = 'own=1; Path=/'; ''")

        // Control: cookies work on A's origin, so an empty jar on B is meaningful.
        assertEquals("own=1", a.eval("document.cookie").split("; ").first { it.startsWith("own=") })

        val b = open("app.b")
        val seenByB = b.eval("document.cookie")
        assertFalse("app B sees: $seenByB", seenByB.contains("shared=1") || seenByB.contains("own=1"))
        assertFalse(CookieManager.getInstance().getCookie(MiniAppOrigin.of("app.b")).orEmpty().contains("shared=1"))
    }
}
