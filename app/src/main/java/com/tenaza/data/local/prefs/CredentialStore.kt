package com.tenaza.data.local.prefs

import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.tenaza.domain.model.GatewayCredentials
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.credentialDataStore by preferencesDataStore(name = "credentials")

class CredentialStore(private val context: Context) {

    companion object {
        val KEY_TOKEN = stringPreferencesKey("gateway_token")
        val KEY_DEVICE_TOKEN = stringPreferencesKey("gateway_device_token")
        val KEY_URL = stringPreferencesKey("gateway_url")
        val KEY_DEVICE_NAME = stringPreferencesKey("device_name")
        val KEY_SCOPES = stringPreferencesKey("scopes")
        val KEY_PAIRED_AT = longPreferencesKey("paired_at")

        private const val TINK_KEYSET_NAME = "tenaza_tink_keyset"
        private const val TINK_PREFS_NAME = "tenaza_tink_prefs"
        private const val TINK_MASTER_KEY_URI = "android-keystore://tenaza_tink_master"
    }

    init {
        AeadConfig.register()
    }

    private val aead: Aead by lazy {
        AndroidKeysetManager.Builder()
            .withSharedPref(context, TINK_KEYSET_NAME, TINK_PREFS_NAME)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(TINK_MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(Aead::class.java)
    }

    suspend fun storeCredentials(credentials: GatewayCredentials) {
        context.credentialDataStore.edit { prefs ->
            prefs[KEY_TOKEN] = encrypt(credentials.token)
            if (!credentials.deviceToken.isNullOrBlank()) {
                prefs[KEY_DEVICE_TOKEN] = encrypt(credentials.deviceToken)
            } else {
                prefs.remove(KEY_DEVICE_TOKEN)
            }
            prefs[KEY_URL] = encrypt(credentials.gatewayUrl)
            prefs[KEY_DEVICE_NAME] = credentials.deviceName
            prefs[KEY_SCOPES] = credentials.scopes.joinToString(",")
            prefs[KEY_PAIRED_AT] = credentials.pairedAt
        }
    }

    suspend fun updateIssuedDeviceToken(deviceToken: String, grantedScopes: List<String>) {
        if (deviceToken.isBlank()) return
        context.credentialDataStore.edit { prefs ->
            if (prefs[KEY_URL] == null) return@edit
            prefs[KEY_DEVICE_TOKEN] = encrypt(deviceToken)
            if (grantedScopes.isNotEmpty()) {
                prefs[KEY_SCOPES] = grantedScopes.joinToString(",")
            }
        }
    }

    fun getCredentials(): Flow<GatewayCredentials?> =
        context.credentialDataStore.data.map { prefs ->
            val url = prefs[KEY_URL]?.let { decryptOrNull(it) } ?: return@map null
            val token = prefs[KEY_TOKEN]?.let { decryptOrNull(it) } ?: return@map null
            val deviceToken = prefs[KEY_DEVICE_TOKEN]?.let { decryptOrNull(it) }
            GatewayCredentials(
                gatewayUrl = url,
                token = token,
                deviceToken = deviceToken,
                deviceName = prefs[KEY_DEVICE_NAME] ?: "",
                scopes = prefs[KEY_SCOPES]?.split(",")?.filter { it.isNotEmpty() } ?: emptyList(),
                pairedAt = prefs[KEY_PAIRED_AT] ?: 0L
            )
        }

    suspend fun clearCredentials() {
        context.credentialDataStore.edit { it.clear() }
    }

    fun isPaired(): Flow<Boolean> =
        context.credentialDataStore.data.map { it[KEY_URL] != null && it[KEY_TOKEN] != null }

    private fun encrypt(value: String): String {
        val encrypted = aead.encrypt(value.toByteArray(Charsets.UTF_8), null)
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    private fun decryptOrNull(encrypted: String): String? {
        return try {
            val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
            val decrypted = aead.decrypt(bytes, null)
            String(decrypted, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}
