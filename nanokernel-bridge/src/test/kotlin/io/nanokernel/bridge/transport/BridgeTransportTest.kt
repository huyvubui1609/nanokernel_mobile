package io.nanokernel.bridge.transport

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewFeature
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.nanokernel.bridge.BridgeActionHandler
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeEvent
import io.nanokernel.bridge.BridgeRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BridgeTransportTest {

    private class RecordingRouter : BridgeRouter {
        val dispatched = mutableListOf<Pair<String, BridgeContext>>()
        override fun registerHandler(action: String, handler: BridgeActionHandler) = this
        override suspend fun dispatch(requestJson: String, context: BridgeContext): String {
            dispatched += requestJson to context
            return """{"reply":true}"""
        }
        override val eventFlow: SharedFlow<BridgeEvent> = MutableSharedFlow()
        override suspend fun emitEvent(event: String, data: JSONObject, targetAppId: String?) = Unit
    }

    private val ctx = BridgeContext("app.a", "c1")
    private val router = RecordingRouter()
    private val reply = mockk<JavaScriptReplyProxy>(relaxed = true)
    private val listener = BridgeTransport.messageListener(
        router, ctx, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined
    )

    @Before
    fun stubWebViewFeatures() {
        mockkStatic(WebViewFeature::class)
        every { WebViewFeature.isFeatureSupported(any()) } returns true
    }

    @After
    fun unstub() = unmockkStatic(WebViewFeature::class)

    private fun post(origin: String, isMainFrame: Boolean, data: String = "{}") =
        listener.onPostMessage(mockk<WebView>(relaxed = true), WebMessageCompat(data), Uri.parse(origin), isMainFrame, reply)

    @Test
    fun `main frame message from the bridge origin is dispatched and replied`() {
        post("https://nanokernel.internal", isMainFrame = true, data = "payload")

        assertEquals(listOf("payload" to ctx), router.dispatched)
        verify { reply.postMessage("""{"reply":true}""") }
    }

    @Test
    fun `message from a sub frame is dropped`() {
        post("https://nanokernel.internal", isMainFrame = false)

        assertTrue(router.dispatched.isEmpty())
        verify(exactly = 0) { reply.postMessage(any<String>()) }
    }

    @Test
    fun `message from another origin is dropped`() {
        listOf(
            "https://evil.example",
            "http://nanokernel.internal",
            "https://nanokernel.internal:8443",
            "https://app.nanokernel.internal"
        ).forEach { post(it, isMainFrame = true) }

        assertTrue(router.dispatched.isEmpty())
    }

    @Test
    fun `replies only evaluate on the bound app page`() {
        assertTrue(BridgeTransport.isTrustedPage("https://nanokernel.internal/app.a/index.html", "app.a"))
        assertFalse(BridgeTransport.isTrustedPage("https://nanokernel.internal/app.ab/index.html", "app.a"))
        assertFalse(BridgeTransport.isTrustedPage("https://evil.example/app.a/", "app.a"))
        assertFalse(BridgeTransport.isTrustedPage(null, "app.a"))
    }

    @Test
    fun `callback script quotes hostile payloads intact`() {
        val hostile = JSONObject().put("result", "\")</script>'\u2028\u2029").toString()

        val script = BridgeTransport.jsCall(JS_CALLBACK_FN, hostile)

        assertTrue(script.startsWith("window.__nanokernel_js_callback(\""))
        assertTrue(script.endsWith("\")"))
        assertFalse(script.contains('\u2028'))
        assertFalse(script.contains('\u2029'))
        assertFalse(script.contains("</script>"))
        val literal = script.removePrefix("window.__nanokernel_js_callback(").removeSuffix(")")
        assertEquals(hostile, JSONTokener(literal).nextValue())
    }
}
