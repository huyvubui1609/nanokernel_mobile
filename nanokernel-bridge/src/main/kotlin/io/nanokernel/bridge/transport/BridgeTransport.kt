package io.nanokernel.bridge.transport

import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.annotation.MainThread
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.BridgeRouter
import io.nanokernel.bridge.protocol.JSON_RPC_VERSION
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest

const val NATIVE_DISPATCH_OBJECT = "__nanokernel_native_dispatch"
internal const val JS_CALLBACK_FN = "__nanokernel_js_callback"
internal const val JS_EVENT_FN = "__nanokernel_js_event"

/**
 * Each Mini-App gets its own origin `https://{label}.internal`, so the browser isolates
 * localStorage, IndexedDB and cookies per app. `label` is the first 32 hex chars of SHA-256(appId):
 * appIds may contain dots and uppercase, which would otherwise nest hosts or collide after case folding.
 * Hosts sit directly under the reserved `.internal` TLD so every app is its own site (registrable domain):
 * Chromium treats an unknown TLD as a registry, so under a shared parent such as `nanokernel.internal`
 * a `Domain=nanokernel.internal` cookie would reach every sibling app. `Domain=internal` is a TLD and is rejected.
 */
object MiniAppOrigin {
    const val PARENT_DOMAIN = "internal"

    fun host(appId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(appId.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32) + "." + PARENT_DOMAIN
    }

    fun of(appId: String): String = "https://" + host(appId)
}

object BridgeScript {
    const val ASSET_NAME = "nanokernel_bridge.js"

    /** Path under the app origin where `:nanokernel-core` serves the script for WebViews without DOCUMENT_START_SCRIPT. */
    const val FALLBACK_PATH = "__nanokernel/bridge.js"

    /** Blocking asset read. Call off the main thread and reuse the result. */
    fun load(context: Context): String = context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
}

/** Live binding between one WebView and one Mini-App identity. */
class BridgeBinding internal constructor(private val release: () -> Unit) {
    private var released = false

    @MainThread
    fun unbind() {
        if (released) return
        released = true
        release()
    }
}

/** Selects bridge transport and script-injection path. Production always uses [AUTO]. */
enum class BridgeTransportMode {
    /** Uses `WebMessageListener` and `DOCUMENT_START_SCRIPT` when the WebView supports them. */
    AUTO,
    /** Forces `@JavascriptInterface` and `/__nanokernel/bridge.js` fallback for tests. */
    LEGACY_JS_INTERFACE
}

object BridgeTransport {

    /**
     * Binds [webView] to [router] as the Mini-App [context]. Call before the first `loadUrl`.
     * The bridge only exists on [MiniAppOrigin.of] `(context.appId)`: if the WebView navigates to another app's origin,
     * no script or listener is injected there and its messages are dropped, so identity cannot carry over.
     * The listener thread only hands the raw string to the binding scope; parsing and handlers run
     * on [BridgeDispatchers.compute] (via the router) and replies post on [BridgeDispatchers.main].
     */
    @MainThread
    fun bind(
        webView: WebView,
        router: BridgeRouter,
        context: BridgeContext,
        bridgeScript: String,
        dispatchers: BridgeDispatchers = BridgeDispatchers.Default,
        mode: BridgeTransportMode = BridgeTransportMode.AUTO
    ): BridgeBinding {
        val scope = CoroutineScope(SupervisorJob() + dispatchers.compute)
        val origin = MiniAppOrigin.of(context.appId)
        val origins = setOf(origin)
        val useWebMessage = mode == BridgeTransportMode.AUTO &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        val useDocumentStart = mode == BridgeTransportMode.AUTO &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

        fun evaluate(function: String, json: String) {
            if (isTrustedPage(webView.url, origin)) webView.evaluateJavascript(jsCall(function, json), null)
        }

        if (useWebMessage && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                webView, NATIVE_DISPATCH_OBJECT, origins, messageListener(router, context, origin, scope, dispatchers.main)
            )
        } else {
            // shortcut: @JavascriptInterface cannot see the calling frame or origin, so any frame in this WebView
            // can invoke actions; replies are only evaluated on a trusted page. Drop once minimum WebView has WEB_MESSAGE_LISTENER.
            webView.addJavascriptInterface(
                JsInterfaceEndpoint { raw ->
                    scope.launch {
                        val response = router.dispatch(raw, context)
                        withContext(dispatchers.main) { evaluate(JS_CALLBACK_FN, response) }
                    }
                },
                NATIVE_DISPATCH_OBJECT
            )
        }

        // Without DOCUMENT_START_SCRIPT the page loads `__nanokernel/bridge.js` (served by core) through the tag
        // `nanopack build` injects and signs into the entry HTML; the script is idempotent, so both paths can run.
        val scriptHandler = if (useDocumentStart && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, bridgeScript, origins)
        } else {
            null
        }

        scope.launch {
            router.eventFlow.filter { it.isFor(context.appId) }.collect { event ->
                val json = JSONObject()
                    .put("jsonrpc", JSON_RPC_VERSION)
                    .put("event", event.event)
                    .put("data", event.data)
                    .toString()
                withContext(dispatchers.main) { evaluate(JS_EVENT_FN, json) }
            }
        }

        return BridgeBinding {
            scope.cancel()
            if (scriptHandler != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                scriptHandler.remove()
            }
            if (useWebMessage && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.removeWebMessageListener(webView, NATIVE_DISPATCH_OBJECT)
            } else {
                webView.removeJavascriptInterface(NATIVE_DISPATCH_OBJECT)
            }
        }
    }

    internal fun messageListener(
        router: BridgeRouter,
        context: BridgeContext,
        origin: String,
        scope: CoroutineScope,
        main: CoroutineDispatcher
    ) = WebViewCompat.WebMessageListener { _, message, sourceOrigin, isMainFrame, replyProxy ->
        val raw = message.data
        if (!isMainFrame || sourceOrigin.toString() != origin || raw == null) return@WebMessageListener
        scope.launch {
            val response = router.dispatch(raw, context)
            withContext(main) {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) replyProxy.postMessage(response)
            }
        }
    }

    internal fun isTrustedPage(url: String?, origin: String): Boolean = url != null && url.startsWith("$origin/")

    /** Builds `window.fn("<json>")`; the payload is always a quoted JS string, never raw script. */
    internal fun jsCall(function: String, json: String): String {
        val literal = JSONObject.quote(json).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        return "window.$function($literal)"
    }
}

internal class JsInterfaceEndpoint(private val onMessage: (String) -> Unit) {
    @JavascriptInterface
    fun postMessage(payload: String) = onMessage(payload)
}
