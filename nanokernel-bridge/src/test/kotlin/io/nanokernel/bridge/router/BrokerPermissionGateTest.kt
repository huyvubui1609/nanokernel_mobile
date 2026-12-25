package io.nanokernel.bridge.router

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.handler.CORE_ACTION_SCOPES
import io.nanokernel.security.model.NanoResult
import io.nanokernel.security.permission.ConsentDecision
import io.nanokernel.security.permission.PermissionBroker
import io.nanokernel.security.permission.PermissionScopes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrokerPermissionGateTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val ctx = BridgeContext("app.a", "c1")
    private var declared = emptySet<String>()
    private var decision = ConsentDecision.ALLOW
    private var prompts = 0

    private val broker = PermissionBroker(
        app,
        declaredScopes = { if (it == "app.a") declared else emptySet() },
        prompter = { prompts++; decision },
        osRequester = { false },
        io = Dispatchers.Unconfined
    )
    private val scopes = CORE_ACTION_SCOPES + ("Camera.capture" to PermissionScopes.CAMERA)
    private val gate = brokerPermissionGate(broker, scopes)

    @Test
    fun `each PermissionError maps to its JSON-RPC code`() = runTest {
        assertEquals(-32001, gate.check("SecureStorage.getItem", ctx)?.code)

        declared = setOf(PermissionScopes.SECURE_STORAGE, PermissionScopes.CAMERA)
        decision = ConsentDecision.DENY
        assertEquals(-32002, gate.check("SecureStorage.getItem", ctx)?.code)

        decision = ConsentDecision.ALLOW
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        assertEquals(-32003, gate.check("Camera.capture", ctx)?.code)
    }

    @Test
    fun `action without a scope bypasses the broker`() = runTest {
        assertNull(gate.check("Device.getInfo", ctx))
        assertEquals(0, prompts)
    }

    @Test
    fun `denied gated action never runs its handler`() = runTest {
        var ran = false
        val router = ActionRouter(BridgeDispatchers(Dispatchers.Unconfined, Dispatchers.Unconfined, Dispatchers.Unconfined), gate)
            .registerHandler("SecureStorage.getItem") { _, _ -> ran = true; NanoResult.Success(JSONObject()) }

        val json = JSONObject(router.dispatch("""{"jsonrpc":"2.0","id":"1","action":"SecureStorage.getItem","params":{}}""", ctx))

        assertEquals(-32001, json.getJSONObject("error").getInt("code"))
        assertFalse(ran)
    }
}
