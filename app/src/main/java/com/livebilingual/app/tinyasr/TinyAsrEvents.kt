package com.livebilingual.app.tinyasr

import org.json.JSONArray
import org.json.JSONObject

data class TinyAsrEvents(
    val committedLines: List<String> = emptyList(),
    val partialText: String? = null,
    val replacedText: String? = null,
    val hasPartialEvent: Boolean = false,
    val endOfTurn: Boolean = false,
    val eouProbability: Double? = null
) {
    val committedText: String?
        get() = committedLines.joinToString(" ").trim().takeIf(String::isNotEmpty)
}

data class TinyLidResult(
    val speechSamples: Long,
    val detected: Boolean,
    val language: String?,
    val probability: Float
) {
    val speechSeconds: Float
        get() = speechSamples / 16_000f
}

object TinyAsrEventsParser {
    fun parse(raw: String?): TinyAsrEvents {
        if (raw.isNullOrBlank()) return TinyAsrEvents()
        val events = runCatching { JSONArray(raw) }.getOrNull() ?: return TinyAsrEvents()
        val commits = ArrayList<String>()
        var partial: String? = null
        var hasPartialEvent = false
        var replaced: String? = null
        var endOfTurn = false
        var eouProb: Double? = null

        for (index in 0 until events.length()) {
            val event = events.optJSONObject(index) ?: continue
            when (event.optString("type")) {
                "commit" -> {
                    val text = wordsToText(event.optJSONArray("words"))
                    if (text.isNotBlank()) commits.add(text)
                }
                "replace" -> {
                    val text = wordsToText(event.optJSONArray("words"))
                    if (text.isNotBlank()) replaced = text
                }
                "partial" -> {
                    hasPartialEvent = true
                    val open = wordsToText(event.optJSONArray("open"))
                    val tail = wordsToText(event.optJSONArray("tail"))
                    partial = joinTexts(open, tail)
                }
                "eou" -> {
                    val p = event.optDouble("p", Double.NaN)
                    if (!p.isNaN()) {
                        eouProb = p
                        if (p > 0.5) endOfTurn = true
                    }
                }
            }
        }
        return TinyAsrEvents(
            committedLines = commits,
            partialText = partial,
            replacedText = replaced,
            hasPartialEvent = hasPartialEvent,
            endOfTurn = endOfTurn,
            eouProbability = eouProb
        )
    }

    fun parseLid(raw: String?): TinyLidResult? {
        if (raw.isNullOrBlank()) return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val speechSamples = json.optLong("speechSamples", 0L).coerceAtLeast(0L)
        val detected = json.optBoolean("detected", false)
        val lang = json.optString("lang", "").trim().takeIf(String::isNotEmpty)
        val prob = json.optDouble("p", 0.0).toFloat().coerceIn(0f, 1f)
        return TinyLidResult(
            speechSamples = speechSamples,
            detected = detected && lang != null,
            language = if (detected) lang else null,
            probability = if (detected) prob else 0f
        )
    }

    private fun wordsToText(words: JSONArray?): String {
        if (words == null) return ""
        val out = StringBuilder()
        for (index in 0 until words.length()) {
            val word = words.optJSONObject(index) ?: continue
            val text = word.optString("text", "")
            if (text.isEmpty()) continue
            val trimmed = text.trim()
            if (trimmed.isEmpty()) continue
            val join = word.optBoolean("join", false)
            if (out.isNotEmpty() && !join) out.append(' ')
            out.append(trimmed)
        }
        return out.toString().trim()
    }

    private fun joinTexts(first: String?, second: String?): String? {
        val a = first.orEmpty().trim()
        val b = second.orEmpty().trim()
        return when {
            a.isBlank() -> b.ifBlank { null }
            b.isBlank() -> a
            else -> "$a $b"
        }
    }
}
