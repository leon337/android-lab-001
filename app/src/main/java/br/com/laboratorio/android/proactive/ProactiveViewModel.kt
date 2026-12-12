package br.com.laboratorio.android.proactive

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProactiveUiState(
    val config: ProactiveConfig = ProactiveConfig(),
    val events: List<ProactiveEvent> = emptyList(),
    val loading: Boolean = false,
    val pairing: Boolean = false,
    val busyEventId: String? = null,
    val statusMessage: String? = null,
    val error: String? = null,
    val highlightedEventId: String? = null,
) {
    val pendingCount: Int get() = events.size
    val urgentCount: Int get() = events.count { it.urgency == ProactiveUrgency.URGENT }
}

class ProactiveViewModel(app: Application) : AndroidViewModel(app) {
    private val store = ProactiveConfigStore(app.applicationContext)
    private val repository = ProactiveRepository()

    private val _ui = MutableStateFlow(ProactiveUiState(config = store.load()))
    val ui: StateFlow<ProactiveUiState> = _ui.asStateFlow()

    init {
        val current = _ui.value.config
        if (current.enabled && current.isPaired) {
            ProactiveSyncWorker.schedule(getApplication())
            refresh()
        }
    }

    fun highlightEvent(eventId: String?) {
        _ui.update { it.copy(highlightedEventId = eventId) }
        if (eventId != null) refresh()
    }

    fun saveConfigAndPair(baseUrl: String, pairingCode: String, enabled: Boolean) {
        val normalizedUrl = baseUrl.trim().trimEnd('/').ifBlank { ProactiveConfig.DEFAULT_BACKEND_URL }
        val trimmedCode = pairingCode.trim()
        val current = store.load()

        if (trimmedCode.isBlank()) {
            val updated = current.copy(baseUrl = normalizedUrl, enabled = enabled)
            store.save(updated)
            syncWorkerSchedule(updated)
            _ui.update {
                it.copy(
                    config = updated,
                    error = null,
                    statusMessage = if (updated.isPaired) {
                        "Configuração do Radar salva."
                    } else {
                        "Informe o código de pareamento para conectar ao servidor MCF."
                    },
                )
            }
            if (updated.isPaired) refresh()
            return
        }

        _ui.update { it.copy(pairing = true, error = null, statusMessage = "Pareando com o servidor MCF…") }
        viewModelScope.launch(Dispatchers.IO) {
            val enrolled = repository.enroll(normalizedUrl, trimmedCode, current.deviceId)
            enrolled.fold(
                onSuccess = { token ->
                    val updated = current.copy(
                        baseUrl = normalizedUrl,
                        pairingCode = trimmedCode,
                        deviceToken = token,
                        enabled = enabled,
                    )
                    store.save(updated)
                    syncWorkerSchedule(updated)
                    _ui.update {
                        it.copy(
                            config = updated,
                            pairing = false,
                            error = null,
                            statusMessage = "Dispositivo pareado com sucesso no Radar MCF.",
                        )
                    }
                    refresh()
                },
                onFailure = { err ->
                    val fallback = current.copy(
                        baseUrl = normalizedUrl,
                        pairingCode = trimmedCode,
                        enabled = enabled,
                    )
                    store.save(fallback)
                    _ui.update {
                        it.copy(
                            config = fallback,
                            pairing = false,
                            error = err.message ?: "Não foi possível parear com o servidor MCF.",
                            statusMessage = null,
                        )
                    }
                },
            )
        }
    }

    fun refresh() {
        val config = store.load()
        if (!config.isPaired) {
            _ui.update {
                it.copy(
                    config = config,
                    loading = false,
                    error = "Configure e pareie o servidor MCF nas Configurações para ativar o Radar.",
                )
            }
            return
        }

        _ui.update { it.copy(config = config, loading = true, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = repository.fetchPendingEvents(config.baseUrl, config.deviceToken)
            result.fold(
                onSuccess = { events ->
                    _ui.update {
                        it.copy(
                            events = events,
                            loading = false,
                            error = null,
                            statusMessage = if (events.isEmpty()) {
                                "Radar limpo — nenhuma pendência no momento."
                            } else {
                                "${events.size} pendência(s) no Radar multiagente."
                            },
                        )
                    }
                },
                onFailure = { err ->
                    _ui.update {
                        it.copy(
                            loading = false,
                            error = err.message ?: "Erro ao sincronizar com o servidor MCF.",
                        )
                    }
                },
            )
        }
    }

    fun decide(
        event: ProactiveEvent,
        decision: ProactiveDecision,
        editedReply: String? = null,
        targetAgent: SpecialistAgent? = null,
        snoozeMinutes: Int = 60,
    ) {
        val config = store.load()
        if (!config.isPaired) return

        _ui.update { it.copy(busyEventId = event.id, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = repository.sendDecision(
                baseUrl = config.baseUrl,
                deviceToken = config.deviceToken,
                eventId = event.id,
                decision = decision,
                editedReply = editedReply,
                targetAgent = targetAgent,
                delegationBrief = event.delegationBrief,
                snoozeMinutes = snoozeMinutes,
            )
            result.fold(
                onSuccess = { detail ->
                    _ui.update { state ->
                        state.copy(
                            events = state.events.filterNot { it.id == event.id },
                            busyEventId = null,
                            statusMessage = detail,
                            error = null,
                        )
                    }
                },
                onFailure = { err ->
                    _ui.update {
                        it.copy(
                            busyEventId = null,
                            error = err.message ?: "Não foi possível enviar a decisão.",
                        )
                    }
                },
            )
        }
    }

    fun dispatchMission(title: String, summary: String, targetAgent: SpecialistAgent) {
        val config = store.load()
        if (!config.isPaired) {
            _ui.update { it.copy(error = "Pareie o servidor MCF nas Configurações primeiro.") }
            return
        }
        if (title.isBlank() || summary.isBlank()) {
            _ui.update { it.copy(error = "Preencha título e instrução da missão.") }
            return
        }

        _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val created = repository.createMission(
                baseUrl = config.baseUrl,
                deviceToken = config.deviceToken,
                title = title,
                summary = summary,
                targetAgent = targetAgent,
            )
            created.fold(
                onSuccess = { event ->
                    _ui.update { state ->
                        state.copy(
                            events = listOf(event) + state.events,
                            loading = false,
                            statusMessage = "Missão criada para ${targetAgent.label}.",
                            error = null,
                        )
                    }
                },
                onFailure = { err ->
                    _ui.update {
                        it.copy(
                            loading = false,
                            error = err.message ?: "Não foi possível criar a missão.",
                        )
                    }
                },
            )
        }
    }

    private fun syncWorkerSchedule(config: ProactiveConfig) {
        if (config.enabled && config.isPaired) {
            ProactiveSyncWorker.schedule(getApplication())
        } else {
            ProactiveSyncWorker.cancel(getApplication())
        }
    }
}
