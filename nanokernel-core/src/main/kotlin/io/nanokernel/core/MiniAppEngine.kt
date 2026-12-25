package io.nanokernel.core

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.handler.CORE_ACTION_SCOPES
import io.nanokernel.bridge.handler.NavigationHost
import io.nanokernel.bridge.handler.registerCoreHandlers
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
    private val router = ActionRouter(dispatchers, brokerPermissionGate(permissionBroker, CORE_ACTION_SCOPES))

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

    /** Returns the pooled container (shown again if it was in Background) or launches the latest installed version. */
    suspend fun launchMiniApp(appId: String): NanoResult<MiniAppContainer, EngineError> = withContext(dispatchers.main) {
        launchLock.withLock {
            pool.get(appId)?.let { running ->
                hideOthers(appId)
                if (running.currentState == MiniAppState.Background) running.show()
                return@withContext NanoResult.Success(running)
            }
            val installed = withContext(dispatchers.io) { latestInstalled(appId) }
                ?: return@withContext NanoResult.Error(EngineError.NotInstalled(appId))
            val script = bridgeScript ?: withContext(dispatchers.io) { BridgeScript.load(appContext) }.also { bridgeScript = it }
            hideOthers(appId)
            declaredScopes[appId] = installed.manifest.permissions.toSet()
            // shortcut: WebViews use the application context so pooled containers never leak an Activity;
            // switch to MutableContextWrapper if <select> popups or autofill need an Activity.
            pool.admit { WebViewMiniAppContainer(appContext, installed, router, script, dispatchers) }
        }
    }

    suspend fun terminateMiniApp(appId: String): NanoResult<Unit, EngineError> = withContext(dispatchers.main) {
        val container = pool.remove(appId) ?: return@withContext NanoResult.Error(EngineError.NotRunning(appId))
        container.terminate()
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

    private suspend fun hideOthers(appId: String) {
        pool.lruOrder.filter { it.appId != appId && it.currentState == MiniAppState.Visible }.forEach { it.hide() }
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
}
