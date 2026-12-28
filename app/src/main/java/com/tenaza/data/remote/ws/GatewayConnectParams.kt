package com.tenaza.data.remote.ws

/**
 * Parámetros necesarios para el handshake de conexión al gateway (OpenClaw protocolo v3/v4).
 */
data class GatewayConnectParams(
    val url: String,
    val token: String,
    val deviceToken: String? = null,
    val deviceId: String,
    val publicKeyBase64: String,
    val platform: String = "android",
    val deviceFamily: String = "",
    val clientVersion: String = "0.2.0",
    val scopes: List<String> = DEFAULT_OPERATOR_SCOPES,
    /** Función de firma Ed25519. Recibe bytes UTF-8, devuelve base64url sin padding. */
    val signFunc: ((ByteArray) -> String)? = null
) {
    companion object {
        val DEFAULT_OPERATOR_SCOPES = listOf(
            "operator.admin",
            "operator.read",
            "operator.write",
            "operator.approvals",
            "operator.cron",
            "operator.pairing"
        )

        /**
         * Réplica exacta de normalizeDeviceMetadataForAuth en OpenClaw (packages/gateway-client/src/device-auth.ts):
         * trim + conversión ASCII A-Z -> a-z.
         */
        fun normalizeDeviceMetadataForAuth(value: String?): String {
            if (value == null) return ""
            val trimmed = value.trim()
            if (trimmed.isEmpty()) return ""
            val sb = StringBuilder(trimmed.length)
            for (ch in trimmed) {
                if (ch in 'A'..'Z') {
                    sb.append((ch.code + 32).toChar())
                } else {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }
    }

    /** Token efectivo que viaja en connect.params.auth.token (shared token prioritario, luego deviceToken). */
    val effectiveAuthToken: String
        get() = token.ifBlank { deviceToken.orEmpty() }

    /** Familia de dispositivo saneada y acotada para enviar en client.deviceFamily y firmar igual. */
    val sanitizedDeviceFamily: String
        get() = deviceFamily.trim().take(64)

    val sanitizedPlatform: String
        get() = platform.trim().ifEmpty { "android" }.take(64)

    /**
     * Construye el payload V3 para firma Ed25519.
     * Formato: v3|deviceId|clientId|clientMode|role|scopes|signedAtMs|token|nonce|platform|deviceFamily
     */
    fun buildSignaturePayload(nonce: String, signedAtMs: Long): String {
        val scopesStr = scopes.joinToString(",")
        val normalizedPlatform = normalizeDeviceMetadataForAuth(sanitizedPlatform)
        val normalizedFamily = normalizeDeviceMetadataForAuth(sanitizedDeviceFamily)
        return listOf(
            "v3",
            deviceId,
            "openclaw-android",
            "ui",
            "operator",
            scopesStr,
            signedAtMs.toString(),
            effectiveAuthToken,
            nonce,
            normalizedPlatform,
            normalizedFamily
        ).joinToString("|")
    }
}
