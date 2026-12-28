package com.tenaza.ui.chat

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaza.data.remote.ChatStreamParser
import com.tenaza.data.remote.GatewayRpcClient
import com.tenaza.data.remote.loadAgentsFromGateway
import com.tenaza.data.remote.ws.ConnectionState
import com.tenaza.data.remote.ws.GatewayFrame
import com.tenaza.data.repository.ConnectionRepository
import com.tenaza.domain.model.ChatMessage
import com.tenaza.domain.model.ChatSession
import com.tenaza.ui.dashboard.AgentInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

private const val TAG = "ChatVM"

class ChatViewModel(
    private val rpcClient: GatewayRpcClient,
    private val connectionRepository: ConnectionRepository
) : ViewModel() {

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _currentAgent = MutableStateFlow<ChatSession?>(null)
    val currentAgent: StateFlow<ChatSession?> = _currentAgent.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _agents = MutableStateFlow<List<AgentInfo>>(emptyList())
    val agents: StateFlow<List<AgentInfo>> = _agents.asStateFlow()

    private var currentRunId: String? = null
    private var streamJob: Job? = null

    init {
        loadAgents()
        observeConnection()
        collectChatEvents()
    }

    private fun observeConnection() {
        viewModelScope.launch {
            connectionRepository.connectionState.collect { state ->
                if (state is ConnectionState.Connected) {
                    if (_agents.value.isEmpty()) {
                        loadAgents()
                    }
                    val active = _currentAgent.value
                    if (active != null && active.sessionKey == null) {
                        createRemoteSession(active.agentId, active.agentName)
                    }
                }
            }
        }
    }

    fun loadAgents() {
        viewModelScope.launch {
            _agents.value = loadAgentsFromGateway(rpcClient)
        }
    }

    /**
     * Colecta eventos "chat" del gateway (protocolo v4 + v3):
     * soporta snapshot inicial en payload.message + appends incrementales en payload.deltaText + replace.
     */
    private fun collectChatEvents() {
        viewModelScope.launch {
            connectionRepository.frames.collect { frame ->
                if (frame !is GatewayFrame.Event || frame.event != "chat") return@collect
                val payload = frame.payload?.jsonObject ?: return@collect
                val sessionKey = payload["sessionKey"]?.jsonPrimitive?.content

                val session = _currentAgent.value
                if (session?.sessionKey == null || session.sessionKey != sessionKey) return@collect

                val currentText = _messages.value
                    .lastOrNull { it.role == "assistant" && it.isStreaming }?.text.orEmpty()

                when (val update = ChatStreamParser.resolveChatEvent(payload, currentText)) {
                    is ChatStreamParser.StreamUpdate.Delta -> {
                        ensureStreamingAssistantPlaceholder()
                        replaceAssistantMessage(update.fullText)
                    }
                    is ChatStreamParser.StreamUpdate.Final -> {
                        if (update.fullText != null) {
                            ensureStreamingAssistantPlaceholder()
                            replaceAssistantMessage(update.fullText)
                        }
                        finalizeAssistantMessage()
                    }
                    is ChatStreamParser.StreamUpdate.Error -> {
                        ensureStreamingAssistantPlaceholder()
                        handleStreamError(update.errorMessage)
                    }
                    is ChatStreamParser.StreamUpdate.Aborted -> {
                        finalizeAssistantMessage()
                    }
                    is ChatStreamParser.StreamUpdate.Status,
                    is ChatStreamParser.StreamUpdate.Ignored -> {}
                }
            }
        }
    }

    fun selectAgent(agentId: String, agentName: String) {
        _messages.value = emptyList()
        _isGenerating.value = false
        currentRunId = null
        streamJob?.cancel()

        _currentAgent.value = ChatSession(agentId = agentId, agentName = agentName)
        Log.i(TAG, "Agente seleccionado: $agentName ($agentId)")
        createRemoteSession(agentId, agentName)
    }

    private fun createRemoteSession(agentId: String, agentName: String) {
        viewModelScope.launch {
            try {
                val response = rpcClient.request("sessions.create", buildJsonObject {
                    put("agentId", agentId)
                })
                if (response.ok) {
                    val payloadObj = response.payload?.jsonObject
                    val sessionKey = payloadObj?.get("key")?.jsonPrimitive?.content
                        ?: payloadObj?.get("sessionKey")?.jsonPrimitive?.content
                    if (!sessionKey.isNullOrBlank()) {
                        _currentAgent.value = ChatSession(
                            agentId = agentId,
                            agentName = agentName,
                            sessionKey = sessionKey
                        )
                        Log.i(TAG, "Sesión creada: $sessionKey")
                        loadHistory(sessionKey)
                    }
                } else {
                    val err = response.error?.toUserFriendlyMessage() ?: "Could not create session"
                    Log.w(TAG, "Error creando sesión: $err")
                    _messages.value = listOf(
                        ChatMessage(
                            id = UUID.randomUUID().toString(),
                            role = "assistant",
                            text = "Error creating session: $err",
                            isStreaming = false
                        )
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error creando sesión: ${e.message}")
                _messages.value = listOf(
                    ChatMessage(
                        id = UUID.randomUUID().toString(),
                        role = "assistant",
                        text = "Error creating session: ${e.message ?: "Connection timeout"}",
                        isStreaming = false
                    )
                )
            }
        }
    }

    fun sendMessage(text: String) {
        val session = _currentAgent.value ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        val sessionKey = session.sessionKey
        if (sessionKey.isNullOrBlank()) {
            _messages.value = _messages.value + ChatMessage(
                id = UUID.randomUUID().toString(),
                role = "assistant",
                text = "Session is still initializing or gateway is disconnected. Reconnect and try again.",
                isStreaming = false
            )
            createRemoteSession(session.agentId, session.agentName)
            return
        }

        _messages.value = _messages.value + ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "user",
            text = trimmed
        )

        _messages.value = _messages.value + ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "assistant",
            text = "",
            isStreaming = true
        )
        _isGenerating.value = true

        val idempotencyKey = UUID.randomUUID().toString()
        currentRunId = idempotencyKey

        streamJob = viewModelScope.launch {
            try {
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
                    handleStreamError(response.error?.toUserFriendlyMessage() ?: "Error sending message")
                } else {
                    val runId = response.payload?.jsonObject?.get("runId")?.jsonPrimitive?.content
                    if (!runId.isNullOrBlank()) currentRunId = runId
                    Log.i(TAG, "chat.send ok, runId=$currentRunId")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error en sendMessage: ${e.message}")
                handleStreamError(e.message ?: "Connection error")
            }
        }
    }

    fun abort() {
        val session = _currentAgent.value ?: return
        val sessionKey = session.sessionKey ?: return
        if (!_isGenerating.value) return

        viewModelScope.launch {
            try {
                rpcClient.request("chat.abort", buildJsonObject {
                    put("sessionKey", sessionKey)
                })
            } catch (e: Exception) {
                Log.w(TAG, "Error en abort: ${e.message}")
            }
        }
    }

    fun clearAgent() {
        _currentAgent.value = null
        _messages.value = emptyList()
        _isGenerating.value = false
        currentRunId = null
        streamJob?.cancel()
    }

    private suspend fun loadHistory(sessionKey: String) {
        try {
            val response = rpcClient.request(
                "chat.history",
                buildJsonObject {
                    put("sessionKey", sessionKey)
                    put("limit", 50)
                }
            )
            if (!response.ok) {
                Log.w(TAG, "chat.history failed: ${response.error?.message}")
                return
            }

            val payload = response.payload?.jsonObject ?: return
            val messagesArray = payload["messages"]?.jsonArray ?: return

            val historyMessages = messagesArray.mapNotNull { element ->
                val msg = element.jsonObject
                val role = msg["role"]?.jsonPrimitive?.content ?: return@mapNotNull null
                if (role != "user" && role != "assistant") return@mapNotNull null

                val text = ChatStreamParser.extractMessageText(msg) ?: return@mapNotNull null
                if (text.isBlank()) return@mapNotNull null

                ChatMessage(
                    id = UUID.randomUUID().toString(),
                    role = role,
                    text = text,
                    isStreaming = false
                )
            }

            if (historyMessages.isNotEmpty()) {
                _messages.value = historyMessages
                Log.i(TAG, "Historial cargado: ${historyMessages.size} mensajes")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error cargando historial: ${e.message}")
        }
    }

    private fun ensureStreamingAssistantPlaceholder() {
        val hasStreaming = _messages.value.any { it.role == "assistant" && it.isStreaming }
        if (!hasStreaming) {
            _isGenerating.value = true
            _messages.value = _messages.value + ChatMessage(
                id = UUID.randomUUID().toString(),
                role = "assistant",
                text = "",
                isStreaming = true
            )
        }
    }

    private fun replaceAssistantMessage(text: String) {
        val current = _messages.value.toMutableList()
        val lastIndex = current.indexOfLast { it.role == "assistant" && it.isStreaming }
        if (lastIndex >= 0) {
            current[lastIndex] = current[lastIndex].copy(text = text)
            _messages.value = current
        }
    }

    private fun finalizeAssistantMessage() {
        _isGenerating.value = false
        currentRunId = null
        val current = _messages.value.toMutableList()
        val lastIndex = current.indexOfLast { it.role == "assistant" && it.isStreaming }
        if (lastIndex >= 0) {
            current[lastIndex] = current[lastIndex].copy(isStreaming = false)
            _messages.value = current
        }
    }

    private fun handleStreamError(errorMessage: String) {
        _isGenerating.value = false
        currentRunId = null
        val current = _messages.value.toMutableList()
        val lastIndex = current.indexOfLast { it.role == "assistant" && it.isStreaming }
        if (lastIndex >= 0) {
            val existing = current[lastIndex].text
            val errorText = if (existing.isBlank()) "Error: $errorMessage"
            else "$existing\n\n[Error: $errorMessage]"
            current[lastIndex] = current[lastIndex].copy(text = errorText, isStreaming = false)
            _messages.value = current
        }
    }
}
