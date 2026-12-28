package com.tenaza.di

import com.tenaza.data.remote.GatewayRpcClient
import com.tenaza.data.remote.ws.WebSocketManager
import com.tenaza.data.repository.ConnectionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import org.koin.dsl.module
import java.util.concurrent.TimeUnit

val networkModule = module {
    single {
        OkHttpClient.Builder()
            .pingInterval(25, TimeUnit.SECONDS)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    single {
        WebSocketManager(
            okHttpClient = get(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        )
    }

    single {
        ConnectionRepository(
            webSocketManager = get(),
            credentialStore = get(),
            ed25519KeyManager = get(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        )
    }

    single {
        GatewayRpcClient(
            connectionRepository = get(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        )
    }
}
