package com.tenaza.data.remote.ws

import java.net.URI

/**
 * Validador y normalizador de URLs del gateway OpenClaw.
 * Soporta ws://, wss://, http://, https:// y direcciones sin esquema explícito.
 */
object GatewayUrlValidator {

    sealed class ValidationResult {
        data class Valid(val normalizedWsUrl: String) : ValidationResult()
        data class Invalid(val errorMessage: String) : ValidationResult()
    }

    /**
     * Valida y normaliza una URL introducida por el usuario a ws:// o wss://.
     */
    fun validateAndNormalize(rawInput: String): ValidationResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return ValidationResult.Invalid("Gateway URL cannot be empty")
        }
        if (trimmed.any { it.isWhitespace() }) {
            return ValidationResult.Invalid("Gateway URL must not contain spaces")
        }

        // Añadir esquema por defecto si el usuario escribió solo host:port (ej. 192.168.1.10:18789)
        val withScheme = if (!trimmed.contains("://")) {
            val hostCandidate = trimmed.substringBefore("/").substringBefore(":")
            val defaultScheme = if (isPrivateOrLoopbackHost(hostCandidate)) "ws://" else "wss://"
            "$defaultScheme$trimmed"
        } else {
            trimmed
        }

        val uri = try {
            URI(withScheme)
        } catch (_: Exception) {
            return ValidationResult.Invalid("Invalid URL format. Example: ws://192.168.1.10:18789 or wss://gw.example.com")
        }

        val scheme = uri.scheme?.lowercase()
            ?: return ValidationResult.Invalid("Missing URL scheme (use ws://, wss://, http://, or https://)")

        val wsScheme = when (scheme) {
            "ws", "http" -> "ws"
            "wss", "https" -> "wss"
            else -> return ValidationResult.Invalid("Unsupported scheme '$scheme'. Use ws://, wss://, http://, or https://")
        }

        val host = uri.host ?: extractBracketedOrSimpleHost(uri.authority)
        if (host.isNullOrBlank()) {
            return ValidationResult.Invalid("Missing host in URL. Example: ws://127.0.0.1:18789")
        }

        val port = uri.port
        if (port != -1 && (port < 1 || port > 65535)) {
            return ValidationResult.Invalid("Port must be between 1 and 65535")
        }

        // Validar que el host tenga forma razonable (IPv4, IPv6, localhost, dominio o hostname LAN/Tailscale)
        if (!isValidHost(host)) {
            return ValidationResult.Invalid("Invalid host '$host'")
        }

        val authority = if (port != -1) {
            if (host.contains(":") && !host.startsWith("[")) "[$host]:$port" else "$host:$port"
        } else {
            if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        }

        val path = uri.rawPath?.takeIf { it.isNotEmpty() && it != "/" } ?: ""
        val query = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: ""
        val candidate = "$wsScheme://$authority$path$query"

        return ValidationResult.Valid(enforceTlsForPublicHost(candidate))
    }

    /**
     * Fuerza wss:// para hosts públicos de internet; permite ws:// para loopback, LAN RFC1918 y Tailscale CGNAT.
     */
    fun enforceTlsForPublicHost(url: String): String {
        if (!url.startsWith("ws://", ignoreCase = true)) return url
        val host = extractHost(url)
        if (isPrivateOrLoopbackHost(host)) return url
        return "wss://" + url.substring(5)
    }

    fun extractHost(url: String): String {
        val withoutScheme = url
            .replaceFirst(Regex("^(ws|wss|http|https)://", RegexOption.IGNORE_CASE), "")
            .substringBefore("/")
            .substringBefore("?")
        return if (withoutScheme.startsWith("[")) {
            withoutScheme.substringAfter("[").substringBefore("]")
        } else {
            withoutScheme.substringBefore(":")
        }
    }

    fun isPrivateOrLoopbackHost(rawHost: String): Boolean {
        val host = rawHost.trim().removePrefix("[").removeSuffix("]").lowercase()
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1") return true
        if (host.endsWith(".local") || host.endsWith(".ts.net") || host.endsWith(".lan") || host.endsWith(".home.arpa")) {
            return true
        }
        // Hostname simple de red local / MagicDNS sin puntos (ej. "casa-ms-7996")
        if (!host.contains(".") && !host.contains(":") && host.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            return true
        }

        val parts = host.split(".")
        if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
            val octets = parts.map { it.toInt() }
            return when {
                octets[0] == 127 -> true // 127.0.0.0/8 loopback
                octets[0] == 10 -> true // 10.0.0.0/8 RFC1918 & Android emulator 10.0.2.2
                octets[0] == 192 && octets[1] == 168 -> true // 192.168.0.0/16 RFC1918
                octets[0] == 172 && octets[1] in 16..31 -> true // 172.16.0.0/12 RFC1918
                octets[0] == 100 && octets[1] in 64..127 -> true // 100.64.0.0/10 Tailscale CGNAT
                else -> false
            }
        }
        return false
    }

    private fun isValidHost(rawHost: String): Boolean {
        val host = rawHost.removePrefix("[").removeSuffix("]")
        if (host.isBlank() || host.length > 253) return false
        if (host.contains(":")) {
            // IPv6 básica
            return host.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.' }
        }
        // Si parecen 4 números separados por puntos, validar rangos 0..255
        val labels = host.split(".")
        if (labels.any { it.isEmpty() || it.length > 63 }) return false
        if (labels.all { it.all(Char::isDigit) }) {
            return labels.size == 4 && labels.all { (it.toIntOrNull() ?: -1) in 0..255 }
        }
        return labels.all { label ->
            label.first().isLetterOrDigit() &&
                label.last().isLetterOrDigit() &&
                label.all { it.isLetterOrDigit() || it == '-' || it == '_' }
        }
    }

    private fun extractBracketedOrSimpleHost(authority: String?): String? {
        if (authority.isNullOrBlank()) return null
        val clean = authority.substringAfterLast("@")
        if (clean.startsWith("[")) {
            val end = clean.indexOf(']')
            if (end > 1) return clean.substring(1, end)
            return null
        }
        val portPart = clean.substringAfter(":", "")
        if (portPart.isNotEmpty() && portPart.toIntOrNull() == null) return null
        return clean.substringBefore(":")
    }
}
