package com.tenaza.service

import android.content.Context
import android.util.Log
import com.tenaza.data.local.prefs.AppPreferences
import com.tenaza.data.remote.ws.ConnectionState
import com.tenaza.data.remote.ws.GatewayFrame
import com.tenaza.data.repository.ConnectionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

private const val TAG = "GatewayEventListener"

class GatewayEventListener(
    private val context: Context,
    private val connectionRepository: ConnectionRepository,
    private val appPreferences: AppPreferences,
    private val scope: CoroutineScope
) {

    private var eventJob: Job? = null
    private var connectionJob: Job? = null
    private val notifiedApprovalIds = LinkedHashSet<String>()

    fun start() {
        startEventListener()
        startConnectionMonitor()
    }

    fun stop() {
        eventJob?.cancel()
        eventJob = null
        connectionJob?.cancel()
        connectionJob = null
    }

    private fun startEventListener() {
        eventJob?.cancel()
        eventJob = scope.launch {
            connectionRepository.frames.collect { frame ->
                if (frame is GatewayFrame.Event) {
                    handleEvent(frame)
                }
            }
        }
    }

    private fun startConnectionMonitor() {
        connectionJob?.cancel()
        connectionJob = scope.launch {
            var wasConnected = false
            connectionRepository.connectionState.collectLatest { state ->
                when (state) {
                    is ConnectionState.Connected -> {
                        wasConnected = true
                    }
                    is ConnectionState.Disconnected,
                    is ConnectionState.Error -> {
                        if (wasConnected && areNotificationsEnabled()) {
                            wasConnected = false
                            val reason = if (state is ConnectionState.Error) state.reason else "Disconnected"
                            NotificationHelper.showAlertNotification(
                                context,
                                title = "Gateway Disconnected",
                                message = reason
                            )
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    private suspend fun handleEvent(event: GatewayFrame.Event) {
        if (!areNotificationsEnabled()) return

        try {
            when (event.event) {
                "exec.approval.requested" -> handleApprovalRequested(event, kind = "exec")
                "plugin.approval.requested" -> handleApprovalRequested(event, kind = "plugin")
                "exec.approval.resolved", "plugin.approval.resolved" -> handleApprovalResolved(event)
                "agent" -> handleAgentEvent(event)
                "health" -> handleHealthEvent(event)
                "cron" -> handleCronEvent(event)
                else -> {}
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error procesando evento ${event.event}", e)
        }
    }

    private fun handleApprovalRequested(event: GatewayFrame.Event, kind: String) {
        val payload = event.payload?.jsonObject ?: return
        val approvalObj = (payload["approval"] as? JsonObject) ?: payload
        val approvalId = (approvalObj["id"] as? JsonPrimitive)?.content
            ?: (payload["id"] as? JsonPrimitive)?.content
            ?: (payload["requestId"] as? JsonPrimitive)?.content
            ?: return

        if (!rememberApprovalId(approvalId)) return

        val presentation = approvalObj["presentation"] as? JsonObject
            ?: payload["presentation"] as? JsonObject
        val requestObj = approvalObj["request"] as? JsonObject
            ?: payload["request"] as? JsonObject

        val agentId = (presentation?.get("agentId") as? JsonPrimitive)?.content
            ?: (requestObj?.get("agentId") as? JsonPrimitive)?.content
            ?: (approvalObj["agentId"] as? JsonPrimitive)?.content
            ?: "agent"

        val summary = (presentation?.get("commandText") as? JsonPrimitive)?.content
            ?: (presentation?.get("title") as? JsonPrimitive)?.content
            ?: (requestObj?.get("command") as? JsonPrimitive)?.content
            ?: (requestObj?.get("description") as? JsonPrimitive)?.content
            ?: (payload["command"] as? JsonPrimitive)?.content
            ?: "Approval requested"

        val detail = (presentation?.get("description") as? JsonPrimitive)?.content
        val body = if (!detail.isNullOrBlank() && detail != summary) "$summary\n$detail" else summary

        Log.d(TAG, "Approval ($kind) solicitado: agent=$agentId, id=$approvalId")
        NotificationHelper.showApprovalNotification(
            context = context,
            title = "Approval: $agentId",
            message = body,
            approvalId = approvalId,
            approvalKind = kind
        )
    }

    private fun handleApprovalResolved(event: GatewayFrame.Event) {
        val payload = event.payload?.jsonObject ?: return
        val approvalId = (payload["id"] as? JsonPrimitive)?.content ?: return
        try {
            androidx.core.app.NotificationManagerCompat.from(context).cancel(approvalId.hashCode())
        } catch (_: SecurityException) {
        }
    }

    private fun handleAgentEvent(event: GatewayFrame.Event) {
        val payload = event.payload?.jsonObject ?: return
        val stream = (payload["stream"] as? JsonPrimitive)?.content
        val data = payload["data"] as? JsonObject

        if (stream == "lifecycle") {
            val phase = (data?.get("phase") as? JsonPrimitive)?.content
            if (phase == "waiting-approval" || phase == "exec-approval") {
                val approvalId = (data["approvalId"] as? JsonPrimitive)?.content
                    ?: (data["requestId"] as? JsonPrimitive)?.content
                    ?: return
                if (!rememberApprovalId(approvalId)) return

                val agentId = (payload["agentId"] as? JsonPrimitive)?.content
                    ?: (data["agentId"] as? JsonPrimitive)?.content
                    ?: "agent"
                val command = (data["command"] as? JsonPrimitive)?.content
                    ?: (data["description"] as? JsonPrimitive)?.content
                    ?: "Exec request"

                NotificationHelper.showApprovalNotification(
                    context = context,
                    title = "Approval: $agentId",
                    message = command,
                    approvalId = approvalId,
                    approvalKind = "exec"
                )
            }
        }
    }

    private fun handleHealthEvent(event: GatewayFrame.Event) {
        val payload = event.payload?.jsonObject ?: return
        val status = (payload["status"] as? JsonPrimitive)?.content
        val channel = (payload["channel"] as? JsonPrimitive)?.content

        if (status == "disconnected" && channel != null) {
            NotificationHelper.showAlertNotification(
                context = context,
                title = "Channel Disconnected",
                message = "Channel '$channel' lost connection"
            )
        }
    }

    private fun handleCronEvent(event: GatewayFrame.Event) {
        val payload = event.payload?.jsonObject ?: return
        val jobObj = payload["job"] as? JsonObject
        val stateObj = jobObj?.get("state") as? JsonObject
        val status = (payload["status"] as? JsonPrimitive)?.content
            ?: (stateObj?.get("lastRunStatus") as? JsonPrimitive)?.content
        val cronName = (jobObj?.get("name") as? JsonPrimitive)?.content
            ?: (payload["cronId"] as? JsonPrimitive)?.content
            ?: (payload["id"] as? JsonPrimitive)?.content
            ?: "cron"
        val error = (payload["error"] as? JsonPrimitive)?.content
            ?: (stateObj?.get("lastError") as? JsonPrimitive)?.content

        if (status == "failed" || status == "error") {
            NotificationHelper.showAlertNotification(
                context = context,
                title = "Cron Failed: $cronName",
                message = error ?: "Cron execution failed"
            )
        }
    }

    @Synchronized
    private fun rememberApprovalId(id: String): Boolean {
        if (!notifiedApprovalIds.add(id)) return false
        while (notifiedApprovalIds.size > 128) {
            val oldest = notifiedApprovalIds.iterator().next()
            notifiedApprovalIds.remove(oldest)
        }
        return true
    }

    private suspend fun areNotificationsEnabled(): Boolean {
        return appPreferences.getNotificationsEnabled().first()
    }
}
