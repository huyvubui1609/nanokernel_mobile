package io.nanokernel.bridge.handler

import android.content.Context
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.router.ActionRouter
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CoreHandlersTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val sameThread = BridgeDispatchers(Dispatchers.Unconfined, Dispatchers.Unconfined, Dispatchers.Unconfined)
    private val storage = StorageHandlers(context, sameThread)
    private val appA = BridgeContext("app.a", "c1")
    private val appB = BridgeContext("app.b", "c2")

    private fun params(key: String, value: String? = null) =
        JSONObject().put("key", key).apply { if (value != null) put("value", value) }

    private fun NanoResult<JSONObject, *>.value(): Any? = (this as NanoResult.Success).data.opt("value")

    @Test
    fun `app B cannot read app A keys`() = runTest {
        storage.setItem(params("token", "a-secret"), appA)

        assertEquals("a-secret", storage.getItem(params("token"), appA).value())
        assertEquals(JSONObject.NULL, storage.getItem(params("token"), appB).value())
    }

    @Test
    fun `removeItem deletes the key`() = runTest {
        storage.setItem(params("k", "v"), appA)
        storage.removeItem(params("k"), appA)
        assertEquals(JSONObject.NULL, storage.getItem(params("k"), appA).value())
    }

    @Test
    fun `key and value limits return -32602`() = runTest {
        val longKey = "k".repeat(MAX_STORAGE_KEY_CHARS + 1)
        val bigValue = "v".repeat(MAX_STORAGE_VALUE_BYTES + 1)

        listOf(
            storage.setItem(params(longKey, "v"), appA),
            storage.getItem(params(longKey), appA),
            storage.setItem(params("k", bigValue), appA),
            storage.setItem(JSONObject().put("key", "k").put("value", 5), appA),
            storage.getItem(JSONObject(), appA)
        ).forEach { assertEquals(-32602, (it as NanoResult.Error).error.code) }

        assertTrue(storage.setItem(params("k".repeat(MAX_STORAGE_KEY_CHARS), "v".repeat(MAX_STORAGE_VALUE_BYTES)), appA) is NanoResult.Success)
    }

    @Test
    fun `device info exposes no hardware identifiers`() {
        val info = deviceInfo()

        assertEquals(setOf("osVersion", "sdkInt", "model", "locale", "kernelVersion"), info.keys().asSequence().toSet())
        assertEquals(KERNEL_VERSION, info.getString("kernelVersion"))
    }

    @Test
    fun `battery status reads level and charging state`() {
        val battery = context.getSystemService(BatteryManager::class.java)
        shadowOf(battery).setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 42)
        shadowOf(battery).setIsCharging(true)

        val data = (batteryStatus(context) as NanoResult.Success).data

        assertEquals(42, data.getInt("level"))
        assertTrue(data.getBoolean("isCharging"))
        assertTrue(data.has("thermalState"))
    }

    @Test
    @Config(sdk = [28])
    fun `battery status on API 28 reports UNKNOWN thermal state instead of failing`() {
        shadowOf(context.getSystemService(BatteryManager::class.java))
            .setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 42)

        val data = (batteryStatus(context) as NanoResult.Success).data

        assertEquals(42, data.getInt("level"))
        assertEquals("UNKNOWN", data.getString("thermalState"))
    }

    @Test
    fun `missing battery level returns -32003`() {
        shadowOf(context.getSystemService(BatteryManager::class.java))
            .setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, Int.MIN_VALUE)

        assertEquals(-32003, (batteryStatus(context) as NanoResult.Error).error.code)
    }

    @Test
    fun `registerCoreHandlers wires every core action`() = runTest {
        val commands = mutableListOf<NavigationCommand>()
        val router = ActionRouter(sameThread) { _, _ -> null }
        registerCoreHandlers(router, context, { cmd, _ -> commands += cmd }, sameThread, softwareKeys())

        listOf(
            "Device.getInfo", "Device.getBatteryStatus", "Storage.getItem", "Storage.setItem",
            "Storage.removeItem", "SecureStorage.getItem", "SecureStorage.setItem", "SecureStorage.removeItem",
            "Navigation.setTitle", "Navigation.closeApp"
        ).forEach { action ->
            val json = JSONObject(router.dispatch("""{"jsonrpc":"2.0","id":"1","action":"$action","params":{"title":"Hi","key":"k","value":"v"}}""", appA))
            assertFalse(action, !json.isNull("error") && json.getJSONObject("error").getInt("code") == -32601)
        }
        assertEquals(listOf(NavigationCommand.SetTitle("Hi"), NavigationCommand.CloseApp), commands)
    }
}
