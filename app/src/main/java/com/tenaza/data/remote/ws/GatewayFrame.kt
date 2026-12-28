package com.tenaza.data.remote.ws

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.UUID

/**
 * Frame de salida (app -> gateway): petición JSON-RPC.
 * El gateway usa type "req" (no "request").
 */
@Serializable
data class RequestFrame(
    val type: String = "req",
    val id: String = UUID.randomUUID().toString(),
    val method: String,
    val params: JsonObject = buildJsonObject {}
)

/**
 * Jerarquía de frames entrantes (gateway -> app).
 * El gateway usa:
 *   - type "res" con ok/payload/error para respuestas
 *   - type "event" con event/payload para eventos push
 */
@Serializable
sealed class GatewayFrame {

    /** Respuesta a una RequestFrame previa. */
    @Serializable
    data class Response(
        val id: String,
        val ok: Boolean = false,
        val payload: JsonElement? = null,
        val error: GatewayError? = null
    ) : GatewayFrame()

    /** Evento push del gateway. */
    @Serializable
    data class Event(
        val event: String,
        val payload: JsonElement? = null,
        val seq: Long? = null
    ) : GatewayFrame()
}

@Serializable
data class GatewayError(
    val message: String,
    val code: String? = null,
    val details: JsonObject? = null,
    val retryable: Boolean? = null,
    val retryAfterMs: Long? = null
) {
    /** Código específico de detalle en OpenClaw v4 (ej. AUTH_TOKEN_MISMATCH, PAIRING_REQUIRED). */
    val detailCode: String?
        get() = details?.get("code")?.jsonPrimitive?.content

    val pairingRequestId: String?
        get() = details?.get("requestId")?.jsonPrimitive?.content

    val waitForResolution: Boolean
        get() = details?.get("waitForResolution")?.jsonPrimitive?.booleanOrNull == true

    val detailRetryAfterMs: Long?
        get() = retryAfterMs ?: details?.get("retryAfterMs")?.jsonPrimitive?.longOrNull

    /**
     * Determina si un fallo de connect es terminal (no debe reintentar en bucle infinito).
     */
    fun shouldPauseAutoReconnect(): Boolean {
        val pauseFlag = details?.get("pauseReconnect")?.jsonPrimitive?.booleanOrNull
        if (pauseFlag != null) return pauseFlag
        if (retryable == true) return false

        return when (detailCode) {
            "AUTH_REQUIRED",
            "AUTH_UNAUTHORIZED",
            "AUTH_TOKEN_MISSING",
            "AUTH_TOKEN_MISMATCH",
            "AUTH_TOKEN_NOT_CONFIGURED",
            "AUTH_PASSWORD_MISSING",
            "AUTH_PASSWORD_MISMATCH",
            "AUTH_PASSWORD_NOT_CONFIGURED",
            "AUTH_BOOTSTRAP_TOKEN_INVALID",
            "AUTH_DEVICE_TOKEN_MISMATCH",
            "AUTH_DEVICE_TOKEN_STALE",
            "AUTH_DEVICE_TOKEN_LEGACY",
            "AUTH_SCOPE_MISMATCH",
            "PROTOCOL_MISMATCH",
            "CLIENT_VERSION_MISMATCH",
            "DEVICE_IDENTITY_REQUIRED",
            "CONTROL_UI_DEVICE_IDENTITY_REQUIRED",
            "DEVICE_AUTH_INVALID",
            "DEVICE_AUTH_DEVICE_ID_MISMATCH",
            "DEVICE_AUTH_SIGNATURE_EXPIRED",
            "DEVICE_AUTH_NONCE_REQUIRED",
            "DEVICE_AUTH_NONCE_MISMATCH",
            "DEVICE_AUTH_SIGNATURE_INVALID",
            "DEVICE_AUTH_PUBLIC_KEY_INVALID",
            "PAIRING_REJECTED",
            "PAIRING_EXPIRED" -> true
            "PAIRING_REQUIRED" -> true
            else -> false
        }
    }

    /** Mensaje legible y accionable para mostrar al usuario en UI. */
    fun toUserFriendlyMessage(): String {
        return when (detailCode) {
            "PAIRING_REQUIRED" -> {
                val reqId = pairingRequestId
                if (!reqId.isNullOrBlank()) {
                    "Device pairing approval required (ID: $reqId). Run 'openclaw devices approve $reqId' on your gateway host."
                } else {
                    "Device pairing approval required. Run 'openclaw devices approve --latest' on your gateway host."
                }
            }
            "PAIRING_REJECTED" -> "Device pairing was rejected on the gateway."
            "PAIRING_EXPIRED" -> "Device pairing request expired. Tap Reconnect to request again."
            "AUTH_TOKEN_MISMATCH", "AUTH_PASSWORD_MISMATCH" ->
                "Invalid auth token. Verify gateway.auth.token in your OpenClaw config."
            "AUTH_TOKEN_MISSING", "AUTH_REQUIRED" ->
                "Auth token required by gateway. Enter a valid token."
            "AUTH_DEVICE_TOKEN_MISMATCH", "AUTH_DEVICE_TOKEN_STALE" ->
                "Stored device token expired or revoked. Unpair and connect again."
            "AUTH_SCOPE_MISMATCH" ->
                "Insufficient device scopes approved on gateway. Re-approve device permissions."
            "AUTH_RATE_LIMITED" ->
                "Too many failed auth attempts. Wait a moment before retrying."
            "PROTOCOL_MISMATCH" ->
                "Protocol mismatch with gateway: $message"
            else -> message
        }
    }
}

private val frameJson = Json { ignoreUnknownKeys = true }

/**
 * Parsea un mensaje de texto WebSocket en el tipo de frame correspondiente.
 */
fun parseGatewayFrame(text: String): GatewayFrame? {
    return try {
        val obj = frameJson.parseToJsonElement(text).jsonObject
        when (obj["type"]?.jsonPrimitive?.content) {
            "res" -> frameJson.decodeFromJsonElement(GatewayFrame.Response.serializer(), obj)
            "event" -> frameJson.decodeFromJsonElement(GatewayFrame.Event.serializer(), obj)
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}
