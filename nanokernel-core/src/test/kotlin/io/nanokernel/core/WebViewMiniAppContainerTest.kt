package io.nanokernel.core

import android.content.Context
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.lifecycle.LifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.WebViewFeature
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.nanokernel.bridge.BridgeActionHandler
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.BridgeEvent
import io.nanokernel.bridge.BridgeRouter
import io.nanokernel.bridge.transport.MiniAppOrigin
import io.nanokernel.core.lifecycle.MiniAppLifecycleObserver
import io.nanokernel.core.lifecycle.MiniAppState
import io.nanokernel.core.pack.InstalledPackage
import io.nanokernel.core.pack.MiniAppManifest
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebViewMiniAppContainerTest {

    private class RecordingRouter : BridgeRouter {
        val events = mutableListOf<Pair<String, String?>>()
        override fun registerHandler(action: String, handler: BridgeActionHandler) = this
        override suspend fun dispatch(requestJson: String, context: BridgeContext) = "{}"
        override val eventFlow: SharedFlow<BridgeEvent> = MutableSharedFlow()
        override suspend fun emitEvent(event: String, data: JSONObject, targetAppId: String?) {
            events += event to targetAppId
        }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val sameThread = BridgeDispatchers(Dispatchers.Unconfined, Dispatchers.Unconfined, Dispatchers.Unconfined)
    private val router = RecordingRouter()
    private val entryUrl = MiniAppOrigin.of("app.a") + "/index.html"

    @Before
    fun legacyWebView() {
        // Robolectric has no WebView provider: take the @JavascriptInterface transport path.
        mockkStatic(WebViewFeature::class)
        every { WebViewFeature.isFeatureSupported(any()) } returns false
    }

    @After
    fun unstub() = unmockkStatic(WebViewFeature::class)

    private fun container(): WebViewMiniAppContainer {
        val manifest = MiniAppManifest("app.a", "1.0.0", 1, "A", "index.html", emptyList(), emptyList(), "0".repeat(64))
        return WebViewMiniAppContainer(context, InstalledPackage(manifest, tempFolder.root), router, "/*js*/", sameThread, 0)
    }

    private fun WebViewMiniAppContainer.finishLoading(url: String = entryUrl) {
        val webView = containerView as WebView
        shadowOf(webView).webViewClient.onPageFinished(webView, url)
    }

    @Test
    fun `construction launches the entry page`() {
        val c = container()

        assertEquals(MiniAppState.Launching, c.currentState)
        assertEquals(entryUrl, shadowOf(c.containerView as WebView).lastLoadedUrl)
        assertTrue(router.events.isEmpty())
    }

    @Test
    fun `entry page finished emits onAppLaunch then onAppShow to this app only`() {
        val c = container()
        c.finishLoading("$entryUrl#other")
        assertEquals(MiniAppState.Launching, c.currentState)

        c.finishLoading()

        assertEquals(MiniAppState.Visible, c.currentState)
        assertEquals(listOf("onAppLaunch" to "app.a", "onAppShow" to "app.a"), router.events)
    }

    @Test
    fun `hide show and terminate emit their DOM events and end Destroyed`() = runTest {
        val c = container().apply { finishLoading() }
        val parent = FrameLayout(context).apply { addView(c.containerView) }
        router.events.clear()

        assertEquals(NanoResult.Success(Unit), c.hide())
        assertEquals(MiniAppState.Background, c.currentState)
        assertEquals(NanoResult.Success(Unit), c.show())
        assertEquals(NanoResult.Success(Unit), c.terminate())

        assertEquals(listOf("onAppHide" to "app.a", "onAppShow" to "app.a", "onAppTerminate" to "app.a"), router.events)
        assertEquals(MiniAppState.Destroyed, c.currentState)
        assertEquals(0, parent.childCount)
        assertNull(c.containerView.parent)
        assertTrue(shadowOf(c.containerView as WebView).wasDestroyCalled())
    }

    @Test
    fun `illegal calls return an error and emit nothing`() = runTest {
        val c = container()

        assertTrue(c.show() is NanoResult.Error)
        assertTrue(c.hide() is NanoResult.Error)
        c.terminate()
        router.events.clear()

        assertTrue(c.terminate() is NanoResult.Error)
        assertTrue(c.show() is NanoResult.Error)
        assertTrue(router.events.isEmpty())
    }

    @Test
    fun `lifecycle observer maps resume pause destroy`() {
        val c = container().apply { finishLoading() }
        val observer = MiniAppLifecycleObserver(c, CoroutineScope(Dispatchers.Unconfined))
        val owner = mockk<LifecycleOwner>()

        observer.onPause(owner)
        assertEquals(MiniAppState.Background, c.currentState)
        observer.onResume(owner)
        assertEquals(MiniAppState.Visible, c.currentState)
        observer.onDestroy(owner)
        assertEquals(MiniAppState.Destroyed, c.currentState)
    }
}
