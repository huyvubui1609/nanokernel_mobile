package io.nanokernel.security.crypto

import io.nanokernel.security.model.NanoResult
import io.nanokernel.security.model.SecurityError

interface CryptoVerifier {
    fun verifyEd25519(
        contentDigest: ByteArray,
        signature: ByteArray,
        publicKey: ByteArray
    ): NanoResult<Boolean, SecurityError>

    fun computeSha256(data: ByteArray): ByteArray
}
