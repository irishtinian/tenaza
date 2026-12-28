package com.tenaza.ui.dashboard

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaza.data.remote.GatewayRpcClient
import com.tenaza.data.remote.loadAgentsFromGateway
import com.tenaza.data.remote.ws.ConnectionState
import com.tenaza.data.remote.ws.GatewayFrame
import com.tenaza.data.repository.ConnectionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val TAG = "DashboardVM"

data class AgentInfo(
    val id: String,
    val displayName: String,
    val emoji: String,
    val model: String,
    val fallbacks: List<String> = emptyList()
)

data class ChannelInfo(
    val name: String,
    val configured: Boolean,
    val running: Boolean,
    val botUsername: String?
)

data class HealthInfo(
    val ok: Boolean,
    val uptimeMs: Long,
    val channels: List<ChannelInfo>
)

data class AgentCost(
    val agentId: String,
    val agentName: String,
    val tokens: Long,
    val costUsd: Double
)

data class CostSummary(
    val totalTokens: Long,
    val totalCostUsd: Double,
    val perAgent: List<AgentCost>
)

data class PendingApproval(
    val id: String,
    val agentId: String,
    val command: String
)

data class DashboardUiState(
    val isLoading: Boolean = true,
    val health: HealthInfo? = null,
    val agents: List<AgentInfo> = emptyList(),
    val cronCount: Int = 0,
    val pendingApprovals: List<PendingApproval> = emptyList(),
    val costSummary: CostSummary? = null,
    val error: String? = null
)

class DashboardViewModel(
    private val rpcClient: GatewayRpcClient,
    private val connectionRepository: ConnectionRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    init {
        observeConnectionAndEvents()
        if (connectionRepository.connectionState.value is ConnectionState.Connected) {
            refresh()
        }
    }

    private fun observeConnectionAndEvents() {
        viewModelScope.launch {
            connectionRepository.connectionState.collect { state ->
                when (state) {
                    is ConnectionState.Connected -> refresh()
                    is ConnectionState.Error -> {
                        if (_uiState.value.health == null) {
                            _uiState.value = _uiState.value.copy(
                                isLoading = false,
                                error = state.reason
                            )
                        }
                    }
                    is ConnectionState.Disconnected -> {
                        _uiState.value = _uiState.value.copy(isLoading = false)
                    }
                    else -> {}
                }
            }
        }
        viewModelScope.launch {
            connectionRepository.frames.collect { frame ->
                if (frame !is GatewayFrame.Event) return@collect
                when (frame.event) {
                    "cron.inventory.changed" -> fetchCrons()
                    "exec.approval.requested" -> {
                        val payload = frame.payload as? JsonObject ?: return@collect
                        val id = payload["id"]?.jsonPrimitive?.content
                            ?: payload["requestId"]?.jsonPrimitive?.content
                            ?: return@collect
                        val req = payload["request"] as? JsonObject
                        val agentId = req?.get("agentId")?.jsonPrimitive?.content
                            ?: payload["agentId"]?.jsonPrimitive?.content
                            ?: "agent"
                        val cmd = req?.get("command")?.jsonPrimitive?.content
                            ?: req?.get("description")?.jsonPrimitive?.content
                            ?: payload["command"]?.jsonPrimitive?.content
                            ?: "Exec approval requested"
                        val current = _uiState.value.pendingApprovals
                        if (current.none { it.id == id }) {
                            _uiState.value = _uiState.value.copy(
                                pendingApprovals = listOf(PendingApproval(id, agentId, cmd)) + current
                            )
                        }
                    }
                    "exec.approval.resolved" -> {
                        val payload = frame.payload as? JsonObject ?: return@collect
                        val id = payload["id"]?.jsonPrimitive?.content
                            ?: payload["requestId"]?.jsonPrimitive?.content
                            ?: return@collect
                        _uiState.value = _uiState.value.copy(
                            pendingApprovals = _uiState.value.pendingApprovals.filterNot { it.id == id }
                        )
                    }
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            try {
                // Cargar agentes primero o en paralelo para resolver nombres en costos
                val agentsJob = launch { fetchAgents() }
                val healthJob = launch { fetchHealth() }
                val cronsJob = launch { fetchCrons() }
                val approvalsJob = launch { fetchPendingApprovals() }

                agentsJob.join()
                val costsJob = launch { fetchCosts() }

                healthJob.join()
                cronsJob.join()
                approvalsJob.join()
                costsJob.join()

                _uiState.value = _uiState.value.copy(isLoading = false)
            } catch (e: Exception) {
                Log.e(TAG, "Error en refresh: ${e.message}", e)
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = e.message ?: "Error desconocido"
                )
            }
        }
    }

    private suspend fun fetchHealth() {
        try {
            val response = rpcClient.request("health")
            if (!response.ok) {
                _uiState.value = _uiState.value.copy(
                    health = HealthInfo(ok = false, uptimeMs = 0, channels = emptyList())
                )
                return
            }

            val payload = response.payload?.jsonObject ?: return
            val ok = payload["ok"]?.jsonPrimitive?.booleanOrNull ?: true
            val uptimeMs = payload["uptimeMs"]?.jsonPrimitive?.longOrNull
                ?: connectionRepository.currentGatewayUptimeMs()
                ?: 0L

            val channels = mutableListOf<ChannelInfo>()
            val channelsObj = payload["channels"] as? JsonObject
            channelsObj?.forEach { (name, value) ->
                val ch = value as? JsonObject ?: return@forEach
                val configured = ch["configured"]?.jsonPrimitive?.booleanOrNull ?: false
                val running = ch["running"]?.jsonPrimitive?.booleanOrNull ?: false
                val botUsername = (ch["probe"] as? JsonObject)
                    ?.get("bot")?.let { it as? JsonObject }
                    ?.get("username")?.jsonPrimitive?.content
                channels.add(ChannelInfo(name, configured, running, botUsername))
            }

            _uiState.value = _uiState.value.copy(
                health = HealthInfo(ok = ok, uptimeMs = uptimeMs, channels = channels)
            )
        } catch (e: Exception) {
            Log.e(TAG, "fetchHealth error: ${e.message}", e)
            _uiState.value = _uiState.value.copy(
                health = HealthInfo(ok = false, uptimeMs = 0, channels = emptyList())
            )
        }
    }

    private suspend fun fetchAgents() {
        try {
            val agents = loadAgentsFromGateway(rpcClient)
            _uiState.value = _uiState.value.copy(agents = agents)
        } catch (e: Exception) {
            Log.e(TAG, "fetchAgents error: ${e.message}", e)
        }
    }

    private suspend fun fetchPendingApprovals() {
        try {
            val response = rpcClient.request("exec.approval.list")
            if (!response.ok) return
            val payload = response.payload as? JsonObject ?: return
            val arr = payload["approvals"]?.jsonArray
                ?: payload["pending"]?.jsonArray
                ?: payload["items"]?.jsonArray
                ?: return
            val parsed = arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.content
                    ?: obj["requestId"]?.jsonPrimitive?.content
                    ?: return@mapNotNull null
                val req = obj["request"] as? JsonObject
                val agentId = req?.get("agentId")?.jsonPrimitive?.content
                    ?: obj["agentId"]?.jsonPrimitive?.content
                    ?: "agent"
                val cmd = req?.get("command")?.jsonPrimitive?.content
                    ?: req?.get("description")?.jsonPrimitive?.content
                    ?: obj["command"]?.jsonPrimitive?.content
                    ?: "Exec approval requested"
                PendingApproval(id = id, agentId = agentId, command = cmd)
            }
            _uiState.value = _uiState.value.copy(pendingApprovals = parsed)
        } catch (e: Exception) {
            Log.d(TAG, "exec.approval.list skipped: ${e.message}")
        }
    }

    fun resolveApproval(approvalId: String, allow: Boolean) {
        viewModelScope.launch {
            try {
                val decision = if (allow) "allow-once" else "deny"
                val response = rpcClient.request(
                    "exec.approval.resolve",
                    buildJsonObject {
                        put("id", approvalId)
                        put("decision", decision)
                    }
                )
                if (response.ok) {
                    _uiState.value = _uiState.value.copy(
                        pendingApprovals = _uiState.value.pendingApprovals.filterNot { it.id == approvalId }
                    )
                } else {
                    _uiState.value = _uiState.value.copy(
                        error = response.error?.message ?: "Failed to resolve approval"
                    )
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(error = e.message ?: "Failed to resolve approval")
            }
        }
    }

    private suspend fun fetchCrons() {
        try {
            val response = rpcClient.request("cron.list", buildJsonObject {
                put("includeDisabled", true)
            })
            if (!response.ok) {
                Log.w(TAG, "cron.list failed: ${response.error?.message}")
                return
            }

            val payload = response.payload?.jsonObject ?: return
            val jobs = payload["jobs"]?.jsonArray ?: return
            _uiState.value = _uiState.value.copy(cronCount = jobs.size)
        } catch (e: Exception) {
            Log.e(TAG, "fetchCrons error: ${e.message}", e)
        }
    }

    private suspend fun fetchCosts() {
        try {
            val response = rpcClient.request(
                "sessions.list",
                buildJsonObject {
                    put("limit", 100)
                    put("includeDerivedTitles", false)
                    put("includeLastMessage", false)
                }
            )
            if (!response.ok) {
                Log.w(TAG, "sessions.list failed: ${response.error?.message}")
                return
            }

            val payload = response.payload?.jsonObject ?: return
            val sessions = payload["sessions"]?.jsonArray ?: return

            val tokensMap = mutableMapOf<String, Long>()
            val costMap = mutableMapOf<String, Double>()

            for (element in sessions) {
                val session = element.jsonObject
                val key = session["key"]?.jsonPrimitive?.content ?: continue
                val explicitAgentId = session["agentId"]?.jsonPrimitive?.content
                val tokens = session["totalTokens"]?.jsonPrimitive?.longOrNull
                    ?: session["totalTokens"]?.jsonPrimitive?.intOrNull?.toLong()
                    ?: 0L
                val cost = session["estimatedCostUsd"]?.jsonPrimitive?.doubleOrNull ?: 0.0

                val agentId = if (!explicitAgentId.isNullOrBlank()) {
                    explicitAgentId
                } else {
                    val parts = key.split(":")
                    if (parts.size >= 2) parts[1] else key
                }

                tokensMap[agentId] = (tokensMap[agentId] ?: 0L) + tokens
                costMap[agentId] = (costMap[agentId] ?: 0.0) + cost
            }

            val agentsList = _uiState.value.agents
            val perAgent = tokensMap.keys.map { id ->
                val name = agentsList.firstOrNull { it.id == id }?.displayName
                    ?: id.replaceFirstChar { it.uppercase() }
                AgentCost(
                    agentId = id,
                    agentName = name,
                    tokens = tokensMap[id] ?: 0L,
                    costUsd = costMap[id] ?: 0.0
                )
            }.sortedByDescending { it.costUsd }

            _uiState.value = _uiState.value.copy(
                costSummary = CostSummary(
                    totalTokens = tokensMap.values.sum(),
                    totalCostUsd = costMap.values.sum(),
                    perAgent = perAgent
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "fetchCosts error: ${e.message}", e)
        }
    }
}
