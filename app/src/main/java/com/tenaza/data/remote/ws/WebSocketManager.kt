package com.tenaza.data.remote.ws

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

private const val TAG = "WebSocketManager"
private const val MAX_RECONNECT_ATTEMPTS = 30
private const val DEFAULT_TICK_INTERVAL_MS = 30_000L
private const val HANDSHAKE_TIMEOUT_MS = 30_000L

class WebSocketManager(
    private val okHttpClient: OkHttpClient,
    private val scope: CoroutineScope
) {

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState

    private val _gatewayVersion = MutableStateFlow<String?>(null)
    val gatewayVersion: StateFlow<String?> = _gatewayVersion

    private val _negotiatedProtocol = MutableStateFlow<Int?>(null)
    val negotiatedProtocol: StateFlow<Int?> = _negotiatedProtocol

    private val _grantedScopes = MutableStateFlow<List<String>>(emptyList())
    val grantedScopes: StateFlow<List<String>> = _grantedScopes

    private val _issuedDeviceToken = MutableSharedFlow<Pair<String, List<String>>>(replay = 0, extraBufferCapacity = 4)
    val issuedDeviceToken: SharedFlow<Pair<String, List<String>>> = _issuedDeviceToken

    private val _frames = MutableSharedFlow<GatewayFrame>(replay = 0, extraBufferCapacity = 128)
    val frames: SharedFlow<GatewayFrame> = _frames

    @Volatile private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var tickWatchdogJob: Job? = null
    private var handshakeTimeoutJob: Job? = null

    @Volatile private var connectParams: GatewayConnectParams? = null
    @Volatile private var reconnectAttempt: Int = 0
    @Volatile private var userDisconnected: Boolean = false
    @Volatile private var autoReconnectPaused: Boolean = false
    @Volatile private var waitingForPairingApproval: Boolean = false
    @Volatile private var handshakeComplete: Boolean = false

    @Volatile private var tickIntervalMs: Long = DEFAULT_TICK_INTERVAL_MS
    @Volatile private var lastInboundActivityMs: Long = 0L

    @Volatile private var baseGatewayUptimeMs: Long? = null
    @Volatile private var baseUptimeCapturedAtMs: Long = 0L

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun connect(params: GatewayConnectParams) {
        reconnectJob?.cancel()
        tickWatchdogJob?.cancel()
        handshakeTimeoutJob?.cancel()

        val previous = webSocket
        webSocket = null
        previous?.close(1000, "Reconnecting")

        connectParams = params
        userDisconnected = false
        autoReconnectPaused = false
        waitingForPairingApproval = false
        handshakeComplete = false
        reconnectAttempt = 0
        _connectionState.value = ConnectionState.Connecting

        openSocket(params)
    }

    fun reconnectNow() {
        val params = connectParams ?: return
        connect(params)
    }

    fun disconnect() {
        userDisconnected = true
        autoReconnectPaused = true
        waitingForPairingApproval = false
        reconnectJob?.cancel()
        reconnectJob = null
        tickWatchdogJob?.cancel()
        tickWatchdogJob = null
        handshakeTimeoutJob?.cancel()
        handshakeTimeoutJob = null

        val previous = webSocket
        webSocket = null
        previous?.close(1000, "User disconnect")

        handshakeComplete = false
        _connectionState.value = ConnectionState.Disconnected
    }

    fun send(frame: RequestFrame): Boolean {
        if (!handshakeComplete) return false
        val text = json.encodeToString(frame)
        Log.d(TAG, "send(): method=${frame.method} id=${frame.id}")
        return webSocket?.send(text) ?: false
    }

    fun currentGatewayUptimeMs(): Long? {
        val base = baseGatewayUptimeMs ?: return null
        val elapsed = (SystemClock.elapsedRealtime() - baseUptimeCapturedAtMs).coerceAtLeast(0L)
        return base + elapsed
    }

    private fun openSocket(params: GatewayConnectParams) {
        val safeUrl = GatewayUrlValidator.enforceTlsForPublicHost(params.url)
        Log.i(TAG, "openSocket(): url=$safeUrl")
        val request = try {
            Request.Builder().url(safeUrl).build()
        } catch (e: Exception) {
            autoReconnectPaused = true
            _connectionState.value = ConnectionState.Error("Invalid gateway URL: ${e.message}")
            return
        }

        lastInboundActivityMs = SystemClock.elapsedRealtime()
        val socket = okHttpClient.newWebSocket(request, createListener())
        webSocket = socket
        startHandshakeTimeout(socket)
    }

    private fun startHandshakeTimeout(targetSocket: WebSocket) {
        handshakeTimeoutJob?.cancel()
        handshakeTimeoutJob = scope.launch {
            delay(HANDSHAKE_TIMEOUT_MS)
            if (webSocket === targetSocket && !handshakeComplete && !waitingForPairingApproval) {
                Log.w(TAG, "Handshake timeout (${HANDSHAKE_TIMEOUT_MS}ms)")
                targetSocket.close(4000, "handshake timeout")
            }
        }
    }

    private fun startTickWatchdog(targetSocket: WebSocket) {
        tickWatchdogJob?.cancel()
        tickWatchdogJob = scope.launch {
            while (isActive && webSocket === targetSocket && handshakeComplete) {
                val interval = tickIntervalMs.coerceAtLeast(5_000L)
                delay(interval)
                if (webSocket !== targetSocket || !handshakeComplete) break
                val silenceMs = SystemClock.elapsedRealtime() - lastInboundActivityMs
                if (silenceMs > interval * 2) {
                    Log.w(TAG, "Tick timeout after ${silenceMs}ms silence; closing with 4000")
                    targetSocket.close(4000, "tick timeout")
                    break
                }
            }
        }
    }

    private fun createListener() = object : WebSocketListener() {

        override fun onOpen(ws: WebSocket, response: Response) {
            if (ws !== webSocket) return
            lastInboundActivityMs = SystemClock.elapsedRealtime()
            Log.i(TAG, "WebSocket abierto, esperando connect.challenge...")
        }

        override fun onMessage(ws: WebSocket, text: String) {
            if (ws !== webSocket) return
            lastInboundActivityMs = SystemClock.elapsedRealtime()

            val frame = parseGatewayFrame(text)
            if (frame == null) {
                Log.w(TAG, "Frame no reconocido: ${text.take(120)}")
                return
            }

            if (!handshakeComplete) {
                handleHandshake(ws, frame)
                return
            }

            if (frame is GatewayFrame.Event && frame.event == "tick") {
                return
            }

            _frames.tryEmit(frame)
        }

        override fun onClosing(ws: WebSocket, code: Int, reason: String) {
            ws.close(code.takeIf { it in 1000..4999 } ?: 1000, reason.take(64))
        }

        override fun onClosed(ws: WebSocket, code: Int, reason: String) {
            if (ws !== webSocket) return
            Log.w(TAG, "WebSocket cerrado: code=$code reason=$reason")
            handshakeComplete = false
            waitingForPairingApproval = false
            tickWatchdogJob?.cancel()
            handshakeTimeoutJob?.cancel()

            if (userDisconnected) {
                _connectionState.value = ConnectionState.Disconnected
            } else if (autoReconnectPaused) {
                if (_connectionState.value !is ConnectionState.Error) {
                    _connectionState.value = ConnectionState.Error(
                        reason.ifBlank { "Connection closed ($code)" }
                    )
                }
            } else {
                scheduleReconnect()
            }
        }

        override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
            if (ws !== webSocket) return
            val httpCode = response?.code
            val baseMsg = t.message ?: "Network error"
            val detail = if (httpCode != null) "$baseMsg (HTTP $httpCode)" else baseMsg
            Log.w(TAG, "Fallo WebSocket: $detail")
            handshakeComplete = false
            waitingForPairingApproval = false
            tickWatchdogJob?.cancel()
            handshakeTimeoutJob?.cancel()

            if (userDisconnected) {
                _connectionState.value = ConnectionState.Disconnected
                return
            }

            if (!autoReconnectPaused) {
                _connectionState.value = ConnectionState.Error(detail)
                scheduleReconnect()
            }
        }
    }

    private fun handleHandshake(ws: WebSocket, frame: GatewayFrame) {
        when (frame) {
            is GatewayFrame.Event -> {
                when (frame.event) {
                    "connect.challenge" -> {
                        val payloadObj = frame.payload?.jsonObject
                        val nonce = payloadObj?.get("nonce")?.jsonPrimitive?.content
                        val challengeTs = payloadObj?.get("ts")?.jsonPrimitive?.longOrNull
                        if (!nonce.isNullOrBlank()) {
                            Log.i(TAG, "Challenge recibido (ts=$challengeTs), enviando connect v4...")
                            sendConnectRequest(ws, nonce, challengeTs)
                        } else {
                            autoReconnectPaused = true
                            _connectionState.value = ConnectionState.Error("Invalid challenge from gateway")
                            ws.close(1008, "Invalid challenge")
                        }
                    }

                    "device.pair.resolved" -> {
                        val decision = frame.payload?.jsonObject
                            ?.get("decision")?.jsonPrimitive?.content
                        Log.i(TAG, "device.pair.resolved recibido: decision=$decision")
                        waitingForPairingApproval = false
                        when (decision) {
                            "approved" -> {
                                autoReconnectPaused = false
                                scheduleReconnect(overrideDelayMs = 250L)
                            }
                            "rejected" -> {
                                autoReconnectPaused = true
                                _connectionState.value = ConnectionState.Error("Device pairing was rejected on the gateway.")
                                ws.close(1008, "Pairing rejected")
                            }
                            "expired" -> {
                                autoReconnectPaused = true
                                _connectionState.value = ConnectionState.Error("Device pairing request expired. Tap Reconnect to retry.")
                                ws.close(1008, "Pairing expired")
                            }
                        }
                    }
                }
            }

            is GatewayFrame.Response -> {
                handshakeTimeoutJob?.cancel()

                if (frame.ok) {
                    handshakeComplete = true
                    waitingForPairingApproval = false
                    autoReconnectPaused = false
                    reconnectAttempt = 0

                    val payloadObj = frame.payload?.jsonObject
                    val serverVersion = payloadObj
                        ?.get("server")?.jsonObject
                        ?.get("version")?.jsonPrimitive?.content
                    val protocol = payloadObj
                        ?.get("protocol")?.jsonPrimitive?.intOrNull
                    val serverTickMs = payloadObj
                        ?.get("policy")?.jsonObject
                        ?.get("tickIntervalMs")?.jsonPrimitive?.longOrNull
                    val snapshotUptime = payloadObj
                        ?.get("snapshot")?.jsonObject
                        ?.get("uptimeMs")?.jsonPrimitive?.longOrNull

                    val authObj = payloadObj?.get("auth")?.jsonObject
                    val scopes = authObj?.get("scopes")?.jsonArray
                        ?.mapNotNull { (it as? JsonPrimitive)?.content }
                        ?: emptyList()
                    val deviceToken = (authObj?.get("deviceToken") as? JsonPrimitive)
                        ?.takeIf { it.isString }?.content

                    _gatewayVersion.value = serverVersion
                    _negotiatedProtocol.value = protocol
                    _grantedScopes.value = scopes

                    tickIntervalMs = if (serverTickMs != null && serverTickMs > 0L) {
                        serverTickMs
                    } else {
                        DEFAULT_TICK_INTERVAL_MS
                    }

                    if (snapshotUptime != null && snapshotUptime >= 0L) {
                        baseGatewayUptimeMs = snapshotUptime
                        baseUptimeCapturedAtMs = SystemClock.elapsedRealtime()
                    }

                    if (!deviceToken.isNullOrBlank()) {
                        _issuedDeviceToken.tryEmit(deviceToken to scopes)
                    }

                    Log.i(TAG, "Handshake OK: gateway=$serverVersion protocol=$protocol scopes=$scopes tick=${tickIntervalMs}ms")
                    _connectionState.value = ConnectionState.Connected
                    startTickWatchdog(ws)

                    _frames.tryEmit(frame)
                } else {
                    val gwError = frame.error
                    val friendlyMsg = gwError?.toUserFriendlyMessage() ?: "Authentication failed"
                    val detailCode = gwError?.detailCode
                    Log.w(TAG, "Connect rechazado ($detailCode): $friendlyMsg")

                    if (detailCode == "PAIRING_REQUIRED" && gwError.waitForResolution) {
                        waitingForPairingApproval = true
                        autoReconnectPaused = true
                        _connectionState.value = ConnectionState.Error(friendlyMsg)
                        return
                    }

                    val retryAfter = gwError?.detailRetryAfterMs
                    val shouldPause = gwError?.shouldPauseAutoReconnect() == true
                    autoReconnectPaused = shouldPause
                    _connectionState.value = ConnectionState.Error(friendlyMsg)
                    ws.close(1000, "Connect rejected")

                    if (!shouldPause && retryAfter != null && retryAfter > 0L) {
                        scheduleReconnect(overrideDelayMs = retryAfter.coerceAtMost(30_000L))
                    }
                }
            }
        }
    }

    private fun sendConnectRequest(ws: WebSocket, nonce: String, challengeTs: Long? = null) {
        val params = connectParams ?: return

        val signedAtMs = challengeTs?.takeIf { it >= 0L } ?: System.currentTimeMillis()
        val signaturePayload = params.buildSignaturePayload(nonce, signedAtMs)
        val signature = try {
            params.signFunc?.invoke(signaturePayload.toByteArray(Charsets.UTF_8))
                ?: throw IllegalStateException("No sign function provided")
        } catch (e: Exception) {
            Log.e(TAG, "Error firmando payload Ed25519: ${e.message}")
            autoReconnectPaused = true
            _connectionState.value = ConnectionState.Error("Device signing failed: ${e.message}")
            ws.close(1008, "Signing failed")
            return
        }

        val effectiveToken = params.effectiveAuthToken
        val sanitizedFamily = params.sanitizedDeviceFamily

        val connectFrame = RequestFrame(
            method = "connect",
            params = buildJsonObject {
                put("minProtocol", 3)
                put("maxProtocol", 4)
                put("role", "operator")
                put("scopes", buildJsonArray {
                    params.scopes.forEach { add(JsonPrimitive(it)) }
                })
                put("caps", buildJsonArray {
                    add(JsonPrimitive("chat-only-assistant-text"))
                })
                put("client", buildJsonObject {
                    put("id", "openclaw-android")
                    put("displayName", "Tenaza")
                    put("version", params.clientVersion)
                    put("platform", params.sanitizedPlatform)
                    if (sanitizedFamily.isNotEmpty()) {
                        put("deviceFamily", sanitizedFamily)
                    }
                    put("mode", "ui")
                })
                put("auth", buildJsonObject {
                    if (effectiveToken.isNotEmpty()) {
                        put("token", effectiveToken)
                    }
                })
                put("device", buildJsonObject {
                    put("id", params.deviceId)
                    put("publicKey", params.publicKeyBase64)
                    put("signature", signature)
                    put("signedAt", signedAtMs)
                    put("nonce", nonce)
                })
            }
        )

        val raw = json.encodeToString(connectFrame)
        Log.i(TAG, "send(): method=connect id=${connectFrame.id} minProtocol=3 maxProtocol=4")
        ws.send(raw)
    }

    private fun scheduleReconnect(overrideDelayMs: Long? = null) {
        if (userDisconnected || autoReconnectPaused) return
        reconnectJob?.cancel()
        reconnectAttempt++

        if (reconnectAttempt > MAX_RECONNECT_ATTEMPTS) {
            Log.w(TAG, "Máximo de intentos de reconexión alcanzado ($MAX_RECONNECT_ATTEMPTS)")
            autoReconnectPaused = true
            _connectionState.value = ConnectionState.Error("Max reconnect attempts reached. Tap Reconnect to retry.")
            return
        }

        val delayMs = overrideDelayMs ?: ReconnectPolicy.delayFor(reconnectAttempt)
        _connectionState.value = ConnectionState.Reconnecting(reconnectAttempt, delayMs)
        Log.i(TAG, "Reconexión en ${delayMs}ms (intento $reconnectAttempt)")

        reconnectJob = scope.launch {
            delay(delayMs)
            if (userDisconnected || autoReconnectPaused) return@launch
            val p = connectParams ?: return@launch
            handshakeComplete = false
            _connectionState.value = ConnectionState.Connecting
            openSocket(p)
        }
    }
}
