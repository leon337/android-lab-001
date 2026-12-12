package br.com.laboratorio.android.live

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class Phase { IDLE, CONNECTING, LIVE, ERROR }

data class ChatLine(
    val fromUser: Boolean,
    val text: String,
    val closed: Boolean = false,
)

data class UiState(
    val phase: Phase = Phase.IDLE,
    val lines: List<ChatLine> = emptyList(),
    val status: String = "Pronto. Toque em Iniciar conversa.",
    val muted: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val activeMissionTitle: String? = null,
)

class LiveViewModel(app: Application) : AndroidViewModel(app), GeminiLiveClient.Listener {
    private val preferences = app.getSharedPreferences(SETTINGS_PREFERENCES, Context.MODE_PRIVATE)
    private val apiKeyStore = ApiKeyStore(app.applicationContext)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<LiveSettings> = _settings.asStateFlow()

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val client = GeminiLiveClient(app.applicationContext, this)

    private fun loadSettings(): LiveSettings = LiveSettings(
        apiKey = apiKeyStore.load().orEmpty(),
        model = preferences.getString(KEY_MODEL, ModelCatalog.DEFAULT_MODEL)
            ?: ModelCatalog.DEFAULT_MODEL,
        voice = preferences.getString(KEY_VOICE, "Puck") ?: "Puck",
        thinkingLevel = preferences.getString(KEY_THINKING, "low") ?: "low",
        systemPrompt = preferences.getString(KEY_PROMPT, null)
            ?.takeUnless { it == DEFAULT_SYSTEM_PROMPT }
            .orEmpty(),
        speaker = preferences.getBoolean(KEY_SPEAKER, true),
        personalityId = preferences.getString(KEY_PERSONALITY, "balanced") ?: "balanced",
        verbosity = preferences.getString(KEY_VERBOSITY, "balanced") ?: "balanced",
        tone = preferences.getString(KEY_TONE, "natural") ?: "natural",
        initiative = preferences.getString(KEY_INITIATIVE, "responsive") ?: "responsive",
        approach = preferences.getString(KEY_APPROACH, "analytical") ?: "analytical",
    )

    fun saveSettings(value: LiveSettings) {
        val normalized = value.copy(apiKey = value.apiKey.trim())
        if (normalized.apiKey.isBlank()) {
            apiKeyStore.clear()
        } else {
            apiKeyStore.save(normalized.apiKey)
        }

        preferences.edit()
            .putString(KEY_MODEL, normalized.model)
            .putString(KEY_VOICE, normalized.voice)
            .putString(KEY_THINKING, normalized.thinkingLevel)
            .putString(KEY_PROMPT, normalized.systemPrompt)
            .putBoolean(KEY_SPEAKER, normalized.speaker)
            .putString(KEY_PERSONALITY, normalized.personalityId)
            .putString(KEY_VERBOSITY, normalized.verbosity)
            .putString(KEY_TONE, normalized.tone)
            .putString(KEY_INITIATIVE, normalized.initiative)
            .putString(KEY_APPROACH, normalized.approach)
            .apply()

        _settings.value = normalized
        _ui.update { it.copy(error = null, notice = null) }
    }

    fun clearApiKey() {
        apiKeyStore.clear()
        _settings.update { it.copy(apiKey = "") }
        stop()
    }

    fun start() {
        startInternal(overridePrompt = null, missionTitle = null)
    }

    fun startWithMissionContext(missionTitle: String, missionPrompt: String) {
        if (_ui.value.phase == Phase.LIVE || _ui.value.phase == Phase.CONNECTING) {
            client.stop()
        }
        startInternal(overridePrompt = missionPrompt, missionTitle = missionTitle)
    }

    private fun startInternal(overridePrompt: String?, missionTitle: String?) {
        val selected = _settings.value
        if (selected.apiKey.isBlank()) {
            reportError("Configure a chave API do Gemini nas Configurações.")
            return
        }
        if (_ui.value.phase == Phase.LIVE || _ui.value.phase == Phase.CONNECTING) return

        val effectiveSettings = if (overridePrompt.isNullOrBlank()) {
            selected
        } else {
            val combined = listOf(selected.systemPrompt.trim(), overridePrompt.trim())
                .filter { it.isNotBlank() }
                .joinToString("\n\n")
            selected.copy(systemPrompt = combined)
        }

        _ui.value = UiState(
            phase = Phase.CONNECTING,
            status = if (missionTitle != null) {
                "Conectando Live com missão: $missionTitle…"
            } else {
                "Preparando conexão segura…"
            },
            activeMissionTitle = missionTitle,
        )
        client.start(effectiveSettings)
    }

    fun stop() {
        client.stop()
        _ui.update {
            it.copy(
                phase = Phase.IDLE,
                status = "Desconectado",
                muted = false,
                notice = null,
                activeMissionTitle = null,
            )
        }
    }

    fun toggleMute() {
        val next = !_ui.value.muted
        client.setMuted(next)
        _ui.update { it.copy(muted = next) }
    }

    fun reportError(message: String) {
        _ui.update { it.copy(error = message) }
    }

    fun clearConversation() {
        _ui.update { it.copy(lines = emptyList(), error = null, notice = null) }
    }

    override fun onStatus(message: String) {
        _ui.update { it.copy(status = message) }
    }

    override fun onReady() {
        _ui.update {
            it.copy(
                phase = Phase.LIVE,
                status = "Ao vivo — pode falar",
                error = null,
                notice = null,
            )
        }
    }

    override fun onUserText(text: String) = appendText(fromUser = true, text = text)

    override fun onModelText(text: String) = appendText(fromUser = false, text = text)

    override fun onTurnComplete() = closeLastLine()

    override fun onInterrupted() = closeLastLine()

    override fun onInteractionStatus(status: String) {
        when (status.uppercase()) {
            "IN_PROGRESS" -> _ui.update {
                it.copy(status = "Gemini está raciocinando…")
            }
            "IDLE" -> _ui.update {
                it.copy(status = "Ao vivo — pode falar")
            }
        }
    }

    override fun onNotice(message: String) {
        _ui.update { it.copy(notice = message) }
    }

    override fun onSessionEnded(message: String) {
        _ui.update {
            it.copy(
                phase = Phase.IDLE,
                status = message,
                muted = false,
            )
        }
    }

    override fun onError(message: String) {
        _ui.update {
            it.copy(
                phase = Phase.ERROR,
                status = "Conexão encerrada",
                error = message,
                muted = false,
            )
        }
    }

    private fun appendText(fromUser: Boolean, text: String) {
        _ui.update { state ->
            val last = state.lines.lastOrNull()
            if (last != null && last.fromUser == fromUser && !last.closed) {
                state.copy(lines = state.lines.dropLast(1) + last.copy(text = last.text + text))
            } else {
                state.copy(lines = state.lines + ChatLine(fromUser = fromUser, text = text))
            }
        }
    }

    private fun closeLastLine() {
        _ui.update { state ->
            val last = state.lines.lastOrNull() ?: return@update state
            if (last.closed) state
            else state.copy(lines = state.lines.dropLast(1) + last.copy(closed = true))
        }
    }

    override fun onCleared() {
        client.close()
        super.onCleared()
    }

    private companion object {
        const val SETTINGS_PREFERENCES = "gemini_live_preferences"
        const val KEY_MODEL = "model"
        const val KEY_VOICE = "voice"
        const val KEY_THINKING = "thinking_level"
        const val KEY_PROMPT = "system_prompt"
        const val KEY_SPEAKER = "speaker"
        const val KEY_PERSONALITY = "personality"
        const val KEY_VERBOSITY = "behavior_verbosity"
        const val KEY_TONE = "behavior_tone"
        const val KEY_INITIATIVE = "behavior_initiative"
        const val KEY_APPROACH = "behavior_approach"
    }
}
