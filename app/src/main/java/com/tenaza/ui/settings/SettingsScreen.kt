package com.tenaza.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenaza.BuildConfig
import com.tenaza.MainActivity
import com.tenaza.data.local.crypto.Ed25519KeyManager
import com.tenaza.data.local.crypto.KeyStoreManager
import com.tenaza.data.local.prefs.AppPreferences
import com.tenaza.data.local.prefs.CredentialStore
import com.tenaza.data.remote.ws.ConnectionState
import com.tenaza.ui.connection.ConnectionViewModel
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@Composable
fun SettingsScreen(
    connectionViewModel: ConnectionViewModel = koinViewModel()
) {
    val connectionState by connectionViewModel.connectionState.collectAsStateWithLifecycle()
    val gatewayVersion by connectionViewModel.gatewayVersion.collectAsStateWithLifecycle()
    val negotiatedProtocol by connectionViewModel.negotiatedProtocol.collectAsStateWithLifecycle()
    val grantedScopes by connectionViewModel.grantedScopes.collectAsStateWithLifecycle()
    val credentialStore: CredentialStore = koinInject()
    val keyStoreManager: KeyStoreManager = koinInject()
    val ed25519KeyManager: Ed25519KeyManager = koinInject()
    val appPreferences: AppPreferences = koinInject()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var showUnpairDialog by remember { mutableStateOf(false) }

    val notificationsEnabled by appPreferences.getNotificationsEnabled()
        .collectAsStateWithLifecycle(initialValue = true)
    val themeMode by appPreferences.getThemeMode()
        .collectAsStateWithLifecycle(initialValue = "system")
    val biometricEnabled by appPreferences.getBiometricEnabled()
        .collectAsStateWithLifecycle(initialValue = false)

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            scope.launch { appPreferences.setNotificationsEnabled(true) }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(24.dp))
        }

        item {
            Text("Connection", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val (color, label) = when (val st = connectionState) {
                    is ConnectionState.Connected -> Color(0xFF4CAF50) to "Connected"
                    is ConnectionState.Connecting -> Color(0xFFFFC107) to "Connecting..."
                    is ConnectionState.Reconnecting -> Color(0xFFFF9800) to "Reconnecting (attempt ${st.attempt})..."
                    is ConnectionState.Disconnected -> Color(0xFFF44336) to "Disconnected"
                    is ConnectionState.Error -> Color(0xFFF44336) to st.reason
                }
                Canvas(Modifier.size(12.dp)) { drawCircle(color) }
                Spacer(Modifier.width(8.dp))
                Text(label, modifier = Modifier.weight(1f))
                if (connectionState !is ConnectionState.Connected && connectionState !is ConnectionState.Connecting) {
                    TextButton(onClick = { connectionViewModel.reconnect() }) {
                        Text("Reconnect")
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            Text("Theme", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val options = listOf("system" to "System", "light" to "Light", "dark" to "Dark")
                options.forEach { (value, label) ->
                    FilterChip(
                        selected = themeMode == value,
                        onClick = {
                            scope.launch { appPreferences.setThemeMode(value) }
                        },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    )
                }
            }
            Text(
                text = "Choose between system default, light, or dark appearance",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
        }

        item {
            Text("Notifications", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Enable notifications",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge
                )
                Switch(
                    checked = notificationsEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch {
                            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val hasPermission = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.POST_NOTIFICATIONS
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasPermission) {
                                    notificationPermissionLauncher.launch(
                                        Manifest.permission.POST_NOTIFICATIONS
                                    )
                                    return@launch
                                }
                            }
                            appPreferences.setNotificationsEnabled(enabled)
                        }
                    }
                )
            }
            Text(
                text = "Receive approval requests, alerts, and cron failure notifications",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
        }

        item {
            Text("Security", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Biometric Lock",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge
                )
                Switch(
                    checked = biometricEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch {
                            if (enabled) {
                                val activity = context as? MainActivity
                                if (activity != null && activity.canAuthenticateBiometric()) {
                                    appPreferences.setBiometricEnabled(true)
                                } else {
                                    Toast.makeText(
                                        context,
                                        "No biometric or device credential available",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            } else {
                                appPreferences.setBiometricEnabled(false)
                            }
                        }
                    }
                )
            }
            Text(
                text = "Require fingerprint, face, or PIN to open the app",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
        }

        item {
            Text("Device", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { showUnpairDialog = true },
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text("Unpair from Gateway")
            }
        }

        item {
            Spacer(Modifier.height(24.dp))
            Text("About", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "Tenaza v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(4.dp))

            val protoSuffix = negotiatedProtocol?.let { " (Protocol v$it)" } ?: ""
            Text(
                text = if (gatewayVersion != null) "Gateway: v$gatewayVersion$protoSuffix" else "Gateway: not connected",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))

            if (grantedScopes.isNotEmpty()) {
                Text(
                    text = "Scopes: ${grantedScopes.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
            }

            val deviceId = remember {
                if (ed25519KeyManager.hasKeyPair()) {
                    ed25519KeyManager.getDeviceId().take(16) + "..."
                } else {
                    "Not paired"
                }
            }
            Text(
                "Device ID: $deviceId",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (showUnpairDialog) {
        AlertDialog(
            onDismissRequest = { showUnpairDialog = false },
            title = { Text("Unpair Device") },
            text = {
                Text(
                    "This will disconnect from the gateway and remove all stored credentials. " +
                        "You will need to scan a QR code or enter the gateway URL again to reconnect."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        connectionViewModel.disconnect()
                        credentialStore.clearCredentials()
                        runCatching { keyStoreManager.deleteKeyPair() }
                    }
                    showUnpairDialog = false
                }) {
                    Text("Unpair", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnpairDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
