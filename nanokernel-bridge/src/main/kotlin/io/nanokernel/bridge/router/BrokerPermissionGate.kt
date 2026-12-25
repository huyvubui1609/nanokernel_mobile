package io.nanokernel.bridge.router

import io.nanokernel.bridge.PermissionGate
import io.nanokernel.bridge.protocol.BridgeError
import io.nanokernel.security.model.NanoResult
import io.nanokernel.security.permission.PermissionBroker
import io.nanokernel.security.permission.PermissionError

/**
 * Gates every action listed in [actionScopes] (e.g. [io.nanokernel.bridge.handler.CORE_ACTION_SCOPES]) through [broker]
 * for the bound [io.nanokernel.bridge.BridgeContext.appId]. Actions not in the map need no scope.
 */
fun brokerPermissionGate(broker: PermissionBroker, actionScopes: Map<String, String>) = PermissionGate { action, context ->
    val scope = actionScopes[action] ?: return@PermissionGate null
    when (val result = broker.checkOrRequestPermission(context.appId, scope)) {
        is NanoResult.Success -> null
        is NanoResult.Error -> result.error.toBridgeError()
    }
}

/** The only PermissionError -> BridgeError mapping (-32001 / -32002 / -32003). */
internal fun PermissionError.toBridgeError(): BridgeError = when (this) {
    is PermissionError.NotDeclared -> BridgeError.UnauthorizedAction(scope)
    is PermissionError.ConsentDenied -> BridgeError.ConsentDenied(scope)
    is PermissionError.OsPermissionDenied -> BridgeError.TargetUnavailable(scope)
}
