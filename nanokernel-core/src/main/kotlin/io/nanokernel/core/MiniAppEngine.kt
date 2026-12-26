package io.nanokernel.core

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.annotation.MainThread
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.PermissionGate
import io.nanokernel.bridge.handler.CORE_ACTION_SCOPES
import io.nanokernel.bridge.handler.NavigationHost
import io.nanokernel.bridge.handler.registerCoreHandlers
import io.nanokernel.bridge.protocol.BridgeError
import io.nanokernel.bridge.router.ActionRouter
import io.nanokernel.bridge.router.brokerPermissionGate
import io.nanokernel.bridge.transport.BridgeScript
import io.nanokernel.core.lifecycle.LifecycleEvent
import io.nanokernel.core.lifecycle.MiniAppState
import io.nanokernel.core.pack.InstalledPackage
import io.nanokernel.core.pack.MiniAppManifest
import io.nanokernel.core.pack.NapPackageInstaller
import io.nanokernel.core.pack.PackageInstallError
import io.nanokernel.core.pool.LruContainerPool
import io.nanokernel.security.model.NanoResult
import io.nanokernel.security.permission.ConsentPrompter
import io.nanokernel.security.permission.OsPermissionRequester
import io.nanokernel.security.permission.PermissionBroker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Engine failures. Install failures wrap [PackageInstallError] rather than duplicating its cases. */
sealed class EngineError {
    data class Install(val cause: PackageInstallError) : EngineError()
    data class NotInstalled(val appId: String) : EngineError()
    data class NotRunning(val appId: String) : EngineError()
    data class PoolFull(val maxConcurrentInstances: Int) : EngineError()
    data class IllegalTransition(val from: MiniAppState, val event: LifecycleEvent) : EngineError()
}

/**
 * Wires installer, permission broker, router and the LRU pool. One viewport: launching an app hides the visible one.
 * Registers for memory callbacks on the application context; call [shutdown] to unregister and destroy every container.
 */
class MiniAppEngine(
    context: Context,
    consentPrompter: ConsentPrompter,
    osPermissionRequester: OsPermissionRequester,
    navigationHost: NavigationHost,
    maxConcurrentInstances: Int = 3,
    private val dispatchers: BridgeDispatchers = BridgeDispatchers.Default
) : ComponentCallbacks2 {

    private val appContext = context.applicationContext
    private val appsRoot = File(appContext.filesDir, "nanokernel/apps")
    private val installer = NapPackageInstaller(appsRoot)
    private val pool = LruContainerPool(maxConcurrentInstances)
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.main)
    private val launchLock = Mutex()
    private var bridgeScript: String? = null

    // Declared scopes from each launched app's verified manifest; read by the broker on the bridge compute thread.
    private val declaredScopes = ConcurrentHashMap<String, Set<String>>()

    /** Exposed so the host can offer revoke / reset in its settings UI. */
    val permissionBroker = PermissionBroker(
        appContext, { declaredScopes[it].orEmpty() }, consentPrompter, osPermissionRequester, dispatchers.io
    )
    private val brokerGate = brokerPermissionGate(permissionBroker, CORE_ACTION_SCOPES)

    /**
     * Scoped actions are only for the app the user is looking at ([MiniAppContainer.isForeground]): Visible, or
     * still loading in the viewport. A hidden (Background) or closing app, and one whose host left while it was
     * loading, gets -32003 (TargetUnavailable) before the broker runs, so it can neither use a granted capability
     * nor raise a consent prompt over another app. Actions without a scope are not affected.
     */
    internal val permissionGate = PermissionGate { action, context ->
        if (action !in CORE_ACTION_SCOPES) {
            brokerGate.check(action, context)
        } else if (!isForeground(context)) {
            BridgeError.TargetUnavailable("app not visible")
        } else {
            // Re-check after suspending on consent or OS dialogs: the app may have been hidden while waiting.
            brokerGate.check(action, context)
                ?: if (!isForeground(context)) BridgeError.TargetUnavailable("app not visible") else null
        }
    }
    internal val router = ActionRouter(dispatchers, permissionGate)

    /** appIds of the running (pooled) Mini-Apps, least recently used first. */
    @get:MainThread
    val runningAppIds: List<String>
        get() = pool.lruOrder.filter { it.currentState != MiniAppState.Terminating }.map { it.appId }

    init {
        registerCoreHandlers(router, appContext, navigationHost, dispatchers)
        appContext.registerComponentCallbacks(this)
    }

    suspend fun installPackage(packageFile: File, trustedPublicKey: ByteArray): NanoResult<MiniAppManifest, EngineError> =
        withContext(dispatchers.io) {
            if (packageFile.length() > NapPackageInstaller.DEFAULT_MAX_UNCOMPRESSED_BYTES) {
                return@withContext NanoResult.Error(EngineError.Install(PackageInstallError.PackageTooLarge))
            }
            val bytes = try {
                packageFile.readBytes()
            } catch (e: IOException) {
                return@withContext NanoResult.Error(EngineError.Install(PackageInstallError.IoError("Cannot read package", e)))
            }
            when (val installed = installer.install(bytes, trustedPublicKey)) {
                is NanoResult.Success -> NanoResult.Success(installed.data.manifest)
                is NanoResult.Error -> NanoResult.Error(EngineError.Install(installed.error))
            }
        }

    /** Latest installed version of every app (highest versionCode), sorted by name. */
    suspend fun installedApps(): List<MiniAppManifest> = withContext(dispatchers.io) {
        appsRoot.listFiles { f -> f.isDirectory }.orEmpty()
            .mapNotNull { latestInstalled(it.name)?.manifest }
            .sortedBy { it.name }
    }

    /** Returns the pooled container (shown again if it was in Background) or launches the latest installed version. */
    suspend fun launchMiniApp(appId: String): NanoResult<MiniAppContainer, EngineError> = withContext(dispatchers.main) {
        launchLock.withLock {
            pool.get(appId)?.let { running ->
                hideOthers(appId)
                // Background becomes Visible; an app hidden while it was still Launching gets that hide withdrawn.
                if (!running.isForeground) running.show()
                return@withContext NanoResult.Success(running)
            }
            val installed = withContext(dispatchers.io) { latestInstalled(appId) }
                ?: return@withContext NanoResult.Error(EngineError.NotInstalled(appId))
            val script = bridgeScript ?: withContext(dispatchers.io) { BridgeScript.load(appContext) }.also { bridgeScript = it }
            hideOthers(appId)
            declaredScopes[appId] = installed.manifest.permissions.toSet()
            // shortcut: WebViews use the application context so pooled containers never leak an Activity;
            // switch to MutableContextWrapper if <select> popups or autofill need an Activity.
            pool.admit { WebViewMiniAppContainer(themedContext(), installed, router, script, dispatchers) }
        }
    }

    /**
     * Sends the app to Background and keeps it in the pool. An app that is still Launching cannot be hidden
     * (SDD 5.2 has no Launching -> Background), so it is terminated instead of being left to turn Visible off-screen.
     */
    suspend fun hideMiniApp(appId: String): NanoResult<Unit, EngineError> = withContext(dispatchers.main) {
        val container = pool.lruOrder.firstOrNull { it.appId == appId }
            ?: return@withContext NanoResult.Error(EngineError.NotRunning(appId))
        if (container.currentState == MiniAppState.Launching) terminateMiniApp(appId) else container.hide()
    }

    suspend fun terminateMiniApp(appId: String): NanoResult<Unit, EngineError> = withContext(dispatchers.main) {
        val container = pool.remove(appId) ?: return@withContext NanoResult.Error(EngineError.NotRunning(appId))
        container.terminate()
    }

    /** Clears cached consent decisions for [appId] and sends `onPermissionsReset` to that app only. */
    suspend fun resetPermissions(appId: String) {
        permissionBroker.clearCache(appId)
        router.emitEvent(ON_PERMISSIONS_RESET, JSONObject(), targetAppId = appId)
    }

    override fun onTrimMemory(level: Int) {
        scope.launch { pool.onTrimMemory(level) }
    }

    @Suppress("OVERRIDE_DEPRECATION") // deprecated on API 34+, still delivered on older releases
    override fun onLowMemory() {
        scope.launch { pool.evictBackground() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    suspend fun shutdown() = withContext(dispatchers.main + NonCancellable) {
        appContext.unregisterComponentCallbacks(this@MiniAppEngine)
        pool.lruOrder.forEach {
            pool.remove(it.appId)
            it.terminate()
        }
        scope.cancel()
    }

    // The pool is main-thread only and the gate runs on the bridge compute thread. lruOrder, unlike get, does not
    // count as a use, so a hidden app cannot keep itself from eviction by calling scoped actions.
    private suspend fun isForeground(context: BridgeContext): Boolean = withContext(dispatchers.main) {
        pool.lruOrder.any { it.containerId == context.containerId && it.isForeground }
    }

    // WebView reports prefers-color-scheme from its context's theme (isLightTheme), and the application context
    // always carries the platform light theme.
    // shortcut: the scheme is fixed at launch, so a pooled app keeps it across a night-mode switch until it is
    // relaunched; re-theme in onConfigurationChanged if hosts need a live switch.
    private fun themedContext(): Context {
        val night = appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return ContextThemeWrapper(
            appContext,
            if (night) android.R.style.Theme_DeviceDefault else android.R.style.Theme_DeviceDefault_Light
        )
    }

    // A Launching one cannot go to Background yet; it remembers the hide and applies it when its page has finished.
    private suspend fun hideOthers(appId: String) {
        pool.lruOrder.filter { it.appId != appId && it.isForeground }.forEach { it.hide() }
    }

    // shortcut: no package registry yet, so "latest" is the highest versionCode among installed version dirs.
    private fun latestInstalled(appId: String): InstalledPackage? {
        if ('/' in appId || !MiniAppManifest.isSafeRelativePath(appId)) return null
        return File(appsRoot, appId).listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty()
            .mapNotNull { dir -> readManifest(dir)?.takeIf { it.appId == appId }?.let { InstalledPackage(it, dir) } }
            .maxByOrNull { it.manifest.versionCode }
    }

    // The manifest on disk was verified before extraction and lives in a 0700 directory.
    private fun readManifest(dir: File): MiniAppManifest? = try {
        (MiniAppManifest.parse(File(dir, NapPackageInstaller.MANIFEST).readBytes()) as? NanoResult.Success)?.data
    } catch (e: IOException) {
        null
    }

    companion object {
        const val ON_PERMISSIONS_RESET = "onPermissionsReset"
    }
}
