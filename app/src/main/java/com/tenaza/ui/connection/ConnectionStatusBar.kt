package com.tenaza.ui.connection

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tenaza.data.remote.ws.ConnectionState

@Composable
fun ConnectionStatusBar(
    connectionState: ConnectionState,
    onReconnect: (() -> Unit)? = null
) {
    val (color, label) = when (connectionState) {
        is ConnectionState.Connected -> Color(0xFF4CAF50) to "Connected"
        is ConnectionState.Connecting -> Color(0xFFFFC107) to "Connecting..."
        is ConnectionState.Disconnected -> Color(0xFFF44336) to "Disconnected"
        is ConnectionState.Reconnecting -> Color(0xFFFF9800) to "Reconnecting (attempt ${connectionState.attempt})..."
        is ConnectionState.Error -> Color(0xFFF44336) to connectionState.reason
    }

    val showRetry = onReconnect != null &&
        (connectionState is ConnectionState.Error || connectionState is ConnectionState.Disconnected)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Canvas(modifier = Modifier.size(8.dp)) {
            drawCircle(color)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (showRetry) {
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(
                onClick = { onReconnect?.invoke() },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(30.dp)
            ) {
                Text(
                    text = "Reconnect",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}
