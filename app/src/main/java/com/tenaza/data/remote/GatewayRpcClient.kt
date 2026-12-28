package com.tenaza.data.remote

import android.util.Log
import com.tenaza.data.remote.ws.ConnectionState
import com.tenaza.data.remote.ws.GatewayError
import com.tenaza.data.remote.ws.GatewayFrame
import com.tenaza.data.remote.ws.RequestFrame
import com.tenaza.data.repository.ConnectionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "GatewayRpcClient"
private const val DEFAULT_TIMEOUT_MS = 30_000L

/**
 * Cliente RPC sobre el WebSocket del gateway OpenClaw.
 * Registra cada petición en un mapa thread-safe ANTES de enviar el frame para evitar
 * condiciones de carrera con respuestas sub-milisegundo, y falla rápido si cae el socket.
 */
class GatewayRpcClient(
    private val connectionRepository: ConnectionRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<GatewayFrame.Response>>()

    init {
        scope.launch {
            connectionRepository.frames.collect { frame ->
                if (frame is GatewayFrame.Response) {
                    pendingRequests.remove(frame.id)?.complete(frame)
                }
            }
        }
        scope.launch {
            connectionRepository.connectionState.collect { state ->
                if (state is ConnectionState.Disconnected ||
                    state is ConnectionState.Error ||
                    state is ConnectionState.Reconnecting
                ) {
                    failAllPending("Gateway connection interrupted")
                }
            }
        }
    }

    suspend fun request(
        method: String,
        params: JsonObject = buildJsonObject {},
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): GatewayFrame.Response {
        val requestId = UUID.randomUUID().toString()
        val frame = RequestFrame(
            id = requestId,
            method = method,
            params = params
        )

        val deferred = CompletableDeferred<GatewayFrame.Response>()
        pendingRequests[requestId] = deferred

        Log.d(TAG, "RPC -> $method (id=$requestId)")

        try {
            val sent = connectionRepository.send(frame)
            if (!sent) {
                pendingRequests.remove(requestId)
                Log.w(TAG, "No se pudo enviar frame para $method (socket no listo)")
                return GatewayFrame.Response(
                    id = requestId,
                    ok = false,
                    error = GatewayError(
                        message = "Gateway not connected",
                        code = "SEND_FAILED"
                    )
                )
            }

            return withTimeout(timeoutMs) {
                deferred.await()
            }.also {
                Log.d(TAG, "RPC <- $method ok=${it.ok}")
            }
        } finally {
            pendingRequests.remove(requestId)
        }
    }

    private fun failAllPending(reason: String) {
        val entries = pendingRequests.entries.toList()
        for ((id, deferred) in entries) {
            if (pendingRequests.remove(id, deferred)) {
                deferred.complete(
                    GatewayFrame.Response(
                        id = id,
                        ok = false,
                        error = GatewayError(message = reason, code = "CONNECTION_CLOSED")
                    )
                )
            }
        }
    }
}
