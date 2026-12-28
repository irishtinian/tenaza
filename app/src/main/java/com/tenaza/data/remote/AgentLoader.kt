package com.tenaza.data.remote

import android.util.Log
import com.tenaza.ui.dashboard.AgentInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val TAG = "AgentLoader"

data class GatewayAgentDetails(
    val id: String,
    val displayName: String,
    val emoji: String,
    val model: String,
    val fallbacks: List<String> = emptyList(),
    val workspace: String? = null,
    val heartbeatEvery: String? = null
)

/**
 * Carga el catálogo completo de agentes combinando agents.list (protocolo v4, funciona con operator.read
 * e incluye el agente default "main" aunque no haya agents.list en openclaw.json) con config.get {} (opcional,
 * para enriquecer emoji/heartbeat definidos en configuración).
 */
suspend fun loadAgentDetailsFromGateway(rpcClient: GatewayRpcClient): List<GatewayAgentDetails> {
    val byId = linkedMapOf<String, GatewayAgentDetails>()
    var defaultHeartbeat: String? = null

    // 1. agents.list es la fuente canónica en protocolo v4
    try {
        val listResp = rpcClient.request("agents.list")
        if (listResp.ok) {
            val arr = listResp.payload?.jsonObject?.get("agents")?.jsonArray
            arr?.forEach { element ->
                val obj = element.jsonObject
                val kind = (obj["kind"] as? JsonPrimitive)?.content
                if (kind == "system") return@forEach

                val id = (obj["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return@forEach
                val identityObj = obj["identity"] as? JsonObject
                val name = (identityObj?.get("name") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    ?: (obj["name"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    ?: (obj["displayName"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    ?: id
                val emoji = (identityObj?.get("emoji") as? JsonPrimitive)?.content
                    ?: (obj["emoji"] as? JsonPrimitive)?.content
                    ?: ""
                val (primaryModel, fallbacks) = parseModelField(obj["model"])
                val workspace = (obj["workspace"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }

                byId[id] = GatewayAgentDetails(
                    id = id,
                    displayName = name,
                    emoji = emoji,
                    model = primaryModel,
                    fallbacks = fallbacks,
                    workspace = workspace
                )
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "agents.list failed: ${e.message}")
    }

    // 2. Enriquecer con config.get {} (sin parámetros extra: ConfigGetParamsSchema es closedObject({}))
    try {
        val cfgResp = rpcClient.request("config.get")
        if (cfgResp.ok) {
            val agentsCfg = cfgResp.payload?.jsonObject
                ?.get("config")?.jsonObject
                ?.get("agents")?.jsonObject

            defaultHeartbeat = agentsCfg
                ?.get("defaults")?.jsonObject
                ?.get("heartbeat")?.jsonObject
                ?.get("every")?.jsonPrimitive?.content

            fun mergeAgentConfig(id: String, obj: JsonObject) {
                val existing = byId[id]
                val identityObj = obj["identity"] as? JsonObject

                val cfgName = (obj["name"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    ?: (obj["displayName"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    ?: (identityObj?.get("name") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                val cfgEmoji = (obj["emoji"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    ?: (identityObj?.get("emoji") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                val (cfgModel, cfgFallbacks) = parseModelField(obj["model"])
                val cfgWorkspace = (obj["workspace"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                val cfgHeartbeat = (obj["heartbeat"] as? JsonObject)
                    ?.get("every")?.jsonPrimitive?.content
                    ?: defaultHeartbeat

                byId[id] = GatewayAgentDetails(
                    id = id,
                    displayName = cfgName ?: existing?.displayName ?: id,
                    emoji = cfgEmoji ?: existing?.emoji ?: "",
                    model = cfgModel.ifEmpty { existing?.model ?: "" },
                    fallbacks = cfgFallbacks.ifEmpty { existing?.fallbacks ?: emptyList() },
                    workspace = cfgWorkspace ?: existing?.workspace,
                    heartbeatEvery = cfgHeartbeat ?: existing?.heartbeatEvery
                )
            }

            // OpenClaw 2026.12+: agents.entries (mapa keyed por agentId)
            val cfgEntries = agentsCfg?.get("entries") as? JsonObject
            cfgEntries?.forEach { (id, value) ->
                val obj = value as? JsonObject ?: return@forEach
                if (id.isNotBlank()) mergeAgentConfig(id, obj)
            }

            // Compatibilidad OpenClaw legacy: agents.list (array)
            val cfgList = agentsCfg?.get("list") as? JsonArray
            cfgList?.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val id = (obj["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return@forEach
                mergeAgentConfig(id, obj)
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "config.get enrichment skipped: ${e.message}")
    }

    // Aplicar defaultHeartbeat a agentes que no tenían entrada individual en config.agents.list
    if (defaultHeartbeat != null) {
        for ((id, details) in byId.entries) {
            if (details.heartbeatEvery == null) {
                byId[id] = details.copy(heartbeatEvery = defaultHeartbeat)
            }
        }
    }

    return byId.values.toList()
}

suspend fun loadAgentsFromGateway(rpcClient: GatewayRpcClient): List<AgentInfo> {
    return loadAgentDetailsFromGateway(rpcClient).map { details ->
        AgentInfo(
            id = details.id,
            displayName = details.displayName,
            emoji = details.emoji,
            model = details.model,
            fallbacks = details.fallbacks
        )
    }
}

private fun parseModelField(modelEl: JsonElement?): Pair<String, List<String>> {
    return when (modelEl) {
        is JsonPrimitive -> {
            val primary = if (modelEl.isString) modelEl.content.substringAfterLast("/") else ""
            primary to emptyList()
        }
        is JsonObject -> {
            val primary = (modelEl["primary"] as? JsonPrimitive)?.content
                ?.substringAfterLast("/") ?: ""
            val fallbacks = try {
                (modelEl["fallbacks"] as? JsonArray)?.mapNotNull { fb ->
                    (fb as? JsonPrimitive)?.content?.substringAfterLast("/")?.takeIf { it.isNotBlank() }
                } ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
            primary to fallbacks
        }
        else -> "" to emptyList()
    }
}
