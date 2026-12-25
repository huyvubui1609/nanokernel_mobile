package io.nanokernel.core

import android.content.Context
import android.graphics.Color
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.app.ComponentActivity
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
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
    fun `the WebView is transparent while loading and white once the entry page finished`() {
        val c = container()
        assertEquals(Color.TRANSPARENT, shadowOf(c.containerView as WebView).backgroundColor)

        c.finishLoading()

        assertEquals(Color.WHITE, shadowOf(c.containerView as WebView).backgroundColor)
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
    fun `a host stopped while the entry page loads gets the app in Background once the page has finished`() {
        val c = container()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        host.get().setContentView(c.containerView)
        host.get().lifecycle.addObserver(MiniAppLifecycleObserver(c, CoroutineScope(Dispatchers.Unconfined)))

        host.pause().stop() // Home or screen off before the page finished: Launching cannot take the hide
        assertEquals(MiniAppState.Launching, c.currentState)
        assertFalse(c.isForeground)
        c.finishLoading()

        assertEquals(MiniAppState.Background, c.currentState)
        assertEquals(listOf("onAppLaunch", "onAppShow", "onAppHide"), router.events.map { it.first })

        host.restart().start().resume()
        assertEquals(MiniAppState.Visible, c.currentState)
        assertTrue(c.isForeground)
    }

    @Test
    fun `an observer added after the host paused still sends the loading app to Background`() {
        val c = container()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().pause()

        // The launch call returned after Home was pressed, so this observer never sees an onPause.
        host.get().lifecycle.addObserver(MiniAppLifecycleObserver(c, CoroutineScope(Dispatchers.Unconfined)))
        assertFalse(c.isForeground)
        c.finishLoading()
        assertEquals(MiniAppState.Background, c.currentState)

        host.resume()
        assertEquals(MiniAppState.Visible, c.currentState)
    }

    @Test
    fun `an observer added after the host stopped still sends the loading app to Background`() {
        val c = container()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().pause().stop()

        // In CREATED state LifecycleRegistry replays onCreate only (not onStart).
        host.get().lifecycle.addObserver(MiniAppLifecycleObserver(c, CoroutineScope(Dispatchers.Unconfined)))
        assertFalse(c.isForeground)
        c.finishLoading()
        assertEquals(MiniAppState.Background, c.currentState)

        host.restart().start().resume()
        assertEquals(MiniAppState.Visible, c.currentState)
    }

    @Test
    fun `an observer added after the host stopped hides a visible app immediately`() {
        val c = container().apply { finishLoading() }
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().pause().stop()

        host.get().lifecycle.addObserver(MiniAppLifecycleObserver(c, CoroutineScope(Dispatchers.Unconfined)))

        assertEquals(MiniAppState.Background, c.currentState)
        assertFalse(c.isForeground)
    }

    @Test
    fun `a host that is back before the entry page finishes keeps the app Visible`() {
        val c = container()
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        host.get().lifecycle.addObserver(MiniAppLifecycleObserver(c, CoroutineScope(Dispatchers.Unconfined)))

        host.pause().resume()
        assertTrue(c.isForeground)
        c.finishLoading()

        assertEquals(MiniAppState.Visible, c.currentState)
        assertEquals(listOf("onAppLaunch", "onAppShow"), router.events.map { it.first })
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
