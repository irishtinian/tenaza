package com.tenaza.ui.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.MonetizationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenaza.ui.connection.ConnectionViewModel
import org.koin.compose.viewmodel.koinViewModel

/**
 * Pantalla principal del Dashboard: salud del gateway, canales, agentes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    onOpenArena: () -> Unit = {},
    onOpenCrons: () -> Unit = {},
    onAgentTap: (agentId: String, agentName: String) -> Unit = { _, _ -> },
    viewModel: DashboardViewModel = koinViewModel(),
    connectionViewModel: ConnectionViewModel = koinViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val gatewayVersion by connectionViewModel.gatewayVersion.collectAsStateWithLifecycle()
    val negotiatedProtocol by connectionViewModel.negotiatedProtocol.collectAsStateWithLifecycle()

    PullToRefreshBox(
        isRefreshing = state.isLoading,
        onRefresh = { viewModel.refresh() },
        modifier = Modifier.fillMaxSize()
    ) {
        if (state.isLoading && state.health == null) {
            // Carga inicial
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Espacio superior
                item { Spacer(Modifier.height(8.dp)) }

                // Error si hay
                state.error?.let { error ->
                    item { ErrorCard(error) }
                }

                // Card de salud
                state.health?.let { health ->
                    item { HealthCard(health, gatewayVersion, negotiatedProtocol) }
                }

                // Aprobaciones pendientes (en vivo)
                if (state.pendingApprovals.isNotEmpty()) {
                    item {
                        SectionTitle("Pending Approvals (${state.pendingApprovals.size})")
                    }
                    items(state.pendingApprovals, key = { it.id }) { approval ->
                        PendingApprovalCard(
                            approval = approval,
                            onAllow = { viewModel.resolveApproval(approval.id, allow = true) },
                            onDeny = { viewModel.resolveApproval(approval.id, allow = false) }
                        )
                    }
                }

                // Acceso rápido a Multi-Agent Arena
                item { ArenaQuickCard(agentCount = state.agents.size, onClick = onOpenArena) }

                // Canales
                val channels = state.health?.channels ?: emptyList()
                if (channels.isNotEmpty()) {
                    item {
                        SectionTitle("Channels")
                    }
                    items(channels, key = { it.name }) { channel ->
                        ChannelCard(channel)
                    }
                }

                // Resumen crons
                if (state.cronCount > 0) {
                    item { CronSummaryCard(state.cronCount, onClick = onOpenCrons) }
                }

                // Costos / tokens
                state.costSummary?.let { costs ->
                    item { CostSummaryCard(costs) }
                }

                // Agentes
                if (state.agents.isNotEmpty()) {
                    item {
                        SectionTitle("Agents (${state.agents.size})")
                    }
                    items(state.agents, key = { it.id }) { agent ->
                        AgentCard(
                            agent = agent,
                            onClick = { onAgentTap(agent.id, agent.displayName) }
                        )
                    }
                }

                // Espacio inferior
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun HealthCard(
    health: HealthInfo,
    gatewayVersion: String? = null,
    negotiatedProtocol: Int? = null
) {
    val statusColor = if (health.ok) Color(0xFF4CAF50) else Color(0xFFF44336)
    // Mostrar versión del gateway junto al estado si está disponible
    val statusText = if (health.ok) {
        if (gatewayVersion != null) "Online \u00b7 v$gatewayVersion" else "Online"
    } else {
        "Offline"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Indicador de estado
            Surface(
                shape = CircleShape,
                color = statusColor,
                modifier = Modifier.size(12.dp)
            ) {}

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Gateway $statusText",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                val subtitle = if (health.uptimeMs > 0L) {
                    formatUptime(health.uptimeMs)
                } else if (health.ok) {
                    if (negotiatedProtocol != null) "Protocol v$negotiatedProtocol · Ready" else "Connected · Ready"
                } else {
                    "Disconnected"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Icon(
                imageVector = if (health.ok) Icons.Default.CheckCircle else Icons.Default.Error,
                contentDescription = statusText,
                tint = statusColor,
                modifier = Modifier.size(28.dp)
            )
        }
    }
}

@Composable
private fun ChannelCard(channel: ChannelInfo) {
    val statusColor = when {
        channel.running -> Color(0xFF4CAF50)
        channel.configured -> Color(0xFFFFC107)
        else -> Color(0xFF9E9E9E)
    }
    val statusLabel = when {
        channel.running -> "Active"
        channel.configured -> "Configured"
        else -> "Disabled"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = statusColor,
                modifier = Modifier.size(10.dp)
            ) {}

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = channel.name.replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                if (channel.botUsername != null) {
                    Text(
                        text = "@${channel.botUsername}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelMedium,
                color = statusColor
            )
        }
    }
}

@Composable
private fun ArenaQuickCard(agentCount: Int, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Groups,
                contentDescription = "Multi-Agent Arena",
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(28.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Multi-Agent Arena",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = if (agentCount >= 2)
                        "Compare & debate with $agentCount agents side by side"
                    else
                        "Run parallel multi-agent sessions with @mentions",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = "Open Arena",
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }
}

@Composable
private fun PendingApprovalCard(
    approval: PendingApproval,
    onAllow: () -> Unit,
    onDeny: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Approval · ${approval.agentId}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = approval.command,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onAllow) {
                    Text("Allow once")
                }
                OutlinedButton(onClick = onDeny) {
                    Text("Deny")
                }
            }
        }
    }
}

@Composable
private fun CronSummaryCard(count: Int, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Schedule,
                contentDescription = "Crons",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = if (count == 1) "1 scheduled cron job" else "$count scheduled cron jobs",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = "Open Crons",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun AgentCard(agent: AgentInfo, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Emoji del agente
            if (agent.emoji.isNotEmpty()) {
                Text(
                    text = agent.emoji,
                    style = MaterialTheme.typography.headlineSmall
                )
            } else {
                Icon(
                    imageVector = Icons.Default.SmartToy,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = agent.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (agent.model.isNotEmpty()) {
                    Text(
                        text = agent.model,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (agent.fallbacks.isNotEmpty()) {
                    Text(
                        text = "Fallbacks: ${agent.fallbacks.joinToString(", ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun CostSummaryCard(costs: CostSummary) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.MonetizationOn,
                    contentDescription = "Costos",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Usage & Costs",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = formatCostUsd(costs.totalCostUsd),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(4.dp))

            Text(
                text = formatTokens(costs.totalTokens),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 36.dp)
            )

            // Top 3 agentes por costo
            val topAgents = costs.perAgent.take(3)
            if (topAgents.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                topAgents.forEach { agent ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 36.dp, top = 2.dp, bottom = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = agent.agentName,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = formatCostUsd(agent.costUsd),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

/** Formatea un monto en USD (ej. "$12.45") */
private fun formatCostUsd(usd: Double): String {
    return "$${String.format("%.2f", usd)}"
}

/** Formatea tokens de forma legible (ej. "1.2M tokens", "450K tokens") */
private fun formatTokens(tokens: Long): String {
    return when {
        tokens >= 1_000_000 -> String.format("%.1fM tokens", tokens / 1_000_000.0)
        tokens >= 1_000 -> String.format("%.1fK tokens", tokens / 1_000.0)
        else -> "$tokens tokens"
    }
}

@Composable
private fun ErrorCard(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Error,
                contentDescription = "Error",
                tint = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

/**
 * Formatea milisegundos de uptime a texto legible.
 */
private fun formatUptime(ms: Long): String {
    if (ms <= 0) return "Uptime desconocido"
    val seconds = ms / 1000
    val minutes = seconds / 60
    val hours = minutes / 60
    val days = hours / 24

    return when {
        days > 0 -> "Uptime: ${days}d ${hours % 24}h ${minutes % 60}m"
        hours > 0 -> "Uptime: ${hours}h ${minutes % 60}m"
        minutes > 0 -> "Uptime: ${minutes}m"
        else -> "Uptime: ${seconds}s"
    }
}
