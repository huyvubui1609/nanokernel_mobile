package io.nanokernel.bridge.handler

import android.Manifest
import android.app.Application
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.router.ActionRouter
import io.nanokernel.bridge.router.brokerPermissionGate
import io.nanokernel.security.permission.ConsentDecision
import io.nanokernel.security.permission.PermissionBroker
import io.nanokernel.security.permission.PermissionScopes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocationHandlerTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val ctx = BridgeContext("app.a", "c1")
    private val sameThread = BridgeDispatchers(Dispatchers.Unconfined, Dispatchers.Unconfined, Dispatchers.Unconfined)
    private var sourceCalls = 0

    private fun router(source: LocationSource, osGrant: Boolean = false, timeoutMs: Long = 50): ActionRouter {
        val broker = PermissionBroker(
            app,
            declaredScopes = { setOf(PermissionScopes.LOCATION) },
            prompter = { ConsentDecision.ALLOW },
            osRequester = { osGrant },
            io = Dispatchers.Unconfined
        )
        val counted = LocationSource { sourceCalls++; source.currentLocation() }
        return ActionRouter(sameThread, brokerPermissionGate(broker, CORE_ACTION_SCOPES)).also {
            registerCoreHandlers(it, app, { _, _ -> }, sameThread, softwareKeys(), counted, timeoutMs)
        }
    }

    private suspend fun ActionRouter.locate(): JSONObject = JSONObject(
        dispatch("""{"jsonrpc":"2.0","id":"1","action":"Location.getCurrentPosition","params":{}}""", ctx)
    )

    @Test
    fun `granted returns the fix`() = runTest {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val fix = Location("gps").apply {
            latitude = 10.7769
            longitude = 106.7009
            accuracy = 12f
            time = 1_700_000_000_000
        }

        val result = router({ fix }).locate().getJSONObject("result")

        assertEquals(10.7769, result.getDouble("latitude"), 0.0)
        assertEquals(106.7009, result.getDouble("longitude"), 0.0)
        assertEquals(12.0, result.getDouble("accuracy"), 0.0)
        assertEquals(1_700_000_000_000, result.getLong("timestamp"))
    }

    @Test
    fun `OS denied returns -32003 without touching the location source`() = runTest {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val error = router({ Location("gps") }, osGrant = false).locate().getJSONObject("error")

        assertEquals(-32003, error.getInt("code"))
        assertEquals(0, sourceCalls)
    }

    @Test
    fun `no fix before the timeout returns -32003`() = runTest {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val error = router({ awaitCancellation() }, timeoutMs = 20).locate().getJSONObject("error")

        assertEquals(-32003, error.getInt("code"))
        assertEquals("Target unavailable: location (timeout)", error.getString("message"))
    }

    @Test
    fun `no provider and a revoked grant also return -32003`() = runTest {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val noProvider = router({ null }).locate().getJSONObject("error")
        val revoked = router({ throw SecurityException("revoked") }).locate().getJSONObject("error")

        assertEquals(-32003, noProvider.getInt("code"))
        assertEquals(-32003, revoked.getInt("code"))
        assertFalse(revoked.getString("message").contains("revoked"))
    }
}
