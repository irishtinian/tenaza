package com.tenaza.data.repository

import android.os.Build
import com.tenaza.BuildConfig
import com.tenaza.data.local.crypto.Ed25519KeyManager
import com.tenaza.data.local.prefs.CredentialStore
import com.tenaza.data.remote.ws.ConnectionState
import com.tenaza.data.remote.ws.GatewayConnectParams
import com.tenaza.data.remote.ws.GatewayFrame
import com.tenaza.data.remote.ws.RequestFrame
import com.tenaza.data.remote.ws.WebSocketManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ConnectionRepository(
    private val webSocketManager: WebSocketManager,
    private val credentialStore: CredentialStore,
    private val ed25519KeyManager: Ed25519KeyManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    val connectionState: StateFlow<ConnectionState> = webSocketManager.connectionState
    val frames: SharedFlow<GatewayFrame> = webSocketManager.frames
    val isPaired: Flow<Boolean> = credentialStore.isPaired()

    val gatewayVersion: StateFlow<String?> = webSocketManager.gatewayVersion
    val negotiatedProtocol: StateFlow<Int?> = webSocketManager.negotiatedProtocol
    val grantedScopes: StateFlow<List<String>> = webSocketManager.grantedScopes

    init {
        scope.launch {
            webSocketManager.issuedDeviceToken.collect { (deviceToken, scopes) ->
                credentialStore.updateIssuedDeviceToken(deviceToken, scopes)
            }
        }
    }

    suspend fun connectWithStoredCredentials() {
        if (connectionState.value is ConnectionState.Connected ||
            connectionState.value is ConnectionState.Connecting
        ) {
            return
        }
        val credentials = credentialStore.getCredentials().first() ?: return
        val params = buildConnectParams(
            url = credentials.gatewayUrl,
            token = credentials.token,
            deviceToken = credentials.deviceToken
        )
        webSocketManager.connect(params)
    }

    suspend fun forceReconnect() {
        val credentials = credentialStore.getCredentials().first()
        if (credentials != null) {
            val params = buildConnectParams(
                url = credentials.gatewayUrl,
                token = credentials.token,
                deviceToken = credentials.deviceToken
            )
            webSocketManager.connect(params)
        } else {
            webSocketManager.reconnectNow()
        }
    }

    fun connectForPairing(url: String, token: String) {
        val params = buildConnectParams(url = url, token = token, deviceToken = null)
        webSocketManager.connect(params)
    }

    fun disconnect() {
        webSocketManager.disconnect()
    }

    fun send(frame: RequestFrame): Boolean {
        return webSocketManager.send(frame)
    }

    fun currentGatewayUptimeMs(): Long? = webSocketManager.currentGatewayUptimeMs()

    private fun buildConnectParams(
        url: String,
        token: String,
        deviceToken: String?
    ): GatewayConnectParams {
        if (!ed25519KeyManager.hasKeyPair()) {
            ed25519KeyManager.generateKeyPair()
        }
        return GatewayConnectParams(
            url = url,
            token = token,
            deviceToken = deviceToken,
            deviceId = ed25519KeyManager.getDeviceId(),
            publicKeyBase64 = ed25519KeyManager.getPublicKeyBase64Url(),
            platform = "android",
            deviceFamily = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            clientVersion = BuildConfig.VERSION_NAME,
            signFunc = { data -> ed25519KeyManager.sign(data) }
        )
    }
}
