package io.nanokernel.bridge.router

import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.BridgeEvent
import io.nanokernel.bridge.PermissionGate
import io.nanokernel.bridge.protocol.BridgeError
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActionRouterTest {

    private val ctx = BridgeContext(appId = "app.a", containerId = "c1")
    private val sameThread = BridgeDispatchers(Dispatchers.Unconfined, Dispatchers.Unconfined, Dispatchers.Unconfined)
    private val allowAll = PermissionGate { _, _ -> null }

    private fun request(action: String, id: String = "r1") =
        """{"jsonrpc":"2.0","id":"$id","action":"$action","params":{}}"""

    @Test
    fun `dispatches to the registered handler`() = runTest {
        val router = ActionRouter(sameThread, allowAll)
            .registerHandler("Echo.ping") { _, c -> NanoResult.Success(JSONObject().put("app", c.appId)) }
            .registerHandler("Other.noop") { _, _ -> NanoResult.Success(JSONObject()) }

        val json = JSONObject(router.dispatch(request("Echo.ping"), ctx))

        assertEquals("r1", json.getString("id"))
        assertEquals("app.a", json.getJSONObject("result").getString("app"))
        assertTrue(json.isNull("error"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `duplicate registration is rejected`() {
        ActionRouter(sameThread, allowAll)
            .registerHandler("A") { _, _ -> NanoResult.Success(JSONObject()) }
            .registerHandler("A") { _, _ -> NanoResult.Success(JSONObject()) }
    }

    @Test
    fun `unknown action returns -32601`() = runTest {
        val json = JSONObject(ActionRouter(sameThread, allowAll).dispatch(request("Nope.none"), ctx))
        assertEquals(-32601, json.getJSONObject("error").getInt("code"))
        assertTrue(json.isNull("result"))
    }

    @Test
    fun `handler error result maps to its code`() = runTest {
        val router = ActionRouter(sameThread, allowAll)
            .registerHandler("A") { _, _ -> NanoResult.Error(BridgeError.InvalidParams("bad")) }
        assertEquals(-32602, JSONObject(router.dispatch(request("A"), ctx)).getJSONObject("error").getInt("code"))
    }

    @Test
    fun `handler exception maps to -32603 without leaking text`() = runTest {
        val router = ActionRouter(sameThread, allowAll)
            .registerHandler("Boom") { _, _ -> throw IllegalStateException("secret-path /data/user/0") }

        val raw = router.dispatch(request("Boom"), ctx)
        val error = JSONObject(raw).getJSONObject("error")

        assertEquals(-32603, error.getInt("code"))
        assertEquals("Internal error", error.getString("message"))
        assertFalse(raw.contains("secret-path"))
        assertFalse(raw.contains("IllegalStateException"))
    }

    @Test
    fun `permission gate can block before the handler runs`() = runTest {
        var ran = false
        val router = ActionRouter(sameThread) { _, _ -> BridgeError.UnauthorizedAction("scope.camera") }
            .registerHandler("Camera.open") { _, _ -> ran = true; NanoResult.Success(JSONObject()) }

        val json = JSONObject(router.dispatch(request("Camera.open"), ctx))

        assertEquals(-32001, json.getJSONObject("error").getInt("code"))
        assertFalse(ran)
    }

    @Test
    fun `handler runs on the injected compute dispatcher`() {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "nk-compute") }
        val compute = executor.asCoroutineDispatcher()
        try {
            var handlerThread = ""
            val router = ActionRouter(BridgeDispatchers(compute, compute, Dispatchers.Unconfined), allowAll)
                .registerHandler("A") { _, _ ->
                    handlerThread = Thread.currentThread().name
                    NanoResult.Success(JSONObject())
                }

            runBlocking { router.dispatch(request("A"), ctx) }

            assertTrue(handlerThread, handlerThread.startsWith("nk-compute"))
            assertNotEquals(Thread.currentThread().name, handlerThread)
        } finally {
            compute.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `emitEvent reaches only the targeted app plus broadcasts`() = runTest {
        val router = ActionRouter(sameThread, allowAll)
        val received = mutableListOf<BridgeEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            router.eventFlow.filter { it.isFor("app.a") }.toList(received)
        }

        router.emitEvent("ForA", JSONObject(), "app.a")
        router.emitEvent("ForB", JSONObject(), "app.b")
        router.emitEvent("Broadcast", JSONObject(), null)
        job.cancel()

        assertEquals(listOf("ForA", "Broadcast"), received.map { it.event })
    }

    // JVM-only proxy for router overhead; the end-to-end < 5 ms budget is measured on real devices by
    // :app BridgeBenchmarkTest (BrowserStack, see docs/verification/phase4.md).
    @Test
    fun `median dispatch of a no-op handler is under 1 ms`() {
        val router = ActionRouter(BridgeDispatchers(Dispatchers.Default, Dispatchers.IO, Dispatchers.Unconfined), allowAll)
            .registerHandler("Noop.run") { _, _ -> NanoResult.Success(JSONObject()) }
        val payload = request("Noop.run")

        val samples = runBlocking {
            repeat(200) { router.dispatch(payload, ctx) } // warm-up
            List(1000) {
                val start = System.nanoTime()
                router.dispatch(payload, ctx)
                System.nanoTime() - start
            }
        }.sorted()

        val medianMs = samples[samples.size / 2] / 1_000_000.0
        assertTrue("median was $medianMs ms", medianMs < 1.0)
    }
}
