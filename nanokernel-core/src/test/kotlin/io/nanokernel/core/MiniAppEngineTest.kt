package io.nanokernel.core

import android.content.ComponentCallbacks
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.WebViewFeature
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.BridgeEvent
import io.nanokernel.bridge.protocol.BridgeError
import io.nanokernel.bridge.transport.MiniAppOrigin
import io.nanokernel.core.lifecycle.MiniAppState
import io.nanokernel.core.pack.PackageInstallError
import io.nanokernel.security.model.NanoResult
import io.nanokernel.security.permission.ConsentDecision
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MiniAppEngineTest {

    /** Application context that records component callback registration. */
    private class RecordingContext(base: Context) : ContextWrapper(base) {
        val callbacks = mutableSetOf<ComponentCallbacks>()
        override fun getApplicationContext(): Context = this
        override fun registerComponentCallbacks(callback: ComponentCallbacks) {
            callbacks += callback
        }
        override fun unregisterComponentCallbacks(callback: ComponentCallbacks) {
            callbacks -= callback
        }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context = RecordingContext(ApplicationProvider.getApplicationContext())

    private val keyPair = Ed25519KeyPairGenerator().apply { init(Ed25519KeyGenerationParameters(SecureRandom())) }.generateKeyPair()
    private val publicKey = (keyPair.public as Ed25519PublicKeyParameters).encoded
    private lateinit var engine: MiniAppEngine
    private var consentPrompts = 0

    @Before
    fun setUp() {
        // Robolectric has no WebView provider: take the @JavascriptInterface transport path.
        mockkStatic(WebViewFeature::class)
        every { WebViewFeature.isFeatureSupported(any()) } returns false
    }

    @After
    fun tearDown() = unmockkStatic(WebViewFeature::class)

    /** WebView calls must stay on the test (main) thread, so every dispatcher is the test scheduler's. */
    private fun engineTest(max: Int = 3, body: suspend TestScope.() -> Unit) = runTest {
        val onTestThread = UnconfinedTestDispatcher(testScheduler)
        engine = MiniAppEngine(
            context, { consentPrompts++; ConsentDecision.DENY }, { false }, { _, _ -> }, max,
            BridgeDispatchers(onTestThread, onTestThread, onTestThread)
        )
        body()
    }

    private suspend fun install(
        appId: String,
        version: String = "1.0.0",
        versionCode: Int = 1,
        tamper: Boolean = false,
        permissions: List<String> = emptyList()
    ) = engine.installPackage(signedPackage(appId, version, versionCode, tamper, permissions), publicKey)

    private suspend fun launch(appId: String) = (engine.launchMiniApp(appId) as NanoResult.Success).data

    private fun MiniAppContainer.finishLoading() {
        val webView = containerView as WebView
        shadowOf(webView).webViewClient.onPageFinished(webView, "${MiniAppOrigin.of(appId)}/index.html")
    }


    /** `isLightTheme` of the WebView's context is what Chromium turns into `prefers-color-scheme`. */
    private fun MiniAppContainer.usesLightTheme(): Boolean {
        val attrs = containerView.context.theme.obtainStyledAttributes(intArrayOf(android.R.attr.isLightTheme))
        return attrs.getBoolean(0, true).also { attrs.recycle() }
    }

    private fun MiniAppContainer.servedEntry(): String {
        val webView = containerView as WebView
        val request = mockk<WebResourceRequest> {
            every { url } returns Uri.parse("${MiniAppOrigin.of(appId)}/index.html")
            every { isForMainFrame } returns true
        }
        return shadowOf(webView).webViewClient.shouldInterceptRequest(webView, request)!!.data.bufferedReader().readText()
    }

    @Test
    fun `install lists the app and rejects a tampered package`() = engineTest {
        assertTrue(install("app.a") is NanoResult.Success)

        val tampered = install("app.b", tamper = true)

        assertEquals(EngineError.Install(PackageInstallError.AssetDigestMismatch), (tampered as NanoResult.Error).error)
        assertEquals(listOf("app.a"), engine.installedApps().map { it.appId })
    }

    @Test
    fun `launch picks the highest versionCode and unknown apps are NotInstalled`() = engineTest {
        install("app.a", "1.0.0", versionCode = 1)
        install("app.a", "0.9.9-hotfix", versionCode = 7)
        install("app.a", "2.0.0", versionCode = 3)

        val container = launch("app.a")

        assertEquals("v7", container.servedEntry())
        assertEquals(7, engine.installedApps().single().versionCode)
        assertEquals(EngineError.NotInstalled("app.z"), (engine.launchMiniApp("app.z") as NanoResult.Error).error)
    }

    @Test
    fun `launching hides the visible app and relaunch shows the pooled container`() = engineTest {
        install("app.a")
        install("app.b")
        val a = launch("app.a").apply { finishLoading() }

        val b = launch("app.b").apply { finishLoading() }
        assertEquals(MiniAppState.Background, a.currentState)
        assertEquals(MiniAppState.Visible, b.currentState)

        val again = launch("app.a")
        assertSame(a, again)
        assertEquals(MiniAppState.Visible, a.currentState)
        assertEquals(MiniAppState.Background, b.currentState)
    }

    @Test
    fun `terminate destroys the container and a second terminate is NotRunning`() = engineTest {
        install("app.a")
        val a = launch("app.a").apply { finishLoading() }

        assertEquals(NanoResult.Success(Unit), engine.terminateMiniApp("app.a"))
        assertEquals(MiniAppState.Destroyed, a.currentState)
        assertEquals(EngineError.NotRunning("app.a"), (engine.terminateMiniApp("app.a") as NanoResult.Error).error)
    }

    @Test
    fun `scoped actions are refused with -32003 and no prompt unless the calling app is in the foreground`() = engineTest {
        install("app.a", permissions = listOf("scope.location"))
        val a = launch("app.a")
        val caller = BridgeContext("app.a", a.containerId)
        suspend fun locate() = engine.permissionGate.check("Location.getCurrentPosition", caller)

        a.hide() // the host paused while the entry page was loading
        assertEquals(BridgeError.TargetUnavailable("app not visible"), locate())
        a.finishLoading()
        assertEquals(MiniAppState.Background, a.currentState)
        assertEquals(-32003, locate()?.code)
        assertEquals(0, consentPrompts)
        assertNull(engine.permissionGate.check("Storage.getItem", caller)) // no scope, so onAppHide can still persist

        a.show()
        assertEquals(BridgeError.ConsentDenied("scope.location"), locate()) // Visible: the broker runs and prompts
        assertEquals(1, consentPrompts)
        // Identity is the native container, so another container cannot borrow a visible app's standing.
        assertEquals(-32003, engine.permissionGate.check("Location.getCurrentPosition", BridgeContext("app.a", "other"))?.code)
    }

    @Test
    fun `a page loading in the viewport can call scoped actions before onAppLaunch`() = engineTest {
        install("app.a", permissions = listOf("scope.location"))
        val a = launch("app.a") // still Launching

        val answer = engine.permissionGate.check("Location.getCurrentPosition", BridgeContext("app.a", a.containerId))

        assertEquals(BridgeError.ConsentDenied("scope.location"), answer) // the broker ran and prompted
        assertEquals(1, consentPrompts)
    }

    @Test
    fun `scoped action hidden while consent prompt is pending returns -32003 even on Allow`() = runTest {
        val onTestThread = UnconfinedTestDispatcher(testScheduler)
        val promptShown = CompletableDeferred<Unit>()
        val decision = CompletableDeferred<ConsentDecision>()
        engine = MiniAppEngine(
            context,
            { promptShown.complete(Unit); decision.await() },
            { true },
            { _, _ -> },
            3,
            BridgeDispatchers(onTestThread, onTestThread, onTestThread)
        )
        install("app.a", permissions = listOf("scope.location"))
        val a = launch("app.a").apply { finishLoading() }

        val pending = async { engine.permissionGate.check("Location.getCurrentPosition", BridgeContext("app.a", a.containerId)) }
        promptShown.await()
        a.hide()
        decision.complete(ConsentDecision.ALLOW)

        assertEquals(BridgeError.TargetUnavailable("app not visible"), pending.await())
        assertEquals(MiniAppState.Background, a.currentState)
    }

    @Test
    fun `launching another app sends one that is still loading to Background unless it is launched again`() = engineTest {
        install("app.a", permissions = listOf("scope.location"))
        install("app.b")
        val a = launch("app.a")
        suspend fun locateFromA() = engine.permissionGate.check("Location.getCurrentPosition", BridgeContext("app.a", a.containerId))

        val b = launch("app.b") // a is still Launching and no longer in the viewport
        assertEquals(-32003, locateFromA()?.code)
        assertEquals(0, consentPrompts)
        a.finishLoading()
        assertEquals(MiniAppState.Background, a.currentState)

        engine.terminateMiniApp("app.a")
        val again = launch("app.a") // b is still Launching
        launch("app.b") // back to b before either page finished: b's hide is withdrawn, the new a gets one
        again.finishLoading()
        b.finishLoading()
        assertEquals(MiniAppState.Background, again.currentState)
        assertEquals(MiniAppState.Visible, b.currentState)
    }

    @Test
    fun `hideMiniApp keeps a visible app in the pool and terminates one that is still launching`() = engineTest {
        install("app.a")
        install("app.b")
        val a = launch("app.a").apply { finishLoading() }

        assertEquals(NanoResult.Success(Unit), engine.hideMiniApp("app.a"))
        assertEquals(MiniAppState.Background, a.currentState)
        assertEquals(listOf("app.a"), engine.runningAppIds)

        val b = launch("app.b") // Back before the entry page finished
        assertEquals(NanoResult.Success(Unit), engine.hideMiniApp("app.b"))
        assertEquals(MiniAppState.Destroyed, b.currentState)
        b.finishLoading() // a late onPageFinished must not bring it back
        assertEquals(MiniAppState.Destroyed, b.currentState)
        assertEquals(listOf("app.a"), engine.runningAppIds)
        assertEquals(EngineError.NotRunning("app.b"), (engine.hideMiniApp("app.b") as NanoResult.Error).error)
    }

    @Test
    @Config(qualifiers = "night")
    fun `in night mode the WebView context is dark so pages see prefers-color-scheme dark`() = engineTest {
        install("app.a")

        assertFalse(launch("app.a").usesLightTheme())
    }

    @Test
    fun `in day mode the WebView context is light`() = engineTest {
        install("app.a")

        assertTrue(launch("app.a").usesLightTheme())
    }

    @Test
    fun `pool full is reported when nothing can be evicted`() = engineTest(max = 1) {
        install("app.a")
        install("app.b")
        launch("app.a") // still Launching, so it is not evictable

        assertEquals(EngineError.PoolFull(1), (engine.launchMiniApp("app.b") as NanoResult.Error).error)
    }

    @Test
    fun `onTrimMemory delivered through the registered callback evicts background apps only`() = engineTest {
        install("app.a")
        install("app.b")
        val a = launch("app.a").apply { finishLoading() }
        val b = launch("app.b").apply { finishLoading() }

        context.callbacks.filterIsInstance<ComponentCallbacks2>().forEach { it.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) }
        assertEquals(MiniAppState.Background, a.currentState)

        context.callbacks.filterIsInstance<ComponentCallbacks2>().forEach { it.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) }
        advanceUntilIdle()
        assertEquals(MiniAppState.Destroyed, a.currentState)
        assertEquals(MiniAppState.Visible, b.currentState)
    }

    @Test
    fun `resetPermissions clears consent cache and emits onPermissionsReset to that app only`() = engineTest {
        install("app.a", permissions = listOf("scope.storage.secure"))
        install("app.b", permissions = listOf("scope.storage.secure"))
        val a = launch("app.a").apply { finishLoading() }
        val events = mutableListOf<BridgeEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { engine.router.eventFlow.toList(events) }

        // First call is denied and cached; second call reuses the cache without prompting.
        assertEquals(BridgeError.ConsentDenied("scope.storage.secure"), engine.permissionGate.check("SecureStorage.getItem", BridgeContext("app.a", a.containerId)))
        assertEquals(1, consentPrompts)
        assertEquals(BridgeError.ConsentDenied("scope.storage.secure"), engine.permissionGate.check("SecureStorage.getItem", BridgeContext("app.a", a.containerId)))
        assertEquals(1, consentPrompts)

        // Resetting app.b targets app.b only and must not clear app.a's cached decision.
        engine.resetPermissions("app.b")
        advanceUntilIdle()
        assertEquals(BridgeError.ConsentDenied("scope.storage.secure"), engine.permissionGate.check("SecureStorage.getItem", BridgeContext("app.a", a.containerId)))
        assertEquals(1, consentPrompts)

        engine.resetPermissions("app.a")
        advanceUntilIdle()
        assertEquals(BridgeError.ConsentDenied("scope.storage.secure"), engine.permissionGate.check("SecureStorage.getItem", BridgeContext("app.a", a.containerId)))
        assertEquals(2, consentPrompts)

        assertEquals(
            listOf(MiniAppEngine.ON_PERMISSIONS_RESET to "app.b", MiniAppEngine.ON_PERMISSIONS_RESET to "app.a"),
            events.map { it.event to it.targetAppId }
        )
        assertTrue(events.first().isFor("app.b") && !events.first().isFor("app.a"))
        collector.cancel()
    }

    @Test
    fun `shutdown unregisters callbacks and destroys every container`() = engineTest {
        install("app.a")
        val a = launch("app.a").apply { finishLoading() }
        assertTrue(engine in context.callbacks)

        engine.shutdown()

        assertTrue(engine !in context.callbacks)
        assertEquals(MiniAppState.Destroyed, a.currentState)
    }

    /** Same layout nanopack produces; the entry page body is `v{versionCode}` so tests can tell versions apart. */
    private fun signedPackage(appId: String, version: String, versionCode: Int, tamper: Boolean, permissions: List<String>): File {
        val sha = { b: ByteArray -> MessageDigest.getInstance("SHA-256").digest(b) }
        val hex = { b: ByteArray -> b.joinToString("") { "%02x".format(it) } }
        val assets = mapOf("index.html" to "v$versionCode".toByteArray())
        val listing = assets.toSortedMap().entries.joinToString("") { (p, b) -> "${hex(sha(b))}  $p\n" }
        val manifest = """{"appId":"$appId","version":"$version","versionCode":$versionCode,"name":"$appId",
            |"entry":"index.html","permissions":[${permissions.joinToString(",") { "\"$it\"" }}],
            |"assetDigest":"${hex(sha(listing.toByteArray()))}"}""".trimMargin().toByteArray()
        val signature = Ed25519Signer().run {
            init(true, keyPair.private as Ed25519PrivateKeyParameters)
            sha(manifest).let { update(it, 0, it.size) }
            generateSignature()
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            put("manifest.json", manifest)
            put("signature.sig", signature)
            assets.forEach { (p, b) -> put("assets/$p", if (tamper) "evil".toByteArray() else b) }
        }
        return tempFolder.newFile().apply { writeBytes(out.toByteArray()) }
    }
}
