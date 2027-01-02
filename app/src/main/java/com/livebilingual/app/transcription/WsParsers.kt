package com.livebilingual.app.transcription

import com.livebilingual.app.core.BidiHelper
import com.livebilingual.app.core.SecretScrubber
import com.livebilingual.app.model.TranscriptEvent
import org.json.JSONArray
import org.json.JSONObject

sealed interface GeminiServerFrame {
    data object SetupComplete : GeminiServerFrame
    data class Interim(val text: String) : GeminiServerFrame
    data class Final(val text: String) : GeminiServerFrame
    data object TurnBoundary : GeminiServerFrame
    data class GoAway(val timeLeft: String) : GeminiServerFrame
    data class SessionResumption(val newHandle: String, val resumable: Boolean) : GeminiServerFrame
    data object Ignored : GeminiServerFrame
}

data class SpeakerRun(val speakerId: String?, val text: String)
data class DeepgramParsedFrame(
    val transcript: String,
    val isFinal: Boolean,
    val speechFinal: Boolean,
    val speakerRuns: List<SpeakerRun> = emptyList()
)

data class SonioxToken(val text: String, val isFinal: Boolean, val speakerId: String?)
data class SonioxParsedFrame(
    val tokens: List<SonioxToken>,
    val finished: Boolean,
    val errorCode: String?,
    val errorMessage: String?,
    val errorType: String? = null
)

object WsParsers {
    const val GEMINI_MODEL_RESOURCE = "models/gemini-transcribe-live-1"
    const val SONIOX_MODEL = "stt-rt-v6"
    const val SONIOX_FALLBACK_MODEL = "stt-rt-v4"

    private const val GEMINI_RAW_INSTRUCTION =
        "You are a strict raw verbatim speech-to-text transcriber for spoken English and Egyptian Arabic (ar-EG). " +
            "Preserve every spoken word, slang term, filler word, hesitation, and mid-sentence code-switch in its original " +
            "script (Arabic script for Arabic/Egyptian dialect, Latin script for English). NEVER translate between Arabic " +
            "and English, NEVER rewrite Egyptian dialect into Modern Standard Arabic, NEVER polish grammar, and NEVER " +
            "generate conversational replies. Ignore singing, humming, coughing, or background noise silently."

    fun buildGeminiSetupJson(
        resumptionHandle: String? = null,
        geminiBilingualLock: Boolean = true,
        rawVerbatimMode: Boolean = true
    ): String {
        val setup = JSONObject().apply {
            put("model", GEMINI_MODEL_RESOURCE)
            put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("TEXT"))
                    .put("temperature", 0.0)
            )
            if (rawVerbatimMode) {
                put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", GEMINI_RAW_INSTRUCTION))))
            }
            put(
                "inputAudioTranscription",
                JSONObject().put(
                    "languageCodes",
                    if (geminiBilingualLock) JSONArray().put("en-US").put("ar-EG") else JSONArray()
                )
            )
            put(
                "realtimeInputConfig",
                JSONObject().put(
                    "automaticActivityDetection",
                    JSONObject().put("disabled", false).put("silenceDurationMs", 1200)
                )
            )
            if (!resumptionHandle.isNullOrBlank()) {
                put("sessionResumption", JSONObject().put("handle", resumptionHandle))
            }
        }
        return JSONObject().put("setup", setup).toString()
    }

    fun parseGeminiFrame(rawJson: String): List<GeminiServerFrame> {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val events = ArrayList<GeminiServerFrame>(2)
        if (json.has("setupComplete")) events.add(GeminiServerFrame.SetupComplete)
        json.optJSONObject("goAway")?.let {
            events.add(GeminiServerFrame.GoAway(it.optString("timeLeft", "")))
        }
        json.optJSONObject("sessionResumptionUpdate")?.let { resumption ->
            val handle = resumption.optString("newHandle", "")
            if (handle.isNotBlank()) {
                events.add(GeminiServerFrame.SessionResumption(handle, resumption.optBoolean("resumable", false)))
            }
        }
        json.optJSONObject("serverContent")?.let { content ->
            content.optJSONObject("interimInputTranscription")
                ?.optString("text", "")
                ?.let(BidiHelper::normalizeTranscriptText)
                ?.takeIf(String::isNotEmpty)
                ?.let { events.add(GeminiServerFrame.Interim(it)) }
            content.optJSONObject("inputTranscription")
                ?.optString("text", "")
                ?.let(BidiHelper::normalizeTranscriptText)
                ?.takeIf(String::isNotEmpty)
                ?.let { events.add(GeminiServerFrame.Final(it)) }
            if (content.optBoolean("turnComplete", false) || content.optBoolean("interrupted", false)) {
                events.add(GeminiServerFrame.TurnBoundary)
            }
        }
        return events
    }

    /**
     * Builds the Soniox real-time start config JSON.
     * Authentication is sent strictly via the `Authorization: Bearer` WebSocket header;
     * the deprecated `api_key` JSON field is omitted per Soniox's v6 WebSocket spec.
     */
    fun buildSonioxConfigJson(
        includeLanguageHints: Boolean = true,
        model: String = SONIOX_MODEL
    ): String =
        JSONObject().apply {
            put("model", model)
            put("audio_format", "pcm_s16le")
            put("sample_rate", 16000)
            put("num_channels", 1)
            if (includeLanguageHints) {
                put("language_hints", JSONArray().put("en").put("ar"))
                put("enable_language_identification", true)
                put("enable_speaker_diarization", true)
                put("enable_endpoint_detection", true)
            }
        }.toString()

    fun normalizeSonioxApiKey(rawKey: String): String =
        rawKey.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()

    fun parseSonioxHttpError(rawBody: String?): String? {
        if (rawBody.isNullOrBlank()) return null
        val json = runCatching { JSONObject(rawBody) }.getOrNull() ?: return null
        val message = json.optString("message", "")
            .ifBlank { json.optString("error_message", "") }
            .trim()
        val type = json.optString("error_type", "").trim()
        return when {
            message.isNotEmpty() && type.isNotEmpty() && !message.contains(type, ignoreCase = true) ->
                "$message ($type)"
            message.isNotEmpty() -> message
            type.isNotEmpty() -> type
            else -> null
        }
    }

    fun parseSonioxFrame(rawJson: String): SonioxParsedFrame? {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val rawTokens = json.optJSONArray("tokens") ?: JSONArray()
        val tokens = buildList {
            for (i in 0 until rawTokens.length()) {
                val token = rawTokens.optJSONObject(i) ?: continue
                val text = token.optString("text", "")
                if (text.isNotEmpty()) {
                    add(
                        SonioxToken(
                            text = text,
                            isFinal = token.optBoolean("is_final", false),
                            speakerId = token.optString("speaker", "").takeIf(String::isNotBlank)
                        )
                    )
                }
            }
        }
        val errorCode = json.opt("error_code")?.takeUnless { it == JSONObject.NULL }?.toString()
            ?: json.opt("status_code")?.takeUnless { it == JSONObject.NULL }?.toString()
        val errorMessage = json.optString("error_message", "")
            .ifBlank { json.optString("message", "") }
            .takeIf(String::isNotBlank)
        val errorType = json.optString("error_type", "").takeIf(String::isNotBlank)
        return SonioxParsedFrame(
            tokens = tokens,
            finished = json.optBoolean("finished", false),
            errorCode = errorCode,
            errorMessage = errorMessage,
            errorType = errorType
        )
    }

    fun parseDeepgramFrame(rawJson: String): DeepgramParsedFrame? {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        if (json.optString("type") != "Results") return null
        val alternative = json.optJSONObject("channel")
            ?.optJSONArray("alternatives")
            ?.optJSONObject(0) ?: return null
        val words = alternative.optJSONArray("words") ?: JSONArray()
        val runs = ArrayList<SpeakerRun>()
        var currentSpeaker: String? = null
        val currentWords = ArrayList<String>()
        var sawSpeaker = false
        fun finishRun() {
            if (currentWords.isNotEmpty()) {
                runs.add(SpeakerRun(currentSpeaker, currentWords.joinToString(" ")))
                currentWords.clear()
            }
        }
        for (i in 0 until words.length()) {
            val word = words.optJSONObject(i) ?: continue
            val text = word.optString("punctuated_word", word.optString("word", "")).trim()
            if (text.isEmpty()) continue
            val speaker = if (word.has("speaker") && !word.isNull("speaker")) {
                sawSpeaker = true
                (word.optInt("speaker", -1) + 1).takeIf { it > 0 }?.toString()
            } else null
            if (currentWords.isNotEmpty() && speaker != currentSpeaker) finishRun()
            if (currentWords.isEmpty()) currentSpeaker = speaker
            currentWords.add(text)
        }
        finishRun()
        val transcript = BidiHelper.normalizeTranscriptText(alternative.optString("transcript", ""))
        val normalizedRuns = if (sawSpeaker) runs else emptyList()
        return DeepgramParsedFrame(transcript, json.optBoolean("is_final", false), json.optBoolean("speech_final", false), normalizedRuns)
    }

    fun shouldAcceptFinal(incomingRaw: String, lastFinalText: String?, msSinceLastFinal: Long): Boolean {
        val clean = BidiHelper.normalizeTranscriptText(incomingRaw)
        if (clean.isEmpty()) return false
        if (lastFinalText == null) return true
        return clean != BidiHelper.normalizeTranscriptText(lastFinalText) || msSinceLastFinal >= 5_000L
    }

    fun endsWithSentencePunctuation(text: String): Boolean {
        val trimmed = text.trimEnd()
        return trimmed.isNotEmpty() && trimmed.last() in charArrayOf('.', '?', '!', '؟', '۔')
    }

    fun shouldFlushInterimBeforePartial(previousInterim: String, nextPartial: String): Boolean {
        val prev = BidiHelper.normalizeTranscriptText(previousInterim)
        val next = BidiHelper.normalizeTranscriptText(nextPartial)
        if (prev.length < 16 || next.isEmpty()) return false
        if (next.startsWith(prev, true) || prev.startsWith(next, true)) return false
        val commonPrefixLength = prev.zip(next).takeWhile { (a, b) -> a.equals(b, true) }.size
        if (commonPrefixLength >= next.length * 0.65f) return false
        return next.length < prev.length * 0.65f
    }

    fun tailOverlayLines(lines: List<String>, maxChars: Int = 180): String {
        val cleaned = lines.map(BidiHelper::normalizeTranscriptText).filter(String::isNotEmpty)
        if (cleaned.isEmpty()) return ""
        return cleaned.takeLast(3).map { line ->
            if (line.length <= maxChars) line else {
                val tail = line.takeLast(maxChars)
                val firstSpace = tail.indexOf(' ')
                "…" + if (firstSpace in 1..24) tail.substring(firstSpace + 1) else tail
            }
        }.joinToString("\n")
    }
}

class SonioxTokenAccumulator {
    private val committedText = StringBuilder()
    private var activeSpeakerId: String? = null
    private var provisionalText = ""

    fun onFrame(frame: SonioxParsedFrame): List<TranscriptEvent> {
        val events = ArrayList<TranscriptEvent>()
        if (frame.errorCode != null) {
            events.add(
                TranscriptEvent.Error(
                    SecretScrubber.scrub(frame.errorMessage ?: "Soniox error ${frame.errorCode}"),
                    shouldFailover = false
                )
            )
            return events
        }
        provisionalText = ""
        frame.tokens.forEach { token ->
            if (token.text == "<end>" || token.text == "<fin>") {
                flushCommitted(events)
                return@forEach
            }
            if (!token.isFinal) {
                if (activeSpeakerId == null) activeSpeakerId = token.speakerId
                provisionalText += token.text
                return@forEach
            }
            if (committedText.isNotEmpty() && token.speakerId != null && token.speakerId != activeSpeakerId) {
                flushCommitted(events)
            }
            if (activeSpeakerId == null) activeSpeakerId = token.speakerId
            committedText.append(token.text)
            val current = committedText.toString()
            if ((current.length >= 40 && WsParsers.endsWithSentencePunctuation(current)) || current.length >= 240) {
                flushCommitted(events)
            }
        }
        if (frame.finished) {
            if (provisionalText.isNotBlank()) {
                committedText.append(provisionalText)
                provisionalText = ""
            }
            flushCommitted(events)
        } else {
            val visible = BidiHelper.normalizeTranscriptText(committedText.toString() + provisionalText)
            if (visible.isNotEmpty()) events.add(TranscriptEvent.Partial(visible, activeSpeakerId))
        }
        return events
    }

    fun flush(): List<TranscriptEvent> = buildList {
        if (provisionalText.isNotBlank()) {
            committedText.append(provisionalText)
            provisionalText = ""
        }
        flushCommitted(this)
    }

    private fun flushCommitted(events: MutableList<TranscriptEvent>) {
        val text = BidiHelper.normalizeTranscriptText(committedText.toString())
        if (text.isNotEmpty()) events.add(TranscriptEvent.Final(text, activeSpeakerId))
        committedText.clear()
        activeSpeakerId = null
    }
}

class DeepgramSentenceAccumulator {
    private val committedParts = ArrayList<String>()
    private var activeSpeakerId: String? = null

    fun onFrame(frame: DeepgramParsedFrame): Pair<String?, String?> {
        val transcript = frame.transcript
        if (!frame.isFinal) {
            val combined = (committedParts + listOfNotNull(transcript.takeIf(String::isNotEmpty))).joinToString(" ").trim()
            return Pair(combined.takeIf(String::isNotEmpty), null)
        }
        if (transcript.isNotEmpty()) committedParts.add(transcript)
        val currentText = committedParts.joinToString(" ").trim()
        return if (currentText.isNotEmpty() && (
                frame.speechFinal || WsParsers.endsWithSentencePunctuation(currentText) || currentText.length >= 220
            )
        ) {
            committedParts.clear()
            Pair(null, currentText)
        } else Pair(currentText.takeIf(String::isNotEmpty), null)
    }

    fun consume(frame: DeepgramParsedFrame): List<TranscriptEvent> {
        val events = ArrayList<TranscriptEvent>()
        val runs = frame.speakerRuns.ifEmpty {
            listOfNotNull(frame.transcript.takeIf(String::isNotEmpty)?.let { SpeakerRun(null, it) })
        }
        if (!frame.isFinal) {
            runs.forEach { events.add(TranscriptEvent.Partial(it.text, it.speakerId)) }
            return events
        }
        for (run in runs) {
            if (committedParts.isNotEmpty() && run.speakerId != activeSpeakerId) {
                flush(events)
            }
            if (committedParts.isEmpty()) activeSpeakerId = run.speakerId
            committedParts.add(run.text)
            val text = committedParts.joinToString(" ").trim()
            if (WsParsers.endsWithSentencePunctuation(text) || text.length >= 220) flush(events)
        }
        if (frame.speechFinal) flush(events)
        else if (committedParts.isNotEmpty()) {
            events.add(TranscriptEvent.Partial(committedParts.joinToString(" ").trim(), activeSpeakerId))
        }
        return events
    }

    fun flushPending(): String? {
        if (committedParts.isEmpty()) return null
        val text = committedParts.joinToString(" ").trim()
        committedParts.clear()
        activeSpeakerId = null
        return text.takeIf(String::isNotEmpty)
    }

    fun flushPendingEvent(): TranscriptEvent.Final? {
        val speaker = activeSpeakerId
        return flushPending()?.let { TranscriptEvent.Final(it, speaker) }
    }

    private fun flush(events: MutableList<TranscriptEvent>) {
        val speaker = activeSpeakerId
        flushPending()?.let { events.add(TranscriptEvent.Final(it, speaker)) }
    }
}
