package com.livebilingual.app.transcription

import com.livebilingual.app.core.SecretScrubber
import com.livebilingual.app.model.SonioxRegion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class KeyTestResult(
    val ok: Boolean,
    val message: String,
    val detectedSonioxRegion: SonioxRegion? = null
)

data class SpeakerIdentificationResult(
    val speakerNames: Map<String, String>,
    val assignments: Map<Int, String>
)

class ApiService(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()
) {
    suspend fun testGeminiKey(apiKey: String): KeyTestResult = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            return@withContext KeyTestResult(false, "Enter a Gemini API key first.")
        }
        try {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-transcribe-live-1")
                .header("x-goog-api-key", trimmed)
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                when {
                    res.isSuccessful -> KeyTestResult(true, "Gemini key verified (gemini-transcribe-live-1 ready).")
                    res.code == 404 -> testGeminiFallbackFlash(trimmed)
                    res.code == 401 || res.code == 403 -> KeyTestResult(false, "Invalid Gemini API key (HTTP ${res.code}).")
                    else -> KeyTestResult(false, "Gemini check failed (HTTP ${res.code}).")
                }
            }
        } catch (t: Throwable) {
            KeyTestResult(false, SecretScrubber.scrub(t.message ?: "Network error verifying Gemini key."))
        }
    }

    private fun testGeminiFallbackFlash(apiKey: String): KeyTestResult {
        val body = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "OK")))
                )
            )
            put("generationConfig", JSONObject().put("maxOutputTokens", 4))
        }.toString().toRequestBody(JSON_MEDIA_TYPE)

        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(body)
            .build()
        return client.newCall(req).execute().use { res ->
            if (res.isSuccessful) {
                KeyTestResult(true, "Gemini API key verified.")
            } else {
                KeyTestResult(false, "Gemini key check failed (HTTP ${res.code}).")
            }
        }
    }

    suspend fun testDeepgramKey(apiKey: String): KeyTestResult = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            return@withContext KeyTestResult(false, "Enter a Deepgram API key first.")
        }
        try {
            val req = Request.Builder()
                .url("https://api.deepgram.com/v1/projects")
                .header("Authorization", "Token $trimmed")
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                when {
                    res.isSuccessful -> KeyTestResult(true, "Deepgram Nova-3 key verified.")
                    res.code == 401 || res.code == 403 -> KeyTestResult(false, "Invalid Deepgram API key (HTTP ${res.code}).")
                    else -> KeyTestResult(false, "Deepgram check failed (HTTP ${res.code}).")
                }
            }
        } catch (t: Throwable) {
            KeyTestResult(false, SecretScrubber.scrub(t.message ?: "Network error verifying Deepgram key."))
        }
    }

    suspend fun testSonioxKey(
        apiKey: String,
        region: SonioxRegion = SonioxRegion.AUTO
    ): KeyTestResult {
        val trimmed = WsParsers.normalizeSonioxApiKey(apiKey)
        if (trimmed.isEmpty()) return KeyTestResult(false, "Enter a Soniox API key first.")

        val regionsToTry = if (region == SonioxRegion.AUTO) {
            region.orderedEndpoints()
        } else {
            listOf(region)
        }

        var lastFailure: KeyTestResult? = null
        for (candidate in regionsToTry) {
            val probe = probeSonioxEndpoint(trimmed, candidate, WsParsers.SONIOX_MODEL)
            if (probe.ok) return probe.result
            if (probe.retryWithFallbackModel) {
                val fallback = probeSonioxEndpoint(trimmed, candidate, WsParsers.SONIOX_FALLBACK_MODEL)
                if (fallback.ok) return fallback.result
                lastFailure = fallback.result
            } else {
                lastFailure = probe.result
            }
            // Only probe additional regional endpoints on auth/region rejection.
            if (!probe.isAuthRejection) break
        }

        return lastFailure ?: KeyTestResult(false, "Soniox key check failed.")
    }

    private data class SonioxProbeOutcome(
        val result: KeyTestResult,
        val isAuthRejection: Boolean = false,
        val retryWithFallbackModel: Boolean = false
    ) {
        val ok: Boolean get() = result.ok
    }

    private suspend fun probeSonioxEndpoint(
        apiKey: String,
        region: SonioxRegion,
        model: String
    ): SonioxProbeOutcome {
        val url = region.wsUrl ?: SonioxLiveAdapter.SONIOX_WS_URL
        val outcome = CompletableDeferred<SonioxProbeOutcome>()
        var opened = false
        val socket = client.newWebSocket(
            Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened = true
                    webSocket.send(
                        WsParsers.buildSonioxConfigJson(
                            includeLanguageHints = false,
                            model = model
                        )
                    )
                    webSocket.send("")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val frame = WsParsers.parseSonioxFrame(text) ?: return
                    val probe = when {
                        frame.errorCode == "401" || frame.errorCode == "403" ||
                            frame.errorType.equals("unauthenticated", ignoreCase = true) -> {
                            SonioxProbeOutcome(
                                result = KeyTestResult(
                                    false,
                                    "Invalid Soniox API key for ${region.label} region."
                                ),
                                isAuthRejection = true
                            )
                        }
                        frame.errorCode != null -> {
                            val modelError = frame.errorType.equals("model_not_available", ignoreCase = true)
                            val detail = SecretScrubber.scrub(
                                frame.errorMessage ?: "Soniox error (${frame.errorCode})."
                            )
                            SonioxProbeOutcome(
                                result = KeyTestResult(false, "Soniox (${region.label}): $detail"),
                                retryWithFallbackModel = modelError && model != WsParsers.SONIOX_FALLBACK_MODEL
                            )
                        }
                        frame.finished || frame.tokens.isNotEmpty() -> {
                            SonioxProbeOutcome(
                                result = KeyTestResult(
                                    ok = true,
                                    message = "Soniox Real-Time ($model · ${region.label}) key verified.",
                                    detectedSonioxRegion = region
                                )
                            )
                        }
                        else -> return
                    }
                    outcome.complete(probe)
                    webSocket.close(1000, "Key check complete")
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!outcome.isCompleted && opened && code == 1000) {
                        outcome.complete(
                            SonioxProbeOutcome(
                                result = KeyTestResult(
                                    ok = true,
                                    message = "Soniox Real-Time ($model · ${region.label}) key verified.",
                                    detectedSonioxRegion = region
                                )
                            )
                        )
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val httpCode = response?.code ?: 0
                    val detail = runCatching {
                        WsParsers.parseSonioxHttpError(response?.body?.string())
                    }.getOrNull()
                    val authRejected = httpCode == 401 || httpCode == 403
                    val message = if (authRejected) {
                        SecretScrubber.scrub(
                            detail ?: "Invalid Soniox API key for ${region.label} region (HTTP $httpCode)."
                        )
                    } else {
                        SecretScrubber.scrub(
                            detail ?: t.message ?: "Soniox (${region.label}) key check failed."
                        )
                    }
                    outcome.complete(
                        SonioxProbeOutcome(
                            result = KeyTestResult(false, message),
                            isAuthRejection = authRejected
                        )
                    )
                }
            }
        )
        return try {
            withTimeoutOrNull(6_000L) { outcome.await() }
                ?: SonioxProbeOutcome(KeyTestResult(false, "Soniox (${region.label}) key check timed out."))
        } finally {
            socket.close(1000, "Key check finished")
        }
    }

    suspend fun identifySpeakersInTranscript(
        apiKey: String,
        segments: List<com.livebilingual.app.model.TranscriptSegment>
    ): Result<SpeakerIdentificationResult> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Save a Gemini API key to identify speakers."))
        }
        if (segments.size < 2) {
            return@withContext Result.failure(IllegalArgumentException("At least two segments are required."))
        }
        try {
            val indexed = segments.mapIndexed { index, segment -> "$index: ${segment.text}" }.joinToString("\n")
            val prompt = "Identify distinct speakers in this transcript. Return strict JSON with exactly " +
                "\"speakers\" mapping speaker IDs to display labels and \"assignments\" mapping zero-based " +
                "segment indexes to speaker IDs. Do not invent names; use Speaker 1, Speaker 2, etc.\n$indexed"
            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                    )
                )
                put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            }.toString().toRequestBody(JSON_MEDIA_TYPE)
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent")
                .header("x-goog-api-key", apiKey.trim())
                .post(payload)
                .build()
            client.newCall(req).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Speaker identification failed (HTTP ${response.code}).")
                    )
                }
                val responseText = JSONObject(body).optJSONArray("candidates")
                    ?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                    ?.optJSONObject(0)?.optString("text", "").orEmpty()
                val jsonText = responseText.trim()
                    .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                val parsed = JSONObject(jsonText)
                val namesJson = parsed.optJSONObject("speakers") ?: JSONObject()
                val names = buildMap {
                    namesJson.keys().forEach { id ->
                        namesJson.optString(id, "").trim().takeIf(String::isNotEmpty)?.let { put(id, it) }
                    }
                }
                val assignmentsJson = parsed.optJSONObject("assignments") ?: JSONObject()
                val assignments = buildMap {
                    assignmentsJson.keys().forEach { index ->
                        val parsedIndex = index.toIntOrNull() ?: return@forEach
                        val speakerId = assignmentsJson.optString(index, "")
                        if (parsedIndex in segments.indices && speakerId in names) put(parsedIndex, speakerId)
                    }
                }
                if (assignments.isEmpty()) {
                    Result.failure(IllegalStateException("The response did not contain valid speaker assignments."))
                } else {
                    Result.success(SpeakerIdentificationResult(names, assignments))
                }
            }
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(SecretScrubber.scrub(t.message ?: "Speaker identification failed.")))
        }
    }

    suspend fun summarizeTranscript(
        apiKey: String,
        sessionLabel: String,
        transcriptText: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Save a Gemini API key in Settings to summarize."))
        }
        if (transcriptText.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Transcript is empty."))
        }
        try {
            val prompt = buildString {
                appendLine("You are a concise bilingual meeting note summarizer for English + Egyptian Arabic transcripts.")
                appendLine("Produce clean Markdown with two sections:")
                appendLine("## Summary")
                appendLine("(3-5 concise bullet points capturing key decisions/topics; keep specific technical terms or Arabic quotes intact)")
                appendLine("## Action Items")
                appendLine("- [ ] Owner/task bullets (or '- None explicitly mentioned.' if none).")
                appendLine()
                appendLine("Session: $sessionLabel")
                appendLine("Transcript:")
                append(transcriptText.take(80_000))
            }

            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                    )
                )
            }.toString().toRequestBody(JSON_MEDIA_TYPE)

            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent")
                .header("x-goog-api-key", trimmedKey)
                .post(payload)
                .build()

            client.newCall(req).execute().use { res ->
                val rawBody = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException(SecretScrubber.scrub("Summarize failed (HTTP ${res.code})."))
                    )
                }
                val json = JSONObject(rawBody)
                val text = json.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text", "")
                    .orEmpty()
                    .trim()
                if (text.isEmpty()) {
                    Result.failure(IllegalStateException("Empty summary returned."))
                } else {
                    Result.success(text)
                }
            }
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(SecretScrubber.scrub(t.message ?: "Summarize request failed.")))
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
