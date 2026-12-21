package io.nanokernel.security.crypto

import io.nanokernel.security.model.NanoResult
import io.nanokernel.security.model.SecurityError
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.SecureRandom

class Ed25519CryptoVerifierTest {

    private lateinit var verifier: Ed25519CryptoVerifier
    private lateinit var privateKey: Ed25519PrivateKeyParameters
    private lateinit var publicKey: ByteArray
    private lateinit var digest: ByteArray
    private lateinit var signature: ByteArray

    @Before
    fun setUp() {
        verifier = Ed25519CryptoVerifier()

        val generator = Ed25519KeyPairGenerator()
        generator.init(Ed25519KeyGenerationParameters(SecureRandom()))
        val keyPair = generator.generateKeyPair()

        privateKey = keyPair.private as Ed25519PrivateKeyParameters
        publicKey = (keyPair.public as Ed25519PublicKeyParameters).encoded

        digest = verifier.computeSha256("nanokernel".toByteArray(Charsets.UTF_8))

        val signer = Ed25519Signer()
        signer.init(true, privateKey)
        signer.update(digest, 0, digest.size)
        signature = signer.generateSignature()
    }

    @Test
    fun `valid signature over valid digest returns Success true`() {
        val result = verifier.verifyEd25519(digest, signature, publicKey)

        assertTrue(result is NanoResult.Success)
        assertEquals(true, (result as NanoResult.Success).data)
    }

    @Test
    fun `tampered digest returns Success false`() {
        val tamperedDigest = digest.copyOf()
        tamperedDigest[0] = (tamperedDigest[0].toInt() xor 0xFF).toByte()

        val result = verifier.verifyEd25519(tamperedDigest, signature, publicKey)

        assertTrue(result is NanoResult.Success)
        assertEquals(false, (result as NanoResult.Success).data)
    }

    @Test
    fun `tampered signature returns Success false`() {
        val tamperedSignature = signature.copyOf()
        tamperedSignature[0] = (tamperedSignature[0].toInt() xor 0xFF).toByte()

        val result = verifier.verifyEd25519(digest, tamperedSignature, publicKey)

        assertTrue(result is NanoResult.Success)
        assertEquals(false, (result as NanoResult.Success).data)
    }

    @Test
    fun `malformed public key returns MalformedPublicKey`() {
        val shortKey = publicKey.copyOf(16)
        val longKey = publicKey + ByteArray(16)

        val shortResult = verifier.verifyEd25519(digest, signature, shortKey)
        val longResult = verifier.verifyEd25519(digest, signature, longKey)

        assertTrue(shortResult is NanoResult.Error)
        assertEquals(SecurityError.MalformedPublicKey, (shortResult as NanoResult.Error).error)
        assertTrue(longResult is NanoResult.Error)
        assertEquals(SecurityError.MalformedPublicKey, (longResult as NanoResult.Error).error)
    }

    @Test
    fun `malformed signature returns InvalidSignature`() {
        val shortSignature = signature.copyOf(32)

        val result = verifier.verifyEd25519(digest, shortSignature, publicKey)

        assertTrue(result is NanoResult.Error)
        assertEquals(SecurityError.InvalidSignature, (result as NanoResult.Error).error)
    }

    @Test
    fun `malformed digest returns DigestMismatch`() {
        val shortDigest = digest.copyOf(16)

        val result = verifier.verifyEd25519(shortDigest, signature, publicKey)

        assertTrue(result is NanoResult.Error)
        assertEquals(SecurityError.DigestMismatch, (result as NanoResult.Error).error)
    }

    @Test
    fun `computeSha256 produces exact 32-byte digest matching known vector`() {
        val emptyDigest = verifier.computeSha256(ByteArray(0))

        assertEquals(32, emptyDigest.size)
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            emptyDigest.joinToString("") { "%02x".format(it) }
        )
    }
}
