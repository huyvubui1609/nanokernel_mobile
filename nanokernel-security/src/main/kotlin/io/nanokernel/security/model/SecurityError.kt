package io.nanokernel.security.model

sealed class SecurityError {
    data object InvalidSignature : SecurityError()
    data object MalformedPublicKey : SecurityError()
    data object DigestMismatch : SecurityError()
    data class ExecutionError(val message: String, val cause: Throwable? = null) : SecurityError()
}
