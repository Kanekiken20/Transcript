package com.livebilingual.app.transcription

import com.livebilingual.app.core.SecretScrubber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class KeyTestResult(
    val ok: Boolean,
    val message: String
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
