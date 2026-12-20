package com.livebilingual.app.transcription

import com.livebilingual.app.core.BidiHelper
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

data class DeepgramParsedFrame(
    val transcript: String,
    val isFinal: Boolean,
    val speechFinal: Boolean
)

object WsParsers {
    const val GEMINI_MODEL_RESOURCE = "models/gemini-transcribe-live-1"

    fun buildGeminiSetupJson(resumptionHandle: String? = null): String {
        val setup = JSONObject().apply {
            put("model", GEMINI_MODEL_RESOURCE)
            put(
                "generationConfig",
                JSONObject().put("responseModalities", JSONArray().put("TEXT"))
            )
            put(
                "inputAudioTranscription",
                JSONObject().put("languageCodes", JSONArray())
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

        if (json.has("setupComplete")) {
            events.add(GeminiServerFrame.SetupComplete)
        }

        val goAway = json.optJSONObject("goAway")
        if (goAway != null) {
            events.add(GeminiServerFrame.GoAway(goAway.optString("timeLeft", "")))
        }

        val resumption = json.optJSONObject("sessionResumptionUpdate")
        if (resumption != null) {
            val handle = resumption.optString("newHandle", "")
            val resumable = resumption.optBoolean("resumable", false)
            if (handle.isNotBlank()) {
                events.add(GeminiServerFrame.SessionResumption(handle, resumable))
            }
        }

        val content = json.optJSONObject("serverContent")
        if (content != null) {
            val interim = content.optJSONObject("interimInputTranscription")
                ?.optString("text", "")
                ?.let { BidiHelper.normalizeTranscriptText(it) }
                .orEmpty()
            if (interim.isNotEmpty()) {
                events.add(GeminiServerFrame.Interim(interim))
            }

            val finalTxt = content.optJSONObject("inputTranscription")
                ?.optString("text", "")
                ?.let { BidiHelper.normalizeTranscriptText(it) }
                .orEmpty()
            if (finalTxt.isNotEmpty()) {
                events.add(GeminiServerFrame.Final(finalTxt))
            }

            if (content.optBoolean("turnComplete", false) || content.optBoolean("interrupted", false)) {
                events.add(GeminiServerFrame.TurnBoundary)
            }
        }

        return events
    }

    fun parseDeepgramFrame(rawJson: String): DeepgramParsedFrame? {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        if (json.optString("type") != "Results") return null
        val channel = json.optJSONObject("channel") ?: return null
        val alternatives = channel.optJSONArray("alternatives") ?: return null
        if (alternatives.length() == 0) return null
        val transcript = BidiHelper.normalizeTranscriptText(
            alternatives.optJSONObject(0)?.optString("transcript", "").orEmpty()
        )
        return DeepgramParsedFrame(
            transcript = transcript,
            isFinal = json.optBoolean("is_final", false),
            speechFinal = json.optBoolean("speech_final", false)
        )
    }

    fun shouldAcceptFinal(
        incomingRaw: String,
        lastFinalText: String?,
        msSinceLastFinal: Long
    ): Boolean {
        val clean = BidiHelper.normalizeTranscriptText(incomingRaw)
        if (clean.isEmpty()) return false
        if (lastFinalText == null) return true
        val prev = BidiHelper.normalizeTranscriptText(lastFinalText)
        if (clean == prev && msSinceLastFinal < 5_000L) return false
        return true
    }

    fun endsWithSentencePunctuation(text: String): Boolean {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return false
        val last = trimmed.last()
        return last == '.' || last == '?' || last == '!' || last == '؟' || last == '۔'
    }

    /**
     * Protects accumulated live interim speech from being silently wiped if the streaming model
     * resets its hypothesis (e.g., after singing, humming, noise, or mid-utterance language switch).
     */
    fun shouldFlushInterimBeforePartial(previousInterim: String, nextPartial: String): Boolean {
        val prev = BidiHelper.normalizeTranscriptText(previousInterim)
        val next = BidiHelper.normalizeTranscriptText(nextPartial)
        if (prev.length < 16 || next.isEmpty()) return false
        if (next.startsWith(prev, ignoreCase = true) || prev.startsWith(next, ignoreCase = true)) {
            return false
        }
        val commonPrefixLength = prev.zip(next).takeWhile { (a, b) ->
            a.equals(b, ignoreCase = true)
        }.size
        if (commonPrefixLength >= next.length * 0.65f) return false
        return next.length < (prev.length * 0.65f)
    }

    /**
     * Ensures the 3-line native floating caption TextView always displays the most recent words
     * (Android ignores TruncateAt.START on multi-line TextViews).
     */
    fun tailOverlayLines(lines: List<String>, maxChars: Int = 180): String {
        val cleaned = lines.map { BidiHelper.normalizeTranscriptText(it) }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return ""
        val recent = cleaned.takeLast(3).map { line ->
            if (line.length <= maxChars) {
                line
            } else {
                val tail = line.takeLast(maxChars)
                val firstSpace = tail.indexOf(' ')
                val trimmed = if (firstSpace in 1..24) tail.substring(firstSpace + 1) else tail
                "…$trimmed"
            }
        }
        return recent.joinToString("\n")
    }
}

class DeepgramSentenceAccumulator {
    private val committedParts = ArrayList<String>()

    fun onFrame(frame: DeepgramParsedFrame): Pair<String?, String?> {
        if (!frame.isFinal) {
            val combined = buildString {
                if (committedParts.isNotEmpty()) append(committedParts.joinToString(" "))
                if (frame.transcript.isNotEmpty()) {
                    if (isNotEmpty()) append(" ")
                    append(frame.transcript)
                }
            }.trim()
            return Pair(combined.takeIf { it.isNotEmpty() }, null)
        }

        if (frame.transcript.isNotEmpty()) {
            committedParts.add(frame.transcript)
        }

        val currentText = committedParts.joinToString(" ").trim()
        val shouldFlush = currentText.isNotEmpty() && (
            frame.speechFinal ||
                WsParsers.endsWithSentencePunctuation(currentText) ||
                currentText.length >= 220
            )

        return if (shouldFlush) {
            committedParts.clear()
            Pair(null, currentText)
        } else {
            Pair(currentText.takeIf { it.isNotEmpty() }, null)
        }
    }

    fun flushPending(): String? {
        if (committedParts.isEmpty()) return null
        val text = committedParts.joinToString(" ").trim()
        committedParts.clear()
        return text.takeIf { it.isNotEmpty() }
    }
}
