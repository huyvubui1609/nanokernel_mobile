package io.nanokernel.bridge.router

import io.nanokernel.bridge.BridgeActionHandler
import io.nanokernel.bridge.BridgeContext
import io.nanokernel.bridge.BridgeDispatchers
import io.nanokernel.bridge.BridgeEvent
import io.nanokernel.bridge.BridgeRouter
import io.nanokernel.bridge.PermissionGate
import io.nanokernel.bridge.protocol.BridgeError
import io.nanokernel.bridge.protocol.JsonRpcCodec
import io.nanokernel.bridge.protocol.JsonRpcRequest
import io.nanokernel.bridge.protocol.JsonRpcResponse
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Zero-reflection router: actions resolve through a pre-registered map, never by name lookup on classes.
 * Parsing and handler execution run on [BridgeDispatchers.compute]; handlers needing disk or network switch to IO themselves.
 */
class ActionRouter(
    private val dispatchers: BridgeDispatchers,
    private val permissionGate: PermissionGate = PermissionGate.AllowAll
) : BridgeRouter {

    private val handlers = ConcurrentHashMap<String, BridgeActionHandler>()
    private val events = MutableSharedFlow<BridgeEvent>(extraBufferCapacity = 64)

    override val eventFlow: SharedFlow<BridgeEvent> = events.asSharedFlow()

    override fun registerHandler(action: String, handler: BridgeActionHandler): BridgeRouter {
        require(action.isNotBlank()) { "action must not be blank" }
        require(handlers.putIfAbsent(action, handler) == null) { "action already registered: $action" }
        return this
    }

    override suspend fun dispatch(requestJson: String, context: BridgeContext): String = withContext(dispatchers.compute) {
        val response = when (val parsed = JsonRpcCodec.parseRequest(requestJson)) {
            is NanoResult.Error -> JsonRpcResponse.failure(parsed.error.id, parsed.error.error)
            is NanoResult.Success -> execute(parsed.data, context)
        }
        JsonRpcCodec.serialize(response)
    }

    override suspend fun emitEvent(event: String, data: JSONObject, targetAppId: String?) {
        events.emit(BridgeEvent(event, data, targetAppId))
    }

    private suspend fun execute(request: JsonRpcRequest, context: BridgeContext): JsonRpcResponse {
        val handler = handlers[request.action]
            ?: return JsonRpcResponse.failure(request.id, BridgeError.ActionNotFound(request.action))
        return try {
            permissionGate.check(request.action, context)?.let { return JsonRpcResponse.failure(request.id, it) }
            when (val result = handler.handle(request.params, context)) {
                is NanoResult.Success -> JsonRpcResponse.success(request.id, result.data)
                is NanoResult.Error -> JsonRpcResponse.failure(request.id, result.error)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never leak exception text or stack traces to JS.
            JsonRpcResponse.failure(request.id, BridgeError.InternalError)
        }
    }
}
