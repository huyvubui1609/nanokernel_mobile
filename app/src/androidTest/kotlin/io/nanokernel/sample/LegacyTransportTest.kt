package io.nanokernel.sample

import android.util.Log
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.handler.registerCoreHandlers
import io.nanokernel.bridge.router.ActionRouter
import io.nanokernel.bridge.transport.BridgeScript
import io.nanokernel.bridge.transport.BridgeTransportMode
import io.nanokernel.bridge.transport.MiniAppOrigin
import io.nanokernel.core.WebViewMiniAppContainer
import io.nanokernel.core.pack.NapPackageInstaller
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Exercises the `@JavascriptInterface` fallback transport and the `/__nanokernel/bridge.js` script path
 * (no `DOCUMENT_START_SCRIPT`) on a real WebView using [BridgeTransportMode.LEGACY_JS_INTERFACE].
 */
@RunWith(AndroidJUnit4::class)
class LegacyTransportTest {

    @get:Rule
    val activityRule = ActivityScenarioRule(SampleHostActivity::class.java)

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var container: WebViewMiniAppContainer? = null

    @After
    fun tearDown() = runBlocking {
        container?.terminate()
        container = null
    }

    @Test
    fun coffeeFixtureRoundTripsInvokeAndEventOverLegacyJsInterface() = runBlocking {
        val context = instrumentation.targetContext
        val pubKey = context.resources.openRawResource(R.raw.dev_public_key).use { it.readBytes() }
        val napBytes = context.assets.open("fixtures/coffee-shop.nap").use { it.readBytes() }
        val appsRoot = File(tempFolder.root, "apps").apply { mkdirs() }
        val installed = (NapPackageInstaller(appsRoot).install(napBytes, pubKey) as NanoResult.Success).data
        val bridgeScript = BridgeScript.load(context)

        val router = ActionRouter(BridgeDispatchers.Default) { _, _ -> null }
        registerCoreHandlers(router, context, { _, _ -> }, BridgeDispatchers.Default)

        val created = AtomicReference<WebViewMiniAppContainer>()
        val attached = CountDownLatch(1)
        activityRule.scenario.onActivity { activity ->
            val c = WebViewMiniAppContainer(
                activity,
                installed,
                router,
                bridgeScript,
                BridgeDispatchers.Default,
                terminateGraceMs = 0L,
                transportMode = BridgeTransportMode.LEGACY_JS_INTERFACE
            )
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            root.addView(c.containerView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            created.set(c)
            attached.countDown()
        }
        assertTrue("container was not attached", attached.await(10, TimeUnit.SECONDS))
        val c = created.get().also { container = it }
        val webView = c.containerView as WebView

        // Wait for `/__nanokernel/bridge.js` (loaded by the signed script tag, not DOCUMENT_START_SCRIPT) to run.
        val deadline = System.currentTimeMillis() + 20_000
        while (eval(webView, "!!(window.NanoKernel && document.readyState === 'complete')") != true) {
            check(System.currentTimeMillis() < deadline) { "legacy bridge never initialized on ${MiniAppOrigin.of(COFFEE_ID)}" }
            Thread.sleep(100)
        }
        assertEquals("https://${MiniAppOrigin.host(COFFEE_ID)}", eval(webView, "location.origin"))
        val hasOnMessage = eval(webView, "'onmessage' in window.__nanokernel_native_dispatch")
        Log.i(TAG, "legacy transport loaded; hasOnMessage=$hasOnMessage")

        // Round-trip Device.getInfo via @JavascriptInterface -> evaluateJavascript callback.
        eval(
            webView,
            """window.__legacy = null;
            NanoKernel.invoke('Device.getInfo').then(
              function (r) { window.__legacy = JSON.stringify({ result: r }); },
              function (e) { window.__legacy = JSON.stringify({ error: e }); }
            ); true"""
        )
        val invokeRaw = awaitValue(webView, "window.__legacy")
        val invokeJson = JSONObject(invokeRaw)
        assertTrue("expected Device.getInfo result, got $invokeJson", invokeJson.has("result"))
        assertEquals("0.4.0", invokeJson.getJSONObject("result").getString("kernelVersion"))

        // Round-trip targeted event via evaluateJavascript(__nanokernel_js_event) and verify isolation.
        eval(
            webView,
            """window.__ev = null; window.__other = null;
            NanoKernel.on('test.ping', function (d) { window.__ev = JSON.stringify(d); });
            NanoKernel.on('test.other', function (d) { window.__other = JSON.stringify(d); });
            true"""
        )
        router.emitEvent("test.other", JSONObject().put("leak", true), targetAppId = "other.app")
        router.emitEvent("test.ping", JSONObject().put("msg", "pong"), targetAppId = COFFEE_ID)
        val eventRaw = awaitValue(webView, "window.__ev")
        assertEquals("pong", JSONObject(eventRaw).getString("msg"))
        assertEquals(JSONObject.NULL, eval(webView, "window.__other"))
        assertNull(JSONObject(invokeRaw).optJSONObject("error"))
    }

    private fun eval(view: WebView, script: String): Any? {
        val result = AtomicReference<String>()
        val done = CountDownLatch(1)
        instrumentation.runOnMainSync {
            view.evaluateJavascript(script) { result.set(it); done.countDown() }
        }
        check(done.await(10, TimeUnit.SECONDS)) { "evaluateJavascript timed out" }
        return JSONArray("[${result.get()}]").get(0)
    }

    private fun awaitValue(view: WebView, expr: String, timeoutMs: Long = 20_000): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            (eval(view, expr) as? String)?.let { return it }
            Thread.sleep(50)
        }
        error("JS expression never became a string: $expr")
    }

    private companion object {
        const val TAG = "NanoKernelLegacy"
    }
}
