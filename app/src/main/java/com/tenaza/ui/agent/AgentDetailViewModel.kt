package com.tenaza.ui.agent

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaza.data.remote.GatewayRpcClient
import com.tenaza.data.remote.loadAgentDetailsFromGateway
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val TAG = "AgentDetailVM"

data class AgentConfig(
    val id: String,
    val name: String,
    val emoji: String,
    val model: String,
    val heartbeatEvery: String?,
    val workspace: String?
)

data class AgentFile(
    val path: String,
    val name: String,
    val size: Long?
)

data class AgentSession(
    val key: String,
    val title: String?,
    val status: String?,
    val updatedAt: Long?,
    val model: String?
)

class AgentDetailViewModel(
    private val rpcClient: GatewayRpcClient
) : ViewModel() {

    private val _agentConfig = MutableStateFlow<AgentConfig?>(null)
    val agentConfig: StateFlow<AgentConfig?> = _agentConfig.asStateFlow()

    private val _files = MutableStateFlow<List<AgentFile>>(emptyList())
    val files: StateFlow<List<AgentFile>> = _files.asStateFlow()

    private val _sessions = MutableStateFlow<List<AgentSession>>(emptyList())
    val sessions: StateFlow<List<AgentSession>> = _sessions.asStateFlow()

    private val _fileContent = MutableStateFlow<Pair<String, String>?>(null)
    val fileContent: StateFlow<Pair<String, String>?> = _fileContent.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    fun loadAgent(agentId: String) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val configJob = launch { fetchConfig(agentId) }
                val filesJob = launch { fetchFiles(agentId) }
                val sessionsJob = launch { fetchSessions(agentId) }

                configJob.join()
                filesJob.join()
                sessionsJob.join()
            } catch (e: Exception) {
                Log.e(TAG, "Error cargando agente $agentId: ${e.message}", e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun viewFile(agentId: String, path: String) {
        viewModelScope.launch {
            try {
                val response = rpcClient.request(
                    "agents.files.get",
                    buildJsonObject {
                        put("agentId", agentId)
                        put("name", path)
                    },
                    timeoutMs = 15_000
                )
                if (response.ok) {
                    val content = response.payload?.jsonObject
                        ?.get("file")?.jsonObject
                        ?.get("content")?.jsonPrimitive?.content ?: ""
                    val fileName = path.substringAfterLast("/")
                    _fileContent.value = Pair(fileName, content)
                } else {
                    Log.w(TAG, "Error al leer archivo $path: ${response.error?.message}")
                    _fileContent.value = Pair(
                        path.substringAfterLast("/"),
                        "Error: ${response.error?.message ?: "No se pudo leer el archivo"}"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "viewFile error: ${e.message}", e)
                _fileContent.value = Pair(
                    path.substringAfterLast("/"),
                    "Error: ${e.message}"
                )
            }
        }
    }

    fun clearFileView() {
        _fileContent.value = null
    }

    private suspend fun fetchConfig(agentId: String) {
        try {
            val allAgents = loadAgentDetailsFromGateway(rpcClient)
            val details = allAgents.firstOrNull { it.id == agentId } ?: return
            _agentConfig.value = AgentConfig(
                id = details.id,
                name = details.displayName,
                emoji = details.emoji,
                model = details.model,
                heartbeatEvery = details.heartbeatEvery,
                workspace = details.workspace
            )
        } catch (e: Exception) {
            Log.e(TAG, "fetchConfig error: ${e.message}", e)
        }
    }

    private suspend fun fetchFiles(agentId: String) {
        try {
            val response = rpcClient.request(
                "agents.files.list",
                buildJsonObject { put("agentId", agentId) }
            )
            if (!response.ok) {
                Log.w(TAG, "agents.files.list failed: ${response.error?.message}")
                return
            }

            val filesArray = response.payload?.jsonObject
                ?.get("files")?.jsonArray ?: return

            val highlightedNames = setOf("SOUL.md", "MEMORY.md", "HEARTBEAT.md")
            val fileList = filesArray.map { element ->
                val obj = element.jsonObject
                val name = obj["name"]?.jsonPrimitive?.content ?: ""
                AgentFile(
                    path = name,
                    name = name,
                    size = obj["size"]?.jsonPrimitive?.longOrNull
                )
            }.sortedWith(
                compareByDescending<AgentFile> { it.name in highlightedNames }
                    .thenBy { it.name }
            )

            _files.value = fileList
        } catch (e: Exception) {
            Log.e(TAG, "fetchFiles error: ${e.message}", e)
        }
    }

    private suspend fun fetchSessions(agentId: String) {
        try {
            val response = rpcClient.request(
                "sessions.list",
                buildJsonObject {
                    put("agentId", agentId)
                    put("limit", 10)
                    put("includeDerivedTitles", true)
                }
            )
            if (!response.ok) {
                Log.w(TAG, "sessions.list failed: ${response.error?.message}")
                return
            }

            val sessionsArray = response.payload?.jsonObject
                ?.get("sessions")?.jsonArray ?: return

            val sessionList = sessionsArray.map { element ->
                val obj = element.jsonObject
                AgentSession(
                    key = obj["key"]?.jsonPrimitive?.content
                        ?: obj["id"]?.jsonPrimitive?.content ?: "",
                    title = obj["title"]?.jsonPrimitive?.content
                        ?: obj["derivedTitle"]?.jsonPrimitive?.content
                        ?: obj["displayName"]?.jsonPrimitive?.content,
                    status = obj["status"]?.jsonPrimitive?.content,
                    updatedAt = obj["updatedAt"]?.jsonPrimitive?.longOrNull,
                    model = obj["model"]?.jsonPrimitive?.content
                )
            }

            _sessions.value = sessionList
        } catch (e: Exception) {
            Log.e(TAG, "fetchSessions error: ${e.message}", e)
        }
    }
}
