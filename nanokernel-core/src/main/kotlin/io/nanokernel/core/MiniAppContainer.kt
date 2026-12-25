package io.nanokernel.core

import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.annotation.MainThread
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.BridgeRouter
import io.nanokernel.bridge.transport.BridgeTransport
import io.nanokernel.bridge.transport.BridgeTransportMode
import io.nanokernel.bridge.transport.MiniAppOrigin
import io.nanokernel.core.lifecycle.LifecycleEvent
import io.nanokernel.core.lifecycle.MiniAppState
import io.nanokernel.core.lifecycle.transition
import io.nanokernel.core.loader.createMiniAppAssetLoader
import io.nanokernel.core.pack.InstalledPackage
import io.nanokernel.core.view.NanoKernelWebViewClient
import io.nanokernel.core.view.hardenWebView
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/** One running Mini-App. Each method drives the SDD 5.2 FSM and returns [EngineError.IllegalTransition] when not allowed. */
interface MiniAppContainer {
    val appId: String
    val containerId: String
    val currentState: MiniAppState
    val containerView: View

    /**
     * True while the host shows this app: Visible, or Launching with no [hide] since. Scoped bridge actions need it
     * (SDD 5.1), so a page can call them while it loads but not once the host has left.
     */
    val isForeground: Boolean

    /** Background -> Visible, emits `onAppShow`. While Launching it only withdraws an earlier [hide]. */
    suspend fun show(): NanoResult<Unit, EngineError>

    /**
     * Visible -> Background, emits `onAppHide`. While Launching it is refused (SDD 5.2) but remembered: the app goes
     * to Background as soon as its entry page has finished, unless [show] comes first.
     */
    suspend fun hide(): NanoResult<Unit, EngineError>

    /** Emits `onAppTerminate`, then unbinds the bridge and destroys the WebView. Ends in Destroyed. */
    suspend fun terminate(): NanoResult<Unit, EngineError>
}

/**
 * Owns one hardened WebView locked to the app origin, its bridge binding and its state.
 * Construction moves Uninitialized -> Launching and loads the entry page; `onPageFinished` for the entry URL
 * moves to Visible and emits `onAppLaunch` then `onAppShow`, then applies a [hide] that arrived while loading.
 * DOM events go through [BridgeRouter.emitEvent] to this app only.
 */
class WebViewMiniAppContainer @MainThread constructor(
    context: Context,
    installed: InstalledPackage,
    private val router: BridgeRouter,
    bridgeScript: String,
    private val dispatchers: BridgeDispatchers = BridgeDispatchers.Default,
    private val terminateGraceMs: Long = TERMINATE_GRACE_MS,
    transportMode: BridgeTransportMode = BridgeTransportMode.AUTO
) : MiniAppContainer {

    override val appId: String = installed.manifest.appId
    override val containerId: String = UUID.randomUUID().toString()
    override var currentState: MiniAppState = MiniAppState.Uninitialized
        private set

    // The last thing the host asked for was hide(). Launching cannot take it, so onPageFinished applies it.
    private var hideRequested = false
    override val isForeground: Boolean
        get() = !hideRequested && (currentState == MiniAppState.Visible || currentState == MiniAppState.Launching)

    private val webView = WebView(context)
    override val containerView: View get() = webView

    private val entryUrl = "${MiniAppOrigin.of(appId)}/${installed.manifest.entry}"
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.main)
    private val binding = BridgeTransport.bind(webView, router, BridgeContext(appId, containerId), bridgeScript, dispatchers, transportMode)

    init {
        hardenWebView(webView)
        // Until the entry page has loaded, show the host surface behind the WebView and not a white flash.
        webView.setBackgroundColor(Color.TRANSPARENT)
        // Always serve the script for the tag nanopack injects; it is a no-op where the document-start script already ran.
        webView.webViewClient = NanoKernelWebViewClient(
            appId,
            createMiniAppAssetLoader(appId, installed.assetsDir, bridgeScript, installed.manifest.allowedDomains),
            installed.manifest.allowedDomains,
            ::onPageFinished
        )
        advance(LifecycleEvent.LAUNCH)
        webView.loadUrl(entryUrl)
    }

    override suspend fun show() = change(LifecycleEvent.SHOW, ON_APP_SHOW)

    override suspend fun hide() = change(LifecycleEvent.HIDE, ON_APP_HIDE)

    // NonCancellable: once Terminating, always reach Destroyed so the WebView is never leaked.
    override suspend fun terminate(): NanoResult<Unit, EngineError> = withContext(dispatchers.main + NonCancellable) {
        val started = advance(LifecycleEvent.TERMINATE)
        if (started is NanoResult.Error) return@withContext started
        emit(ON_APP_TERMINATE)
        // shortcut: fixed grace so onAppTerminate handlers can still persist via Storage.* before unbind; replace with a JS ack.
        delay(terminateGraceMs)
        binding.unbind()
        webView.stopLoading()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
        scope.cancel()
        advance(LifecycleEvent.RELEASED)
    }

    private suspend fun change(event: LifecycleEvent, domEvent: String) = withContext(dispatchers.main) {
        hideRequested = event == LifecycleEvent.HIDE
        advance(event).also { if (it is NanoResult.Success) emit(domEvent) }
    }

    private fun onPageFinished(url: String) {
        if (currentState != MiniAppState.Launching || url != entryUrl) return
        advance(LifecycleEvent.PAGE_FINISHED)
        // Back to the web default, so a page that sets no background of its own still renders on white.
        webView.setBackgroundColor(Color.WHITE)
        scope.launch {
            emit(ON_APP_LAUNCH)
            emit(ON_APP_SHOW)
            // The host was paused, or launched another app, while this page loaded: it must not stay Visible off-screen.
            if (hideRequested) hide()
        }
    }

    private fun advance(event: LifecycleEvent): NanoResult<Unit, EngineError> =
        when (val next = transition(currentState, event)) {
            is NanoResult.Success -> NanoResult.Success(Unit).also { currentState = next.data }
            is NanoResult.Error -> next
        }

    private suspend fun emit(event: String) = router.emitEvent(event, JSONObject(), targetAppId = appId)

    companion object {
        const val ON_APP_LAUNCH = "onAppLaunch"
        const val ON_APP_SHOW = "onAppShow"
        const val ON_APP_HIDE = "onAppHide"
        const val ON_APP_TERMINATE = "onAppTerminate"
        const val TERMINATE_GRACE_MS = 200L
    }
}
