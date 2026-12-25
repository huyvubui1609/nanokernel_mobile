package io.nanokernel.bridge

import io.nanokernel.bridge.protocol.BridgeError
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import org.json.JSONObject

/**
 * Identity of the Mini-App bound to a WebView. Built by the host at bind time,
 * never read from the JS payload.
 */
data class BridgeContext(
    val appId: String,
    val containerId: String
)

/** A pre-registered action handler. Return [NanoResult.Error] for expected failures; throwing maps to -32603. */
fun interface BridgeActionHandler {
    suspend fun handle(params: JSONObject, context: BridgeContext): NanoResult<JSONObject, BridgeError>
}

/** Native push event. `targetAppId == null` means broadcast to every bound Mini-App. */
data class BridgeEvent(
    val event: String,
    val data: JSONObject,
    val targetAppId: String?
) {
    fun isFor(appId: String): Boolean = targetAppId == null || targetAppId == appId
}

interface BridgeRouter {
    /** Registers [handler] for [action]. Throws [IllegalArgumentException] if [action] is already registered. */
    fun registerHandler(action: String, handler: BridgeActionHandler): BridgeRouter

    /** Parses [requestJson], runs the handler off the caller's thread and returns the serialized response. */
    suspend fun dispatch(requestJson: String, context: BridgeContext): String

    /** All events; each binding filters with [BridgeEvent.isFor]. */
    val eventFlow: SharedFlow<BridgeEvent>

    /**
     * Pushes [event] to the Mini-App with [targetAppId]. Pass `null` only for host-wide
     * signals that every Mini-App may see (e.g. network status); never for app-private data.
     */
    suspend fun emitEvent(event: String, data: JSONObject, targetAppId: String? = null)
}

/** Dispatchers injected so tests can substitute them. */
data class BridgeDispatchers(
    val compute: CoroutineDispatcher,
    val io: CoroutineDispatcher,
    val main: CoroutineDispatcher
) {
    companion object {
        val Default = BridgeDispatchers(Dispatchers.Default, Dispatchers.IO, Dispatchers.Main)
    }
}

/** Hook for the Phase 3 PermissionBroker. Return `null` to allow, or the error to send back. */
fun interface PermissionGate {
    suspend fun check(action: String, context: BridgeContext): BridgeError?

    companion object {
        // shortcut: allow-all until Phase 3 PermissionBroker
        val AllowAll = PermissionGate { _, _ -> null }
    }
}
