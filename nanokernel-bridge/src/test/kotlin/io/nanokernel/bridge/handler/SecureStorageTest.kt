package io.nanokernel.bridge.handler

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

// shortcut: Robolectric has no AndroidKeyStore provider, so these tests use a software AES key per app.
// AndroidKeystoreKeys itself needs an instrumented device test (Phase 4 integration suite).
internal fun softwareKeys(): SecureKeyProvider {
    val keys = ConcurrentHashMap<String, SecretKey>()
    return SecureKeyProvider { appId -> keys.getOrPut(appId) { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() } }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecureStorageTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val sameThread = BridgeDispatchers(Dispatchers.Unconfined, Dispatchers.Unconfined, Dispatchers.Unconfined)
    private val secure = StorageHandlers(context, sameThread, "nanokernel_secure_", SecureValueCipher(softwareKeys()))
    private val appA = BridgeContext("app.a", "c1")
    private val appB = BridgeContext("app.b", "c2")

    private fun params(key: String, value: String? = null) =
        JSONObject().put("key", key).apply { if (value != null) put("value", value) }

    private fun NanoResult<JSONObject, *>.value(): Any? = (this as NanoResult.Success).data.opt("value")

    @Test
    fun `round trip returns the stored value`() = runTest {
        secure.setItem(params("card", "4111-1111"), appA)

        assertEquals("4111-1111", secure.getItem(params("card"), appA).value())
        secure.removeItem(params("card"), appA)
        assertEquals(JSONObject.NULL, secure.getItem(params("card"), appA).value())
    }

    @Test
    fun `app B cannot read app A values`() = runTest {
        secure.setItem(params("card", "a-secret"), appA)

        assertEquals(JSONObject.NULL, secure.getItem(params("card"), appB).value())
    }

    @Test
    fun `stored value is not the plaintext`() = runTest {
        secure.setItem(params("card", "a-secret"), appA)

        val raw = context.getSharedPreferences("nanokernel_secure_app.a", Context.MODE_PRIVATE).getString("card", null)
        assertNotNull(raw)
        assertFalse(raw!!.contains("a-secret"))
        // Not readable through plain Storage.* either.
        assertEquals(JSONObject.NULL, StorageHandlers(context, sameThread).getItem(params("card"), appA).value())
    }

    @Test
    fun `ciphertext moved under another key fails to decrypt`() = runTest {
        secure.setItem(params("card", "a-secret"), appA)
        val prefs = context.getSharedPreferences("nanokernel_secure_app.a", Context.MODE_PRIVATE)
        prefs.edit().putString("other", prefs.getString("card", null)).commit()

        assertTrue(runCatching { secure.getItem(params("other"), appA) }.isFailure)
    }

    @Test
    fun `key and value limits return -32602`() = runTest {
        val longKey = "k".repeat(MAX_STORAGE_KEY_CHARS + 1)
        val bigValue = "v".repeat(MAX_STORAGE_VALUE_BYTES + 1)

        listOf(
            secure.setItem(params(longKey, "v"), appA),
            secure.getItem(params(longKey), appA),
            secure.setItem(params("k", bigValue), appA),
            secure.removeItem(JSONObject(), appA)
        ).forEach { assertEquals(-32602, (it as NanoResult.Error).error.code) }
    }
}
