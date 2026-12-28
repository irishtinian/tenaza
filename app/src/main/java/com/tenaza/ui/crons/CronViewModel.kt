package com.tenaza.ui.crons

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaza.data.remote.GatewayRpcClient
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val TAG = "CronVM"

data class CronJob(
    val id: String,
    val agentId: String,
    val label: String,
    val schedule: String,
    val enabled: Boolean,
    val lastRunAt: Long?,
    val lastStatus: String?,
    val nextRunAt: Long?
)

data class CronUiState(
    val isLoading: Boolean = true,
    val jobs: List<CronJob> = emptyList(),
    val error: String? = null
)

class CronViewModel(
    private val rpcClient: GatewayRpcClient,
    private val connectionRepository: ConnectionRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(CronUiState())
    val uiState: StateFlow<CronUiState> = _uiState.asStateFlow()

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
                    is ConnectionState.Disconnected -> {
                        _uiState.value = _uiState.value.copy(isLoading = false)
                    }
                    is ConnectionState.Error -> {
                        if (_uiState.value.jobs.isEmpty()) {
                            _uiState.value = _uiState.value.copy(
                                isLoading = false,
                                error = state.reason
                            )
                        }
                    }
                    else -> {}
                }
            }
        }
        viewModelScope.launch {
            connectionRepository.frames.collect { frame ->
                if (frame is GatewayFrame.Event) {
                    when (frame.event) {
                        "cron.inventory.changed", "cron" -> refresh(silent = true)
                    }
                }
            }
        }
    }

    fun refresh(silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) {
                _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            }
            try {
                val response = rpcClient.request("cron.list", buildJsonObject {
                    put("includeDisabled", true)
                })
                if (!response.ok) {
                    val msg = response.error?.toUserFriendlyMessage() ?: "Error en cron.list"
                    Log.w(TAG, "cron.list failed: $msg")
                    _uiState.value = _uiState.value.copy(isLoading = false, error = msg)
                    return@launch
                }

                val payload = response.payload?.jsonObject
                val jobsArray = payload?.get("jobs")?.jsonArray
                if (jobsArray == null) {
                    _uiState.value = _uiState.value.copy(isLoading = false, jobs = emptyList())
                    return@launch
                }

                val jobs = jobsArray.mapNotNull { element ->
                    try {
                        val obj = element.jsonObject
                        val scheduleObj = obj["schedule"] as? JsonObject
                        val scheduleKind = scheduleObj?.get("kind")?.jsonPrimitive?.content
                            ?: obj["scheduleKind"]?.jsonPrimitive?.content
                        val scheduleText = when (scheduleKind) {
                            "cron" -> {
                                val expr = scheduleObj?.get("expr")?.jsonPrimitive?.content ?: "cron"
                                val tz = scheduleObj?.get("tz")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                                if (tz != null) "$expr ($tz)" else expr
                            }
                            "every" -> {
                                val ms = scheduleObj?.get("everyMs")?.jsonPrimitive?.longOrNull ?: 0L
                                formatInterval(ms)
                            }
                            "at" -> {
                                val at = scheduleObj?.get("at")?.jsonPrimitive?.content ?: ""
                                "at $at"
                            }
                            "on-exit" -> "on-exit"
                            "stream" -> "stream"
                            "event" -> {
                                val src = scheduleObj?.get("source")?.jsonPrimitive?.content ?: "event"
                                "event ($src)"
                            }
                            else -> scheduleKind ?: "?"
                        }

                        val stateObj = obj["state"] as? JsonObject
                        CronJob(
                            id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                            agentId = obj["agentId"]?.jsonPrimitive?.content
                                ?: obj["effectiveAgentId"]?.jsonPrimitive?.content
                                ?: "",
                            label = obj["displayName"]?.jsonPrimitive?.content
                                ?: obj["label"]?.jsonPrimitive?.content
                                ?: obj["name"]?.jsonPrimitive?.content
                                ?: "",
                            schedule = scheduleText,
                            enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                            lastRunAt = stateObj?.get("lastRunAtMs")?.jsonPrimitive?.longOrNull
                                ?: obj["lastRunAtMs"]?.jsonPrimitive?.longOrNull,
                            lastStatus = stateObj?.get("lastRunStatus")?.jsonPrimitive?.content
                                ?: stateObj?.get("lastStatus")?.jsonPrimitive?.content
                                ?: obj["lastRunStatus"]?.jsonPrimitive?.content,
                            nextRunAt = stateObj?.get("nextRunAtMs")?.jsonPrimitive?.longOrNull
                                ?: obj["nextRunAtMs"]?.jsonPrimitive?.longOrNull
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Error parseando cron job: ${e.message}")
                        null
                    }
                }

                _uiState.value = _uiState.value.copy(isLoading = false, jobs = jobs, error = null)
                Log.d(TAG, "Cargados ${jobs.size} cron jobs")
            } catch (e: Exception) {
                Log.e(TAG, "Error en refresh: ${e.message}", e)
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = e.message ?: "Error desconocido"
                )
            }
        }
    }

    private fun formatInterval(ms: Long): String {
        if (ms <= 0L) return "interval"
        val seconds = ms / 1000
        val minutes = seconds / 60
        val hours = minutes / 60
        return when {
            hours > 0 -> "cada ${hours}h"
            minutes > 0 -> "cada ${minutes}m"
            else -> "cada ${seconds}s"
        }
    }

    fun toggleEnabled(jobId: String, enabled: Boolean) {
        viewModelScope.launch {
            try {
                val response = rpcClient.request("cron.update", buildJsonObject {
                    put("id", jobId)
                    put("patch", buildJsonObject {
                        put("enabled", enabled)
                    })
                })

                if (response.ok) {
                    _uiState.value = _uiState.value.copy(
                        jobs = _uiState.value.jobs.map { job ->
                            if (job.id == jobId) job.copy(enabled = enabled) else job
                        }
                    )
                } else {
                    _uiState.value = _uiState.value.copy(
                        error = "Error al actualizar: ${response.error?.toUserFriendlyMessage()}"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "toggleEnabled error: ${e.message}", e)
                _uiState.value = _uiState.value.copy(error = e.message)
            }
        }
    }

    fun runNow(jobId: String) {
        viewModelScope.launch {
            try {
                val response = rpcClient.request("cron.run", buildJsonObject {
                    put("id", jobId)
                    put("mode", "force")
                })

                if (response.ok) {
                    Log.d(TAG, "Cron $jobId encolado manualmente")
                    refresh(silent = true)
                } else {
                    _uiState.value = _uiState.value.copy(
                        error = "Error al ejecutar: ${response.error?.toUserFriendlyMessage()}"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "runNow error: ${e.message}", e)
                _uiState.value = _uiState.value.copy(error = e.message)
            }
        }
    }

    fun deleteJob(jobId: String) {
        viewModelScope.launch {
            try {
                val response = rpcClient.request("cron.remove", buildJsonObject {
                    put("id", jobId)
                })

                if (response.ok) {
                    _uiState.value = _uiState.value.copy(
                        jobs = _uiState.value.jobs.filter { it.id != jobId }
                    )
                } else {
                    _uiState.value = _uiState.value.copy(
                        error = "Error al eliminar: ${response.error?.toUserFriendlyMessage()}"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "deleteJob error: ${e.message}", e)
                _uiState.value = _uiState.value.copy(error = e.message)
            }
        }
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }
}
