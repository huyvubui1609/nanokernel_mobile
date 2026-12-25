package io.nanokernel.security.permission

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** The closed set of capability scopes a manifest may declare. */
object PermissionScopes {
    const val CAMERA = "scope.camera"
    const val LOCATION = "scope.location"
    const val BIOMETRICS = "scope.biometrics"
    const val SECURE_STORAGE = "scope.storage.secure"

    /** Scope -> Android runtime permission, or `null` when no runtime grant exists. */
    val osPermissions: Map<String, String?> = mapOf(
        CAMERA to Manifest.permission.CAMERA,
        LOCATION to Manifest.permission.ACCESS_FINE_LOCATION,
        // USE_BIOMETRIC is an install-time (normal) permission; the host declares it, there is nothing to request.
        BIOMETRICS to null,
        SECURE_STORAGE to null
    )

    val all: Set<String> = osPermissions.keys
}

sealed class PermissionError {
    abstract val scope: String

    data class NotDeclared(override val scope: String) : PermissionError()
    data class ConsentDenied(override val scope: String) : PermissionError()
    data class OsPermissionDenied(override val scope: String) : PermissionError()
}

data class ConsentRequest(val appId: String, val scope: String, val reason: String?)

enum class ConsentDecision {
    ALLOW,
    DENY,

    /** Sheet dismissed without a choice: denies this request only and is not cached. */
    DISMISS
}

/** Host UI (e.g. a bottom sheet). May be called from any dispatcher; switch to main yourself. */
fun interface ConsentPrompter {
    suspend fun prompt(request: ConsentRequest): ConsentDecision
}

/** Host Activity runtime permission request. Returns `true` when granted. May be called from any dispatcher. */
fun interface OsPermissionRequester {
    suspend fun request(permission: String): Boolean
}

/**
 * 3-stage gate (SDD 5.1): manifest declaration, cached or prompted user consent, then the Android runtime permission.
 * [declaredScopes] comes from the verified manifest loaded by core, never from JS.
 * Consent is cached as GRANTED / DENIED per `(appId, scope)` in the private `nanokernel_consent` preferences file.
 * It is not secret, so it is not encrypted; do not store anything secret here.
 */
class PermissionBroker(
    context: Context,
    private val declaredScopes: (appId: String) -> Set<String>,
    private val prompter: ConsentPrompter,
    private val osRequester: OsPermissionRequester,
    private val io: CoroutineDispatcher = Dispatchers.IO
) {
    private val appContext = context.applicationContext
    private val store: SharedPreferences = appContext.getSharedPreferences(STORE_NAME, Context.MODE_PRIVATE)
    private val promptLocks = ConcurrentHashMap<String, Mutex>()

    suspend fun checkOrRequestPermission(
        appId: String,
        scope: String,
        promptReason: String? = null
    ): NanoResult<Unit, PermissionError> {
        if (scope !in declaredScopes(appId)) return NanoResult.Error(PermissionError.NotDeclared(scope))

        val key = key(appId, scope)
        // One lock per (appId, scope): concurrent first calls show a single prompt, the rest read its cached answer.
        val consented = promptLocks.getOrPut(key) { Mutex() }.withLock {
            when (withContext(io) { store.getString(key, null) }) {
                GRANTED -> true
                DENIED -> false
                else -> when (prompter.prompt(ConsentRequest(appId, scope, promptReason))) {
                    ConsentDecision.ALLOW -> true.also { save(key, GRANTED) }
                    ConsentDecision.DENY -> false.also { save(key, DENIED) }
                    ConsentDecision.DISMISS -> false
                }
            }
        }
        if (!consented) return NanoResult.Error(PermissionError.ConsentDenied(scope))

        val osPermission = PermissionScopes.osPermissions[scope] ?: return NanoResult.Success(Unit)
        val granted = ContextCompat.checkSelfPermission(appContext, osPermission) == PackageManager.PERMISSION_GRANTED ||
            osRequester.request(osPermission)
        return if (granted) NanoResult.Success(Unit) else NanoResult.Error(PermissionError.OsPermissionDenied(scope))
    }

    suspend fun revokePermission(appId: String, scope: String) {
        withContext(io) { store.edit().remove(key(appId, scope)).commit() }
    }

    suspend fun clearCache(appId: String) {
        val prefix = key(appId, "")
        withContext(io) {
            val editor = store.edit()
            store.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
            editor.commit()
        }
    }

    private suspend fun save(key: String, value: String) {
        withContext(io) { store.edit().putString(key, value).commit() }
    }

    // appId is a single safe path segment (validated at install), so '|' cannot appear in it.
    private fun key(appId: String, scope: String) = "$appId|$scope"

    private companion object {
        const val STORE_NAME = "nanokernel_consent"
        const val GRANTED = "GRANTED"
        const val DENIED = "DENIED"
    }
}
