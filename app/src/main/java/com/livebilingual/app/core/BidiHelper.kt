package com.livebilingual.app.core

import android.text.BidiFormatter
import android.text.TextDirectionHeuristics

object BidiHelper {

    fun isArabicChar(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x0600..0x06FF) ||
            (code in 0x0750..0x077F) ||
            (code in 0x08A0..0x08FF) ||
            (code in 0xFB50..0xFDFF) ||
            (code in 0xFE70..0xFEFF)
    }

    fun isLatinChar(ch: Char): Boolean {
        return (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch.code in 0x00C0..0x024F)
    }

    fun isFirstStrongRtl(text: String): Boolean {
        for (ch in text) {
            if (isArabicChar(ch)) return true
            if (isLatinChar(ch)) return false
        }
        return false
    }

    fun containsArabic(text: String): Boolean = text.any { isArabicChar(it) }

    fun containsLatin(text: String): Boolean = text.any { isLatinChar(it) }

    fun normalizeTranscriptText(raw: String): String {
        return raw.replace(Regex("\\s+"), " ").trim()
    }

    fun formatForAndroidTextView(text: String): CharSequence {
        val clean = normalizeTranscriptText(text)
        if (clean.isEmpty()) return ""
        return runCatching {
            val rtl = isFirstStrongRtl(clean)
            val formatter = BidiFormatter.getInstance(rtl)
            val heuristic = if (rtl) {
                TextDirectionHeuristics.FIRSTSTRONG_RTL
            } else {
                TextDirectionHeuristics.FIRSTSTRONG_LTR
            }

            fun formatSpeakerOverlayLine(speakerLabel: String?, text: String): String {
                val caption = formatForAndroidTextView(text).toString()
                if (speakerLabel.isNullOrBlank()) return caption
                return "\u2068$speakerLabel:\u2069 $caption"
            }
            formatter.unicodeWrap(clean, heuristic, true)
        }.getOrNull() ?: clean
    }

    fun formatDurationClock(durationMs: Long): String {
        val safeSec = (durationMs.coerceAtLeast(0L)) / 1000L
        val hours = safeSec / 3600L
        val minutes = (safeSec % 3600L) / 60L
        val seconds = safeSec % 60L
        return String.format("%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun formatOffsetBadge(offsetMs: Long): String {
        val safeSec = (offsetMs.coerceAtLeast(0L)) / 1000L
        val hours = safeSec / 3600L
        val minutes = (safeSec % 3600L) / 60L
        val seconds = safeSec % 60L
        return if (hours > 0L) {
            String.format("%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format("%02d:%02d", minutes, seconds)
        }
    }
}
