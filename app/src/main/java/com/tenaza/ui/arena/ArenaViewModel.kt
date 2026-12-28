package com.tenaza.ui.arena

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaza.data.remote.ChatStreamParser
import com.tenaza.data.remote.GatewayRpcClient
import com.tenaza.data.remote.loadAgentsFromGateway
import com.tenaza.data.remote.ws.ConnectionState
import com.tenaza.data.remote.ws.GatewayFrame
import com.tenaza.data.repository.ConnectionRepository
import com.tenaza.domain.model.ArenaMessage
import com.tenaza.domain.model.ArenaParticipant
import com.tenaza.ui.dashboard.AgentInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "ArenaVM"
private const val MAX_PARTICIPANTS = 6
private const val MIN_PARTICIPANTS = 2

class ArenaViewModel(
    private val rpcClient: GatewayRpcClient,
    private val connectionRepository: ConnectionRepository
) : ViewModel() {

    private val _participants = MutableStateFlow<List<ArenaParticipant>>(emptyList())
    val participants: StateFlow<List<ArenaParticipant>> = _participants.asStateFlow()

    private val _messages = MutableStateFlow<List<ArenaMessage>>(emptyList())
    val messages: StateFlow<List<ArenaMessage>> = _messages.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _availableAgents = MutableStateFlow<List<AgentInfo>>(emptyList())
    val availableAgents: StateFlow<List<AgentInfo>> = _availableAgents.asStateFlow()

    private val _isSettingUp = MutableStateFlow(true)
    val isSettingUp: StateFlow<Boolean> = _isSettingUp.asStateFlow()

    private val activeStreamingMessages = ConcurrentHashMap<String, String>()

    init {
        loadAgents()
        observeConnection()
        collectChatEvents()
    }

    private fun observeConnection() {
        viewModelScope.launch {
            connectionRepository.connectionState.collect { state ->
                if (state is ConnectionState.Connected && _availableAgents.value.isEmpty()) {
                    loadAgents()
                }
            }
        }
    }

    fun loadAgents() {
        viewModelScope.launch {
            _availableAgents.value = loadAgentsFromGateway(rpcClient)
        }
    }

    private fun collectChatEvents() {
        viewModelScope.launch {
            connectionRepository.frames.collect { frame ->
                if (frame !is GatewayFrame.Event || frame.event != "chat") return@collect
                val payload = frame.payload?.jsonObject ?: return@collect
                val sessionKey = payload["sessionKey"]?.jsonPrimitive?.content ?: return@collect

                _participants.value.find { it.sessionKey == sessionKey } ?: return@collect
                val messageId = activeStreamingMessages[sessionKey] ?: return@collect

                val currentText = _messages.value.firstOrNull { it.id == messageId }?.text.orEmpty()

                when (val update = ChatStreamParser.resolveChatEvent(payload, currentText)) {
                    is ChatStreamParser.StreamUpdate.Delta -> {
                        updateMessage(messageId, update.fullText, isStreaming = true)
                    }
                    is ChatStreamParser.StreamUpdate.Final -> {
                        if (update.fullText != null) {
                            updateMessage(messageId, update.fullText, isStreaming = false)
                        } else {
                            finalizeMessage(messageId)
                        }
                        activeStreamingMessages.remove(sessionKey)
                        checkIfStillGenerating()
                    }
                    is ChatStreamParser.StreamUpdate.Error -> {
                        val existing = currentText
                        val errText = if (existing.isBlank()) "Error: ${update.errorMessage}"
                        else "$existing\n\n[Error: ${update.errorMessage}]"
                        updateMessage(messageId, errText, isStreaming = false)
                        activeStreamingMessages.remove(sessionKey)
                        checkIfStillGenerating()
                    }
                    is ChatStreamParser.StreamUpdate.Aborted -> {
                        finalizeMessage(messageId)
                        activeStreamingMessages.remove(sessionKey)
                        checkIfStillGenerating()
                    }
                    is ChatStreamParser.StreamUpdate.Status,
                    is ChatStreamParser.StreamUpdate.Ignored -> {}
                }
            }
        }
    }

    fun addAgent(agent: AgentInfo) {
        if (_participants.value.size >= MAX_PARTICIPANTS) return
        if (_participants.value.any { it.agentId == agent.id }) return

        _participants.value = _participants.value + ArenaParticipant(
            agentId = agent.id,
            agentName = agent.displayName,
            emoji = agent.emoji.ifBlank { "\uD83E\uDD16" }
        )
    }

    fun removeAgent(agentId: String) {
        _participants.value = _participants.value.filter { it.agentId != agentId }
    }

    fun startArena() {
        if (_participants.value.size < MIN_PARTICIPANTS) return

        viewModelScope.launch {
            try {
                val results = _participants.value.map { participant ->
                    async {
                        try {
                            val response = rpcClient.request("sessions.create", buildJsonObject {
                                put("agentId", participant.agentId)
                            })
                            if (response.ok) {
                                val payloadObj = response.payload?.jsonObject
                                val sessionKey = payloadObj?.get("key")?.jsonPrimitive?.content
                                    ?: payloadObj?.get("sessionKey")?.jsonPrimitive?.content
                                Log.d(TAG, "Sesión creada para ${participant.agentName}: $sessionKey")
                                participant.copy(sessionKey = sessionKey)
                            } else {
                                Log.w(TAG, "Error creando sesión para ${participant.agentName}: ${response.error?.message}")
                                participant
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Error creando sesión para ${participant.agentName}: ${e.message}")
                            participant
                        }
                    }
                }.awaitAll()

                val activeCount = results.count { it.sessionKey != null }
                _participants.value = results
                if (activeCount > 0) {
                    _isSettingUp.value = false
                    Log.d(TAG, "Arena iniciada con $activeCount sesiones activas")
                } else {
                    Log.w(TAG, "No se pudo crear ninguna sesión para Arena; permaneciendo en setup")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error iniciando arena: ${e.message}")
            }
        }
    }

    private fun parseMentions(text: String): Pair<List<ArenaParticipant>, List<String>> {
        val mentionRegex = Regex("""@([\w-]+)""")
        val mentions = mentionRegex.findAll(text).map { it.groupValues[1].lowercase() }.toList()
        val allParticipants = _participants.value.filter { it.sessionKey != null }

        if (mentions.isEmpty() || mentions.any { it == "todos" || it == "all" }) {
            return allParticipants to emptyList()
        }

        val targeted = allParticipants.filter { participant ->
            mentions.any { mention ->
                participant.agentName.lowercase().contains(mention) ||
                    participant.agentId.lowercase().contains(mention)
            }
        }

        val targetNames = targeted.map { it.agentName }
        return if (targeted.isEmpty()) {
            allParticipants to emptyList()
        } else {
            targeted to targetNames
        }
    }

    fun sendMessage(text: String) {
        if (text.isBlank()) return
        val trimmed = text.trim()
        val (targets, targetNames) = parseMentions(trimmed)

        _messages.value = _messages.value + ArenaMessage(
            id = UUID.randomUUID().toString(),
            agentId = null,
            agentName = "Tú",
            agentEmoji = "",
            role = "user",
            text = trimmed,
            targetAgents = targetNames
        )

        if (targets.isEmpty()) return
        _isGenerating.value = true

        targets.forEach { participant ->
            val sessionKey = participant.sessionKey ?: return@forEach
            val messageId = UUID.randomUUID().toString()
            activeStreamingMessages[sessionKey] = messageId

            _messages.value = _messages.value + ArenaMessage(
                id = messageId,
                agentId = participant.agentId,
                agentName = participant.agentName,
                agentEmoji = participant.emoji,
                role = "assistant",
                text = "",
                isStreaming = true
            )

            viewModelScope.launch {
                try {
                    val idempotencyKey = UUID.randomUUID().toString()
                    val response = rpcClient.request(
                        method = "chat.send",
                        params = buildJsonObject {
                            put("sessionKey", sessionKey)
                            put("message", trimmed)
                            put("idempotencyKey", idempotencyKey)
                        },
                        timeoutMs = 30_000L
                    )

                    if (!response.ok) {
                        val errorMsg = response.error?.toUserFriendlyMessage() ?: "Error enviando mensaje"
                        updateMessage(messageId, "Error: $errorMsg", isStreaming = false)
                        activeStreamingMessages.remove(sessionKey)
                        checkIfStillGenerating()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error enviando a ${participant.agentName}: ${e.message}")
                    updateMessage(messageId, "Error: ${e.message}", isStreaming = false)
                    activeStreamingMessages.remove(sessionKey)
                    checkIfStillGenerating()
                }
            }
        }
    }

    fun abort() {
        if (!_isGenerating.value) return
        _participants.value.filter { it.sessionKey != null }.forEach { participant ->
            viewModelScope.launch {
                try {
                    rpcClient.request("chat.abort", buildJsonObject {
                        put("sessionKey", participant.sessionKey!!)
                    })
                } catch (e: Exception) {
                    Log.w(TAG, "Error abortando ${participant.agentName}: ${e.message}")
                }
            }
        }
    }

    fun backToSetup() {
        abort()
        _isSettingUp.value = true
        _messages.value = emptyList()
        _isGenerating.value = false
        activeStreamingMessages.clear()
        _participants.value = _participants.value.map { it.copy(sessionKey = null) }
    }

    private fun updateMessage(messageId: String, text: String, isStreaming: Boolean) {
        val current = _messages.value.toMutableList()
        val index = current.indexOfFirst { it.id == messageId }
        if (index >= 0) {
            current[index] = current[index].copy(text = text, isStreaming = isStreaming)
            _messages.value = current
        }
    }

    private fun finalizeMessage(messageId: String) {
        val current = _messages.value.toMutableList()
        val index = current.indexOfFirst { it.id == messageId }
        if (index >= 0) {
            current[index] = current[index].copy(isStreaming = false)
            _messages.value = current
        }
    }

    private fun checkIfStillGenerating() {
        _isGenerating.value = activeStreamingMessages.isNotEmpty()
    }
}
