package br.com.laboratorio.android.proactive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun RadarScreen(
    viewModel: ProactiveViewModel,
    onSpeakInLive: (ProactiveEvent) -> Unit,
    onOpenSettings: () -> Unit,
    onBackToLive: () -> Unit,
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    var showComposer by remember { mutableStateOf(false) }
    var missionTitle by remember { mutableStateOf("") }
    var missionSummary by remember { mutableStateOf("") }
    var missionAgent by remember { mutableStateOf(SpecialistAgent.ENGENHARIA) }
    var agentMenuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (ui.config.isPaired) {
            viewModel.refresh()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("radar-screen"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Radar Multiagente", style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (ui.config.isPaired) {
                        "${ui.urgentCount} urgente(s) • ${ui.pendingCount} pendente(s)"
                    } else {
                        "Servidor MCF não pareado"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { viewModel.refresh() }, enabled = !ui.loading) {
                Text(if (ui.loading) "Atualizando…" else "Atualizar")
            }
            TextButton(onClick = onBackToLive) {
                Text("Live")
            }
        }

        ui.statusMessage?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        ui.error?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        if (!ui.config.isPaired) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Conecte ao seu servidor MCF", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Configure a URL Tailscale e o código de pareamento nas Configurações para receber alertas proativos e delegar tarefas para os agentes especialistas.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                        Text("Abrir Configurações do Radar")
                    }
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { showComposer = !showComposer },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (showComposer) "Fechar nova missão" else "+ Nova missão para agente")
                }
                TextButton(onClick = onOpenSettings) {
                    Text("Configurar")
                }
            }

            if (showComposer) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Despachar missão multiagente", style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(
                            value = missionTitle,
                            onValueChange = { missionTitle = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Título curto") },
                            placeholder = { Text("Ex.: Corrigir autenticação no app Vercel") },
                        )
                        OutlinedTextField(
                            value = missionSummary,
                            onValueChange = { missionSummary = it },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                            maxLines = 4,
                            label = { Text("Instrução para o agente especialista") },
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Box {
                                OutlinedButton(onClick = { agentMenuOpen = true }) {
                                    Text("Agente: ${missionAgent.label}")
                                }
                                DropdownMenu(
                                    expanded = agentMenuOpen,
                                    onDismissRequest = { agentMenuOpen = false },
                                ) {
                                    SpecialistAgent.entries.forEach { agent ->
                                        DropdownMenuItem(
                                            text = { Text("${agent.label} — ${agent.roleSummary}") },
                                            onClick = {
                                                missionAgent = agent
                                                agentMenuOpen = false
                                            },
                                        )
                                    }
                                }
                            }
                            Button(
                                onClick = {
                                    viewModel.dispatchMission(missionTitle, missionSummary, missionAgent)
                                    missionTitle = ""
                                    missionSummary = ""
                                    showComposer = false
                                },
                                enabled = missionTitle.isNotBlank() && missionSummary.isNotBlank() && !ui.loading,
                            ) {
                                Text("Criar")
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (ui.events.isEmpty() && ui.config.isPaired && !ui.loading) {
                item {
                    Text(
                        "Nenhuma pendência no Radar. Quando o servidor MCF detectar mensagens urgentes ou missões, elas aparecerão aqui.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(ui.events, key = { it.id }) { event ->
                RadarEventCard(
                    event = event,
                    highlighted = event.id == ui.highlightedEventId,
                    busy = ui.busyEventId == event.id,
                    onSpeakInLive = { onSpeakInLive(event) },
                    onApprove = { reply ->
                        viewModel.decide(event, ProactiveDecision.APPROVE, editedReply = reply)
                    },
                    onDelegate = { agent ->
                        viewModel.decide(event, ProactiveDecision.DELEGATE, targetAgent = agent)
                    },
                    onSnooze = {
                        viewModel.decide(event, ProactiveDecision.SNOOZE, snoozeMinutes = 60)
                    },
                    onDismiss = {
                        viewModel.decide(event, ProactiveDecision.DISMISS)
                    },
                )
            }
        }
    }
}

@Composable
private fun RadarEventCard(
    event: ProactiveEvent,
    highlighted: Boolean,
    busy: Boolean,
    onSpeakInLive: () -> Unit,
    onApprove: (String?) -> Unit,
    onDelegate: (SpecialistAgent) -> Unit,
    onSnooze: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draftReply by remember(event.id, event.suggestedReply) {
        mutableStateOf(event.suggestedReply.orEmpty())
    }
    var selectedAgent by remember(event.id, event.targetAgent) {
        mutableStateOf(event.targetAgent)
    }
    var agentMenu by remember { mutableStateOf(false) }

    val badgeColor = when (event.urgency) {
        ProactiveUrgency.URGENT -> Color(0xFFFF8A80)
        ProactiveUrgency.BRIEFING -> Color(0xFF80CBC4)
        ProactiveUrgency.SILENT -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${event.urgency.label.uppercase()} • ${event.source.uppercase()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                )
                Box {
                    TextButton(onClick = { agentMenu = true }, enabled = !busy) {
                        Text("Agente: ${selectedAgent.label}")
                    }
                    DropdownMenu(
                        expanded = agentMenu,
                        onDismissRequest = { agentMenu = false },
                    ) {
                        SpecialistAgent.entries.forEach { agent ->
                            DropdownMenuItem(
                                text = { Text("${agent.label} — ${agent.roleSummary}") },
                                onClick = {
                                    selectedAgent = agent
                                    agentMenu = false
                                },
                            )
                        }
                    }
                }
            }

            Text(event.title, style = MaterialTheme.typography.titleMedium)
            Text(
                event.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            event.delegationBrief?.let { brief ->
                Text(
                    "Missão sugerida: $brief",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }

            if (event.suggestedReply != null) {
                OutlinedTextField(
                    value = draftReply,
                    onValueChange = { draftReply = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                    label = { Text("Rascunho de resposta (editável)") },
                )
            }

            Spacer(Modifier.height(2.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onSpeakInLive,
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Falar no Live")
                }
                if (event.actionType == "WHATSAPP_REPLY") {
                    OutlinedButton(
                        onClick = { onApprove(draftReply.ifBlank { null }) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Aprovar envio")
                    }
                } else {
                    OutlinedButton(
                        onClick = { onDelegate(selectedAgent) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Delegar")
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (event.actionType == "WHATSAPP_REPLY") {
                    TextButton(
                        onClick = { onDelegate(selectedAgent) },
                        enabled = !busy,
                    ) {
                        Text("Delegar p/ ${selectedAgent.label}")
                    }
                }
                TextButton(onClick = onSnooze, enabled = !busy) {
                    Text("Adiar 1h")
                }
                TextButton(onClick = onDismiss, enabled = !busy) {
                    Text("Dispensar")
                }
            }
        }
    }
}
