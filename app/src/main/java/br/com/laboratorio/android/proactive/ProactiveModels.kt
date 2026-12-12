package br.com.laboratorio.android.proactive

enum class ProactiveUrgency(val wireValue: String, val label: String) {
    URGENT("URGENT", "Urgente"),
    BRIEFING("BRIEFING", "Briefing"),
    SILENT("SILENT", "Silencioso");

    companion object {
        fun fromWire(value: String?): ProactiveUrgency =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: BRIEFING
    }
}

enum class SpecialistAgent(val wireValue: String, val label: String, val roleSummary: String) {
    ORQUESTRADOR("ORQUESTRADOR", "Orquestrador", "Coordena prioridades e delega entre agentes"),
    COMUNICACAO("COMUNICACAO", "Comunicação", "WhatsApp, triagem de contatos e respostas"),
    ENGENHARIA("ENGENHARIA", "Engenharia", "Código, bugs, PRs, testes e deploy"),
    NAVEGADOR("NAVEGADOR", "Navegador", "Portais web, formulários e verificações visuais"),
    PESQUISA("PESQUISA", "Pesquisa", "Benchmarks, dados externos e relatórios");

    companion object {
        fun fromWire(value: String?): SpecialistAgent =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: ORQUESTRADOR
    }
}

enum class ProactiveDecision(val wireValue: String) {
    APPROVE("APPROVE"),
    DELEGATE("DELEGATE"),
    SNOOZE("SNOOZE"),
    DISMISS("DISMISS"),
}

data class ProactiveEvent(
    val id: String,
    val source: String,
    val urgency: ProactiveUrgency,
    val title: String,
    val summary: String,
    val contactName: String?,
    val suggestedReply: String?,
    val actionType: String,
    val targetAgent: SpecialistAgent,
    val delegationBrief: String?,
    val status: String,
    val updatedAtMs: Long,
) {
    fun buildLiveVoiceContext(): String = buildString {
        appendLine("CONTEXTO DE MISSÃO PROATIVA DO RADAR MCF (ATIVO NESTA SESSÃO):")
        appendLine("- Origem: $source")
        appendLine("- Urgência: ${urgency.label}")
        appendLine("- Agente especialista sugerido: ${targetAgent.label} (${targetAgent.roleSummary})")
        if (!contactName.isNullOrBlank()) appendLine("- Contato/Origem específica: $contactName")
        appendLine("- Título: $title")
        appendLine("- Resumo: $summary")
        if (!delegationBrief.isNullOrBlank()) appendLine("- Missão de delegação: $delegationBrief")
        if (!suggestedReply.isNullOrBlank()) appendLine("- Rascunho sugerido: $suggestedReply")
        appendLine("INSTRUÇÃO DE COMPORTAMENTO MULTIAGENTE:")
        appendLine("1. Comece resumindo este alerta em 2 frases diretas para Leandro.")
        appendLine("2. Informe qual agente especialista (${targetAgent.label}) está pronto para assumir a execução (codificação, navegação, comunicação ou pesquisa).")
        appendLine("3. Pergunte se Leandro quer ajustar a estratégia, aprovar o envio/delegação ou redirecionar para outro agente especialista.")
        appendLine("4. Nunca afirme que uma mensagem foi enviada ou código foi alterado antes de aprovação explícita no Radar.")
    }.trim()
}

data class ProactiveConfig(
    val baseUrl: String = DEFAULT_BACKEND_URL,
    val pairingCode: String = "",
    val deviceId: String = "",
    val deviceToken: String = "",
    val enabled: Boolean = false,
) {
    val isPaired: Boolean get() = baseUrl.isNotBlank() && deviceToken.isNotBlank()

    companion object {
        const val DEFAULT_BACKEND_URL = "https://mcf-leo-n43sm.tail582305.ts.net:8517"
    }
}
