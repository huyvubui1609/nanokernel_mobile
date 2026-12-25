package io.nanokernel.bridge.protocol

import io.nanokernel.security.model.NanoResult
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

const val JSON_RPC_VERSION = "2.0"

/** `params` is a JSONObject handed to one handler; handlers must not share or retain it. */
data class JsonRpcRequest(val id: String, val action: String, val params: JSONObject)

data class JsonRpcError(val code: Int, val message: String)

/** Exactly one of [result] / [error] is non-null. [id] is null only when the request id was unreadable. */
data class JsonRpcResponse(val id: String?, val result: JSONObject?, val error: JsonRpcError?) {
    init {
        require((result == null) != (error == null)) { "exactly one of result/error must be set" }
    }

    companion object {
        fun success(id: String, result: JSONObject) = JsonRpcResponse(id, result, null)
        fun failure(id: String?, error: BridgeError) =
            JsonRpcResponse(id, null, JsonRpcError(error.code, error.message))
    }
}

/** Parse failure plus the request id when it could still be read, so JS can settle the right promise. */
data class RequestRejection(val id: String?, val error: BridgeError)

object JsonRpcCodec {
    // shortcut: fixed 1 MB cap counted in UTF-16 chars, make it configurable if a handler needs bigger payloads
    const val MAX_PAYLOAD_CHARS = 1_048_576

    fun parseRequest(raw: String): NanoResult<JsonRpcRequest, RequestRejection> {
        if (raw.length > MAX_PAYLOAD_CHARS) return reject(null, BridgeError.InvalidRequest("payload too large"))

        val value = try {
            JSONTokener(raw).nextValue()
        } catch (e: JSONException) {
            return reject(null, BridgeError.ParseError)
        }
        val obj = value as? JSONObject ?: return reject(null, BridgeError.InvalidRequest("not an object"))

        val id = (obj.opt("id") as? String)?.takeIf { it.isNotBlank() }
            ?: return reject(null, BridgeError.InvalidRequest("missing id"))
        if (obj.opt("jsonrpc") != JSON_RPC_VERSION) return reject(id, BridgeError.InvalidRequest("jsonrpc must be 2.0"))
        val action = (obj.opt("action") as? String)?.takeIf { it.isNotBlank() }
            ?: return reject(id, BridgeError.InvalidRequest("missing action"))
        val params = when (val p = obj.opt("params")) {
            null, JSONObject.NULL -> JSONObject()
            is JSONObject -> p
            else -> return reject(id, BridgeError.InvalidRequest("params must be an object"))
        }
        return NanoResult.Success(JsonRpcRequest(id, action, params))
    }

    fun serialize(response: JsonRpcResponse): String = JSONObject()
        .put("jsonrpc", JSON_RPC_VERSION)
        .put("id", response.id ?: JSONObject.NULL)
        .put("result", response.result ?: JSONObject.NULL)
        .put("error", response.error?.let { JSONObject().put("code", it.code).put("message", it.message) } ?: JSONObject.NULL)
        .toString()

    private fun reject(id: String?, error: BridgeError) = NanoResult.Error(RequestRejection(id, error))
}
