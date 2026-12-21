package io.nanokernel.security.model

sealed class NanoResult<out T, out E> {
    data class Success<out T>(val data: T) : NanoResult<T, Nothing>()
    data class Error<out E>(val error: E) : NanoResult<Nothing, E>()
}
