package com.tenaza.ui.connection

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaza.data.remote.ws.ConnectionState
import com.tenaza.data.repository.ConnectionRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ConnectionViewModel(
    private val connectionRepository: ConnectionRepository
) : ViewModel() {

    val connectionState: StateFlow<ConnectionState> = connectionRepository.connectionState
    val gatewayVersion: StateFlow<String?> = connectionRepository.gatewayVersion
    val negotiatedProtocol: StateFlow<Int?> = connectionRepository.negotiatedProtocol
    val grantedScopes: StateFlow<List<String>> = connectionRepository.grantedScopes

    val isPaired: StateFlow<Boolean> = connectionRepository.isPaired
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    init {
        connectIfPaired()
    }

    fun connectIfPaired() {
        viewModelScope.launch {
            connectionRepository.connectWithStoredCredentials()
        }
    }

    fun reconnect() {
        viewModelScope.launch {
            connectionRepository.forceReconnect()
        }
    }

    fun disconnect() {
        connectionRepository.disconnect()
    }
}
