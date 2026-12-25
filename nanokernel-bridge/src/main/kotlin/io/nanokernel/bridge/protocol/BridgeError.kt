package io.nanokernel.bridge.protocol

/** Bridge failures, each carrying its JSON-RPC error code (SDD §4.1). Messages are sent to JS verbatim. */
sealed class BridgeError(val code: Int, val message: String) {
    data object ParseError : BridgeError(-32700, "Parse error")
    data class InvalidRequest(val reason: String) : BridgeError(-32600, "Invalid request: $reason")
    data class ActionNotFound(val action: String) : BridgeError(-32601, "Action not found: $action")
    data class InvalidParams(val reason: String) : BridgeError(-32602, "Invalid params: $reason")
    data object InternalError : BridgeError(-32603, "Internal error")
    data class UnauthorizedAction(val scope: String) : BridgeError(-32001, "Scope not declared: $scope")
    data class ConsentDenied(val scope: String) : BridgeError(-32002, "User consent denied: $scope")
    data class TargetUnavailable(val target: String) : BridgeError(-32003, "Target unavailable: $target")
}
