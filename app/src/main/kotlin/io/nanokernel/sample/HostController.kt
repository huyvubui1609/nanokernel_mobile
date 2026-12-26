package io.nanokernel.sample

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.handler.NavigationCommand
import io.nanokernel.bridge.handler.NavigationHost
import io.nanokernel.core.EngineError
import io.nanokernel.core.MiniAppContainer
import io.nanokernel.core.MiniAppEngine
import io.nanokernel.core.pack.MiniAppManifest
import io.nanokernel.core.pack.PackageInstallError
import io.nanokernel.sample.ui.ComposeConsentPrompter
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A bundled package the engine refused, with the reason shown to the user. */
data class RejectedPackage(val fileName: String, val reason: String)

/**
 * Host state for the Compose shell: installed apps, the foreground Mini-App and its title, transient messages.
 * Owned by [SampleApplication]; every member is touched on the main thread.
 */
class HostController(
    private val context: Context,
    val prompter: ComposeConsentPrompter,
    val permissions: ActivityPermissionRequester
) : NavigationHost {

    /** Outlives every Activity, so lifecycle observers and terminate calls are never cancelled mid-way. */
    val scope = MainScope()
    val engine = MiniAppEngine(context, prompter, permissions, this)

    var loading by mutableStateOf(true)
        private set
    var apps by mutableStateOf<List<MiniAppManifest>>(emptyList())
        private set
    var rejected by mutableStateOf<List<RejectedPackage>>(emptyList())
        private set
    var foreground by mutableStateOf<MiniAppContainer?>(null)
        private set
    var launchingAppId by mutableStateOf<String?>(null)
        private set
    var online by mutableStateOf(true)
        private set
    var message by mutableStateOf<String?>(null)

    /** appIds in the engine pool (foreground or kept warm). Re-read with [refreshRunning]. */
    var running by mutableStateOf<Set<String>>(emptySet())
        private set

    // Keyed by containerId, so a title never outlives the container that set it.
    // shortcut: entries of closed containers stay (one short string per launch); prune if a host runs for days.
    private val titles = mutableStateMapOf<String, String>()

    fun titleOf(container: MiniAppContainer): String = titles[container.containerId] ?: appName(container.appId)

    /** Name from the verified manifest; never the page-set title, so a Mini-App cannot pose as another in a prompt. */
    fun appName(appId: String): String = apps.firstOrNull { it.appId == appId }?.name ?: appId

    /** Installs every `.nap` under `assets/fixtures` (the offline "download"), then lists what is installed. */
    fun start() {
        watchConnectivity()
        scope.launch {
            val trustedKey = withContext(Dispatchers.IO) {
                context.resources.openRawResource(R.raw.dev_public_key).use { it.readBytes() }
            }
            val failures = mutableListOf<RejectedPackage>()
            val fixtures = withContext(Dispatchers.IO) { context.assets.list(FIXTURES).orEmpty().filter { it.endsWith(".nap") } }
            for (name in fixtures.sorted()) {
                val file = withContext(Dispatchers.IO) {
                    File(context.cacheDir, name).also { out ->
                        context.assets.open("$FIXTURES/$name").use { input -> out.outputStream().use { input.copyTo(it) } }
                    }
                }
                val result = engine.installPackage(file, trustedKey)
                withContext(Dispatchers.IO) { file.delete() }
                val error = (result as? NanoResult.Error)?.error as? EngineError.Install ?: continue
                if (error.cause !is PackageInstallError.VersionAlreadyInstalled) failures += RejectedPackage(name, describe(error.cause))
            }
            rejected = failures
            apps = engine.installedApps()
            loading = false
        }
    }

    fun launch(app: MiniAppManifest) {
        if (launchingAppId != null) return
        launchingAppId = app.appId
        foreground?.takeIf { it.appId != app.appId }?.let { prompter.dismiss(it.appId) }
        scope.launch {
            when (val result = engine.launchMiniApp(app.appId)) {
                is NanoResult.Success -> foreground = result.data
                is NanoResult.Error -> message = describe(result.error)
            }
            launchingAppId = null
            refreshRunning()
        }
    }

    /**
     * Back with no page history: return to the launcher and keep the app warm in the pool (Background).
     * The engine terminates it instead if its entry page has not finished loading.
     */
    fun hideForeground() {
        val container = foreground ?: return
        foreground = null
        prompter.dismiss(container.appId)
        scope.launch {
            engine.hideMiniApp(container.appId)
            refreshRunning()
        }
    }

    fun closeForeground() {
        val container = foreground ?: return
        foreground = null
        close(container.appId)
    }

    /** Terminates a running Mini-App, whether it is in the foreground or kept warm in the pool. */
    fun close(appId: String) {
        prompter.dismiss(appId)
        scope.launch {
            engine.terminateMiniApp(appId)
            refreshRunning()
        }
    }

    /** Forgets every Allow and Deny the user gave [appId], tells that app, and asks again on its next use. */
    fun resetPermissions(appId: String) {
        scope.launch {
            engine.resetPermissions(appId)
            message = context.getString(R.string.permissions_reset, appName(appId))
        }
    }

    /** The pool also changes without the host asking (LRU and memory-pressure eviction), so the launcher calls this on resume. */
    fun refreshRunning() {
        running = engine.runningAppIds.toSet()
    }

    /** The Activity is going away for good; its lifecycle observer terminates the foreground container. */
    fun onHostDestroyed() {
        foreground?.let { prompter.dismiss(it.appId) }
        foreground = null
    }

    override fun onNavigation(command: NavigationCommand, context: BridgeContext) {
        when (command) {
            is NavigationCommand.SetTitle -> titles[context.containerId] = command.title
            NavigationCommand.CloseApp -> if (foreground?.appId == context.appId) closeForeground()
        }
    }

    private fun watchConnectivity() {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        fun update(caps: NetworkCapabilities?) {
            val connected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            scope.launch { online = connected }
        }
        update(manager.getNetworkCapabilities(manager.activeNetwork))
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = update(caps)
            override fun onLost(network: Network) = update(null)
        })
    }

    private fun describe(error: EngineError): String = when (error) {
        is EngineError.Install -> describe(error.cause)
        is EngineError.NotInstalled -> context.getString(R.string.error_not_installed)
        is EngineError.NotRunning -> context.getString(R.string.error_not_running)
        is EngineError.PoolFull -> context.resources.getQuantityString(
            R.plurals.error_pool_full, error.maxConcurrentInstances, error.maxConcurrentInstances
        )
        is EngineError.IllegalTransition -> context.getString(R.string.error_generic)
    }

    private fun describe(error: PackageInstallError): String = context.getString(
        when (error) {
            PackageInstallError.SignatureInvalid, PackageInstallError.SignatureMissing, is PackageInstallError.Crypto ->
                R.string.error_signature
            PackageInstallError.AssetDigestMismatch -> R.string.error_digest
            is PackageInstallError.ManifestInvalid -> R.string.error_manifest
            PackageInstallError.PackageTooLarge -> R.string.error_too_large
            is PackageInstallError.Archive, is PackageInstallError.UnexpectedEntry, is PackageInstallError.DuplicateEntry ->
                R.string.error_archive
            is PackageInstallError.IoError -> R.string.error_storage
            is PackageInstallError.VersionAlreadyInstalled -> R.string.error_generic
        }
    )

    private companion object {
        const val FIXTURES = "fixtures"
    }
}
