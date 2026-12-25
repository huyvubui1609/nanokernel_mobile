package io.nanokernel.bridge.handler

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.BridgeRouter
import io.nanokernel.bridge.protocol.BridgeError
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

const val KERNEL_VERSION = "0.2.0"
const val MAX_STORAGE_KEY_CHARS = 256
const val MAX_STORAGE_VALUE_BYTES = 64 * 1024
const val MAX_TITLE_CHARS = 256

sealed interface NavigationCommand {
    data class SetTitle(val title: String) : NavigationCommand
    data object CloseApp : NavigationCommand
}

/** Supplied by the host app; always invoked on the main dispatcher. */
fun interface NavigationHost {
    fun onNavigation(command: NavigationCommand, context: BridgeContext)
}

/** Registers every built-in action by string literal. This is the only registration path; no scanning. */
fun registerCoreHandlers(
    router: BridgeRouter,
    appContext: Context,
    navigationHost: NavigationHost,
    dispatchers: BridgeDispatchers = BridgeDispatchers.Default
) {
    val storage = StorageHandlers(appContext.applicationContext, dispatchers)
    router
        .registerHandler("Device.getInfo") { _, _ -> NanoResult.Success(deviceInfo()) }
        .registerHandler("Device.getBatteryStatus") { _, _ -> batteryStatus(appContext.applicationContext) }
        .registerHandler("Storage.getItem") { p, c -> storage.getItem(p, c) }
        .registerHandler("Storage.setItem") { p, c -> storage.setItem(p, c) }
        .registerHandler("Storage.removeItem") { p, c -> storage.removeItem(p, c) }
        .registerHandler("Navigation.setTitle") { params, ctx ->
            val title = (params.opt("title") as? String)?.takeIf { it.length <= MAX_TITLE_CHARS }
            if (title == null) {
                NanoResult.Error(BridgeError.InvalidParams("title must be a string of at most $MAX_TITLE_CHARS chars"))
            } else {
                withContext(dispatchers.main) { navigationHost.onNavigation(NavigationCommand.SetTitle(title), ctx) }
                NanoResult.Success(JSONObject())
            }
        }
        .registerHandler("Navigation.closeApp") { _, ctx ->
            withContext(dispatchers.main) { navigationHost.onNavigation(NavigationCommand.CloseApp, ctx) }
            NanoResult.Success(JSONObject())
        }
}

/** No hardware identifiers (ANDROID_ID, serial, IMEI) by design. */
internal fun deviceInfo(): JSONObject = JSONObject()
    .put("osVersion", Build.VERSION.RELEASE)
    .put("sdkInt", Build.VERSION.SDK_INT)
    .put("model", Build.MODEL)
    .put("locale", Locale.getDefault().toLanguageTag())
    .put("kernelVersion", KERNEL_VERSION)

internal fun batteryStatus(context: Context): NanoResult<JSONObject, BridgeError> {
    val battery = context.getSystemService(BatteryManager::class.java)
        ?: return NanoResult.Error(BridgeError.TargetUnavailable("battery"))
    val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    if (level !in 0..100) return NanoResult.Error(BridgeError.TargetUnavailable("battery level"))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return NanoResult.Error(BridgeError.TargetUnavailable("thermal state"))
    val power = context.getSystemService(PowerManager::class.java)
        ?: return NanoResult.Error(BridgeError.TargetUnavailable("thermal state"))
    return NanoResult.Success(
        JSONObject()
            .put("level", level)
            .put("isCharging", battery.isCharging)
            .put("thermalState", thermalName(power.currentThermalStatus))
    )
}

private fun thermalName(status: Int): String = when (status) {
    PowerManager.THERMAL_STATUS_NONE -> "NORMAL"
    PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
    PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
    PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
    PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
    PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
    PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
    else -> "UNKNOWN"
}

/** Plain per-app key/value storage: one SharedPreferences file per [BridgeContext.appId]. Secure storage is Phase 3. */
internal class StorageHandlers(private val appContext: Context, private val dispatchers: BridgeDispatchers) {

    suspend fun getItem(params: JSONObject, context: BridgeContext): NanoResult<JSONObject, BridgeError> {
        val key = validKey(params) ?: return invalidKey()
        val value = withContext(dispatchers.io) { prefs(context).getString(key, null) }
        return NanoResult.Success(JSONObject().put("value", value ?: JSONObject.NULL))
    }

    suspend fun setItem(params: JSONObject, context: BridgeContext): NanoResult<JSONObject, BridgeError> {
        val key = validKey(params) ?: return invalidKey()
        val value = params.opt("value") as? String
        if (value == null || value.toByteArray(Charsets.UTF_8).size > MAX_STORAGE_VALUE_BYTES) {
            return NanoResult.Error(BridgeError.InvalidParams("value must be a string of at most $MAX_STORAGE_VALUE_BYTES bytes"))
        }
        val saved = withContext(dispatchers.io) { prefs(context).edit().putString(key, value).commit() }
        return if (saved) NanoResult.Success(JSONObject()) else NanoResult.Error(BridgeError.InternalError)
    }

    suspend fun removeItem(params: JSONObject, context: BridgeContext): NanoResult<JSONObject, BridgeError> {
        val key = validKey(params) ?: return invalidKey()
        withContext(dispatchers.io) { prefs(context).edit().remove(key).commit() }
        return NanoResult.Success(JSONObject())
    }

    // appId is a single safe path segment, validated by MiniAppManifest at install time.
    private fun prefs(context: BridgeContext) =
        appContext.getSharedPreferences("nanokernel_storage_${context.appId}", Context.MODE_PRIVATE)

    private fun validKey(params: JSONObject): String? =
        (params.opt("key") as? String)?.takeIf { it.isNotEmpty() && it.length <= MAX_STORAGE_KEY_CHARS }

    private fun invalidKey() =
        NanoResult.Error(BridgeError.InvalidParams("key must be a non-empty string of at most $MAX_STORAGE_KEY_CHARS chars"))
}
