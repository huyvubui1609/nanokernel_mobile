package io.nanokernel.security.crypto

import io.nanokernel.security.model.NanoResult
import io.nanokernel.security.model.SecurityError
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest

class Ed25519CryptoVerifier : CryptoVerifier {

    override fun verifyEd25519(
        contentDigest: ByteArray,
        signature: ByteArray,
        publicKey: ByteArray
    ): NanoResult<Boolean, SecurityError> {
        if (publicKey.size != 32) {
            return NanoResult.Error(SecurityError.MalformedPublicKey)
        }
        if (signature.size != 64) {
            return NanoResult.Error(SecurityError.InvalidSignature)
        }
        if (contentDigest.size != 32) {
            return NanoResult.Error(SecurityError.DigestMismatch)
        }

        return try {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(publicKey))
            signer.update(contentDigest, 0, contentDigest.size)
            NanoResult.Success(signer.verifySignature(signature))
        } catch (e: RuntimeException) {
            NanoResult.Error(
                SecurityError.ExecutionError(e.message ?: "Verification failed", e)
            )
        }
    }

    override fun computeSha256(data: ByteArray): ByteArray {
        return MessageDigest.getInstance("SHA-256").digest(data)
    }
}
