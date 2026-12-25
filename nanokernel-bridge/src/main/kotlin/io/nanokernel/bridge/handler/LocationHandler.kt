package io.nanokernel.bridge.handler

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import io.nanokernel.bridge.protocol.BridgeError
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

const val LOCATION_TIMEOUT_MS = 10_000L

/** One current position fix. Injected so tests can replace the platform. */
fun interface LocationSource {
    /** `null` when no provider is enabled or none delivers a fix. May throw [SecurityException] without the OS grant. */
    suspend fun currentLocation(): Location?
}

/**
 * [LocationManagerCompat.getCurrentLocation]: `LocationManager.getCurrentLocation` on API 30+, a single update below.
 * Prefers the fused provider (API 31+), then GPS, then network.
 */
class AndroidLocationSource(context: Context) : LocationSource {
    private val appContext = context.applicationContext

    // The broker checks ACCESS_FINE_LOCATION before this runs (scope.location); a revoked grant throws SecurityException.
    @SuppressLint("MissingPermission")
    override suspend fun currentLocation(): Location? {
        val manager = appContext.getSystemService(LocationManager::class.java) ?: return null
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }
        val provider = providers.firstOrNull { it in manager.allProviders && manager.isProviderEnabled(it) } ?: return null
        return suspendCancellableCoroutine { cont ->
            val cancel = CancellationSignal()
            cont.invokeOnCancellation { cancel.cancel() }
            LocationManagerCompat.getCurrentLocation(
                manager, provider, cancel, ContextCompat.getMainExecutor(appContext)
            ) { location -> if (cont.isActive) cont.resume(location) }
        }
    }
}

/** `Location.getCurrentPosition`: no fix within [timeoutMs], no provider, or no OS grant -> -32003. */
internal suspend fun currentPosition(source: LocationSource, timeoutMs: Long): NanoResult<JSONObject, BridgeError> {
    val location = try {
        withTimeoutOrNull(timeoutMs) { source.currentLocation() ?: NO_FIX }
    } catch (e: SecurityException) {
        return NanoResult.Error(BridgeError.TargetUnavailable("location permission"))
    }
    return when (location) {
        null -> NanoResult.Error(BridgeError.TargetUnavailable("location (timeout)"))
        NO_FIX -> NanoResult.Error(BridgeError.TargetUnavailable("location provider"))
        else -> NanoResult.Success(
            JSONObject()
                .put("latitude", location.latitude)
                .put("longitude", location.longitude)
                .put("accuracy", location.accuracy.toDouble())
                .put("timestamp", location.time)
        )
    }
}

private val NO_FIX = Location("none")
