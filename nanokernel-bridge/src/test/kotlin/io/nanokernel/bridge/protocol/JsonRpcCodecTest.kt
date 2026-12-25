package io.nanokernel.bridge.protocol

import io.nanokernel.security.model.NanoResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JsonRpcCodecTest {

    private fun rejection(raw: String): RequestRejection =
        when (val r = JsonRpcCodec.parseRequest(raw)) {
            is NanoResult.Error -> r.error
            is NanoResult.Success -> throw AssertionError("expected rejection for $raw")
        }

    @Test
    fun `valid request round-trips`() {
        val raw = """{"jsonrpc":"2.0","id":"r1","action":"Device.getInfo","params":{"a":1}}"""
        val request = (JsonRpcCodec.parseRequest(raw) as NanoResult.Success).data

        assertEquals("r1", request.id)
        assertEquals("Device.getInfo", request.action)
        assertEquals(1, request.params.getInt("a"))
    }

    @Test
    fun `missing params defaults to empty object`() {
        val raw = """{"jsonrpc":"2.0","id":"r1","action":"A"}"""
        val request = (JsonRpcCodec.parseRequest(raw) as NanoResult.Success).data
        assertEquals(0, request.params.length())
    }

    @Test
    fun `malformed json is a parse error`() {
        val r = rejection("""{"jsonrpc":"2.0",""")
        assertEquals(-32700, r.error.code)
        assertNull(r.id)
    }

    @Test
    fun `every invalid request case returns -32600`() {
        val cases = listOf(
            """[1,2]""",
            """{"jsonrpc":"1.0","id":"r1","action":"A"}""",
            """{"id":"r1","action":"A"}""",
            """{"jsonrpc":"2.0","action":"A"}""",
            """{"jsonrpc":"2.0","id":"  ","action":"A"}""",
            """{"jsonrpc":"2.0","id":7,"action":"A"}""",
            """{"jsonrpc":"2.0","id":"r1"}""",
            """{"jsonrpc":"2.0","id":"r1","action":""}""",
            """{"jsonrpc":"2.0","id":"r1","action":"A","params":[1]}""",
            """{"jsonrpc":"2.0","id":"r1","action":"A","params":"x"}"""
        )
        cases.forEach { assertEquals(it, -32600, rejection(it).error.code) }
    }

    @Test
    fun `invalid request keeps a readable id`() {
        assertEquals("r1", rejection("""{"jsonrpc":"1.0","id":"r1","action":"A"}""").id)
    }

    @Test
    fun `oversize payload is rejected before parsing`() {
        val raw = "{" + " ".repeat(JsonRpcCodec.MAX_PAYLOAD_CHARS) + "}"
        assertEquals(-32600, rejection(raw).error.code)
    }

    @Test
    fun `success response carries result and null error`() {
        val json = JSONObject(JsonRpcCodec.serialize(JsonRpcResponse.success("r1", JSONObject().put("ok", true))))

        assertEquals("2.0", json.getString("jsonrpc"))
        assertEquals("r1", json.getString("id"))
        assertTrue(json.getJSONObject("result").getBoolean("ok"))
        assertTrue(json.isNull("error"))
    }

    @Test
    fun `error response carries error and null result`() {
        val json = JSONObject(JsonRpcCodec.serialize(JsonRpcResponse.failure(null, BridgeError.ParseError)))

        assertTrue(json.isNull("id"))
        assertTrue(json.isNull("result"))
        assertEquals(-32700, json.getJSONObject("error").getInt("code"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `response cannot hold both result and error`() {
        JsonRpcResponse("r1", JSONObject(), JsonRpcError(-32603, "x"))
    }
}
