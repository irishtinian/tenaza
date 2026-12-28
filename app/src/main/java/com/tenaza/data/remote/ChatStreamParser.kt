package com.tenaza.data.remote

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Parser puro del protocolo de streaming de eventos "chat" de OpenClaw (v3 y v4).
 *
 * En protocolo v4 (OpenClaw 2026.12+):
 * - El primer evento state="delta" de un run incluye payload.message (snapshot completo que YA incluye deltaText).
 * - Los eventos state="delta" siguientes omiten payload.message y traen solo deltaText (append incremental).
 * - Si replace == true, deltaText reemplaza todo el texto acumulado (incluso "" para limpiar).
 * - En state="final", si viene payload.message se usa como snapshot final; si no, se conserva el acumulado.
 */
object ChatStreamParser {

    sealed class StreamUpdate {
        data class Delta(val fullText: String) : StreamUpdate()
        data class Final(val fullText: String?) : StreamUpdate()
        data class Error(val errorMessage: String) : StreamUpdate()
        data object Aborted : StreamUpdate()
        data class Status(val phase: String) : StreamUpdate()
        data object Ignored : StreamUpdate()
    }

    fun resolveChatEvent(payload: JsonObject, currentAccumulatedText: String): StreamUpdate {
        val state = payload["state"]?.jsonPrimitive?.content ?: return StreamUpdate.Ignored

        return when (state) {
            "delta" -> {
                val replace = payload["replace"]?.jsonPrimitive?.booleanOrNull == true
                val snapshotText = extractMessageText(payload["message"])
                val deltaText = (payload["deltaText"] as? JsonPrimitive)?.takeIf { it.isString }?.content

                val nextText = when {
                    // Snapshot autoritativo del servidor (ya incluye deltaText; no duplicar)
                    snapshotText != null -> snapshotText
                    // Reemplazo explícito sin message snapshot
                    replace && deltaText != null -> deltaText
                    // Append incremental protocolo v4 (frames posteriores sin message)
                    deltaText != null -> currentAccumulatedText + deltaText
                    else -> return StreamUpdate.Ignored
                }
                StreamUpdate.Delta(nextText)
            }

            "final" -> {
                val finalSnapshot = extractMessageText(payload["message"])
                StreamUpdate.Final(finalSnapshot)
            }

            "error" -> {
                val message = extractErrorMessage(payload)
                StreamUpdate.Error(message)
            }

            "aborted" -> StreamUpdate.Aborted

            "status" -> {
                val phase = payload["phase"]?.jsonPrimitive?.content ?: "working"
                StreamUpdate.Status(phase)
            }

            else -> StreamUpdate.Ignored
        }
    }

    /**
     * Extrae texto visible de un objeto message (tanto de eventos chat como de chat.history).
     * Soporta content como array de bloques [{type:"text", text:"..."}] o como string primitivo.
     */
    fun extractMessageText(messageElement: JsonElement?): String? {
        if (messageElement == null) return null
        return try {
            val msgObj = messageElement as? JsonObject ?: return null
            when (val contentEl = msgObj["content"]) {
                is JsonPrimitive -> if (contentEl.isString) contentEl.content else null
                is JsonArray -> extractTextFromContentArray(contentEl)
                else -> (msgObj["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            }
        } catch (_: Exception) {
            null
        }
    }

    fun extractTextFromContentArray(content: JsonArray?): String? {
        if (content == null) return null
        val parts = content.mapNotNull { block ->
            try {
                when (block) {
                    is JsonPrimitive -> if (block.isString) block.content else null
                    is JsonObject -> {
                        val type = (block["type"] as? JsonPrimitive)?.content
                        if (type == null || type == "text" || type == "output_text") {
                            (block["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        } else {
                            null
                        }
                    }
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }.filter { it.isNotEmpty() }
        return if (parts.isEmpty()) null else parts.joinToString("\n")
    }

    private fun extractErrorMessage(payload: JsonObject): String {
        val direct = (payload["errorMessage"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.isNotBlank() }
        if (direct != null) return direct

        val detail = payload["errorDetail"] as? JsonObject
        if (detail != null) {
            val preview = (detail["providerErrorMessagePreview"] as? JsonPrimitive)?.content
                ?.takeIf { it.isNotBlank() }
            val provider = (detail["provider"] as? JsonPrimitive)?.content
            val status = (detail["httpStatus"] as? JsonPrimitive)?.intOrNull
            if (preview != null) {
                val prefix = listOfNotNull(provider, status?.let { "HTTP $it" }).joinToString(" ")
                return if (prefix.isNotEmpty()) "$prefix: $preview" else preview
            }
        }

        val kind = (payload["errorKind"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        return kind?.let { "Agent error ($it)" } ?: "Agent error"
    }
}
