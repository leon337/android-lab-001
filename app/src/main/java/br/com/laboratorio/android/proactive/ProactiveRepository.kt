package br.com.laboratorio.android.proactive

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class ProactiveRepository(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build(),
) {
    fun enroll(baseUrl: String, pairingCode: String, deviceId: String): Result<String> = runCatching {
        val url = "${baseUrl.trimEnd('/')}/auth/enroll"
        val body = JSONObject().put("deviceId", deviceId).toString()
            .toRequestBody(JSON_MEDIA_TYPE)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${pairingCode.trim()}")
            .post(body)
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException(extractError(raw, "Falha no pareamento (HTTP ${resp.code})"))
            }
            val json = JSONObject(raw)
            val token = json.optString("deviceToken").trim()
            if (token.isBlank()) throw IOException("Servidor não retornou credencial do dispositivo.")
            token
        }
    }

    fun fetchPendingEvents(baseUrl: String, deviceToken: String): Result<List<ProactiveEvent>> = runCatching {
        val url = "${baseUrl.trimEnd('/')}/proactive/events?status=PENDING&limit=40"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${deviceToken.trim()}")
            .get()
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException(extractError(raw, "Falha ao consultar o Radar (HTTP ${resp.code})"))
            }
            val json = JSONObject(raw)
            val arr = json.optJSONArray("events") ?: JSONArray()
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(parseEvent(obj))
                }
            }
        }
    }

    fun sendDecision(
        baseUrl: String,
        deviceToken: String,
        eventId: String,
        decision: ProactiveDecision,
        editedReply: String? = null,
        targetAgent: SpecialistAgent? = null,
        delegationBrief: String? = null,
        snoozeMinutes: Int = 60,
    ): Result<String> = runCatching {
        val url = "${baseUrl.trimEnd('/')}/proactive/events/$eventId/decision"
        val payload = JSONObject().put("decision", decision.wireValue)
        if (editedReply != null) payload.put("editedReply", editedReply)
        if (targetAgent != null) payload.put("targetAgent", targetAgent.wireValue)
        if (!delegationBrief.isNullOrBlank()) payload.put("delegationBrief", delegationBrief)
        if (decision == ProactiveDecision.SNOOZE) payload.put("snoozeMinutes", snoozeMinutes)

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${deviceToken.trim()}")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException(extractError(raw, "Falha ao registrar decisão (HTTP ${resp.code})"))
            }
            val json = JSONObject(raw)
            val receipt = json.optJSONObject("receipt")
            receipt?.optString("executionDetail")?.takeIf { it.isNotBlank() }
                ?: when (decision) {
                    ProactiveDecision.APPROVE -> "Ação aprovada e registrada."
                    ProactiveDecision.DELEGATE -> "Missão delegada ao agente especialista."
                    ProactiveDecision.SNOOZE -> "Alerta adiado por $snoozeMinutes minutos."
                    ProactiveDecision.DISMISS -> "Alerta dispensado."
                }
        }
    }

    fun createMission(
        baseUrl: String,
        deviceToken: String,
        title: String,
        summary: String,
        targetAgent: SpecialistAgent,
        urgency: ProactiveUrgency = ProactiveUrgency.BRIEFING,
    ): Result<ProactiveEvent> = runCatching {
        val url = "${baseUrl.trimEnd('/')}/proactive/events"
        val payload = JSONObject()
            .put("source", "android-radar")
            .put("urgency", urgency.wireValue)
            .put("title", title.trim())
            .put("summary", summary.trim())
            .put("targetAgent", targetAgent.wireValue)
            .put("delegationBrief", summary.trim())

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${deviceToken.trim()}")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException(extractError(raw, "Falha ao criar missão (HTTP ${resp.code})"))
            }
            val eventObj = JSONObject(raw).optJSONObject("event")
                ?: throw IOException("Resposta inesperada ao criar missão.")
            parseEvent(eventObj)
        }
    }

    private fun parseEvent(obj: JSONObject): ProactiveEvent = ProactiveEvent(
        id = obj.optString("id"),
        source = obj.optString("source", "sistema"),
        urgency = ProactiveUrgency.fromWire(obj.optString("urgency")),
        title = obj.optString("title", "Atualização do Radar"),
        summary = obj.optString("summary", ""),
        contactName = obj.optString("contactName").takeIf { it.isNotBlank() && it != "null" },
        suggestedReply = obj.optString("suggestedReply").takeIf { it.isNotBlank() && it != "null" },
        actionType = obj.optString("actionType", "NONE"),
        targetAgent = SpecialistAgent.fromWire(obj.optString("targetAgent")),
        delegationBrief = obj.optString("delegationBrief").takeIf { it.isNotBlank() && it != "null" },
        status = obj.optString("status", "PENDING"),
        updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis()),
    )

    private fun extractError(raw: String, fallback: String): String = runCatching {
        JSONObject(raw).optString("error").takeIf { it.isNotBlank() } ?: fallback
    }.getOrDefault(fallback)

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
