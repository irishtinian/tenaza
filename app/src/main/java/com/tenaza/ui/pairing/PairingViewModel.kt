package com.tenaza.ui.pairing

import android.os.Build
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaza.data.local.crypto.KeyStoreManager
import com.tenaza.data.local.prefs.AppPreferences
import com.tenaza.data.local.prefs.CredentialStore
import com.tenaza.data.remote.ws.ConnectionState
import com.tenaza.data.remote.ws.GatewayConnectParams
import com.tenaza.data.remote.ws.GatewayUrlValidator
import com.tenaza.data.repository.ConnectionRepository
import com.tenaza.domain.model.GatewayCredentials
import com.tenaza.domain.model.PairingPayload
import com.tenaza.domain.model.PairingState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class PairingViewModel(
    private val credentialStore: CredentialStore,
    private val keyStoreManager: KeyStoreManager,
    private val connectionRepository: ConnectionRepository,
    private val appPreferences: AppPreferences
) : ViewModel() {

    private val _state = MutableStateFlow<PairingState>(PairingState.Unpaired)
    val state: StateFlow<PairingState> = _state.asStateFlow()

    private val _manualUrlError = MutableStateFlow<String?>(null)
    val manualUrlError: StateFlow<String?> = _manualUrlError.asStateFlow()

    val lastGatewayUrl: Flow<String?> = appPreferences.getLastGatewayUrl()

    private var pairingJob: Job? = null

    fun onStartScanning() {
        _state.value = PairingState.Scanning
    }

    fun onQrDetected(payload: PairingPayload) {
        if (payload.isExpired()) {
            _state.value = PairingState.Error("QR code expired. Generate a new one from the gateway.")
            return
        }
        val validated = GatewayUrlValidator.validateAndNormalize(payload.toWebSocketUrl())
        if (validated is GatewayUrlValidator.ValidationResult.Invalid) {
            _state.value = PairingState.Error(validated.errorMessage)
            return
        }
        val wsUrl = (validated as GatewayUrlValidator.ValidationResult.Valid).normalizedWsUrl
        _state.value = PairingState.Connecting(wsUrl)
        pairingJob?.cancel()
        pairingJob = viewModelScope.launch {
            connectAndStore(wsUrl, payload.t.trim())
        }
    }

    fun onManualUrlSubmitted(url: String, token: String = "") {
        when (val result = GatewayUrlValidator.validateAndNormalize(url)) {
            is GatewayUrlValidator.ValidationResult.Invalid -> {
                _manualUrlError.value = result.errorMessage
                return
            }
            is GatewayUrlValidator.ValidationResult.Valid -> {
                _manualUrlError.value = null
                val wsUrl = result.normalizedWsUrl
                _state.value = PairingState.Connecting(wsUrl)
                pairingJob?.cancel()
                pairingJob = viewModelScope.launch {
                    connectAndStore(wsUrl, token.trim())
                }
            }
        }
    }

    fun onRetry() {
        pairingJob?.cancel()
        connectionRepository.disconnect()
        _state.value = PairingState.Unpaired
    }

    private suspend fun connectAndStore(wsUrl: String, token: String) {
        try {
            Log.i("PairingVM", "connectAndStore: $wsUrl")
            appPreferences.setLastGatewayUrl(wsUrl)
            connectionRepository.connectForPairing(wsUrl, token)

            val connState = withTimeout(30_000L) {
                connectionRepository.connectionState
                    .filter { it is ConnectionState.Connected || it is ConnectionState.Error }
                    .first()
            }
            Log.i("PairingVM", "connectAndStore: state=$connState")

            if (connState is ConnectionState.Error) {
                throw IllegalStateException(connState.reason)
            }

            val effectiveScopes = connectionRepository.grantedScopes.value
                .ifEmpty { GatewayConnectParams.DEFAULT_OPERATOR_SCOPES }

            val credentials = GatewayCredentials(
                gatewayUrl = wsUrl,
                token = token,
                deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                scopes = effectiveScopes
            )
            credentialStore.storeCredentials(credentials)
            _state.value = PairingState.Paired(credentials)
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            Log.w("PairingVM", "connectAndStore: TIMEOUT")
            connectionRepository.disconnect()
            _state.value = PairingState.Error("Connection timed out. Check the gateway URL, port, and firewall, then try again.")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PairingVM", "connectAndStore: ERROR ${e.message}", e)
            connectionRepository.disconnect()
            _state.value = PairingState.Error(e.message ?: "Connection failed")
        }
    }
}
