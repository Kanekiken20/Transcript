package com.livebilingual.app.storage

import com.livebilingual.app.core.BidiHelper
import com.livebilingual.app.model.AudioSourceMode
import com.livebilingual.app.model.SessionMeta
import com.livebilingual.app.model.SessionRecord
import com.livebilingual.app.model.TranscriptSegment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SessionStorage(
    private val rootDir: File,
    private val nextNumberProvider: suspend () -> Int
) {
    private val sessionsDir: File = File(rootDir, "sessions").apply { mkdirs() }
    private val indexFile: File = File(rootDir, "sessions_index.json")

    @Synchronized
    fun listSessions(): List<SessionMeta> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val raw = indexFile.readText(Charsets.UTF_8)
            val arr = JSONArray(raw)
            val out = ArrayList<SessionMeta>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                out.add(metaFromJson(obj))
            }
            out.sortedByDescending { it.startedAtMs }
        }.getOrDefault(emptyList())
    }

    suspend fun createSessionWithFirstSegment(
        startedAtMs: Long,
        audioMode: AudioSourceMode,
        firstSegment: TranscriptSegment
    ): SessionMeta {
        val number = nextNumberProvider()
        return createSessionWithNumber(
            sessionNumber = number,
            startedAtMs = startedAtMs,
            audioMode = audioMode,
            firstSegment = firstSegment
        )
    }

    @Synchronized
    internal fun createSessionWithNumber(
        sessionNumber: Int,
        startedAtMs: Long,
        audioMode: AudioSourceMode,
        firstSegment: TranscriptSegment
    ): SessionMeta {
        sessionsDir.mkdirs()
        val id = "${sessionNumber}_${startedAtMs}"
        val filename = "sessions/session_${id}.jsonl"
        val file = File(rootDir, filename)
        file.parentFile?.mkdirs()

        appendLineCrashSafe(file, segmentToJsonLine(firstSegment))

        val meta = SessionMeta(
            id = id,
            sessionNumber = sessionNumber,
            label = "Session $sessionNumber",
            filename = filename,
            startedAtMs = startedAtMs,
            updatedAtMs = firstSegment.timestampMs,
            durationMs = firstSegment.offsetMs.coerceAtLeast(0L),
            audioMode = audioMode,
            segmentCount = 1,
            previewText = firstSegment.text.take(160)
        )

        val current = listSessions().filterNot { it.id == id }
        writeIndex(listOf(meta) + current)
        return meta
    }

    @Synchronized
    fun appendSegment(
        sessionId: String,
        segment: TranscriptSegment,
        durationMs: Long
    ): SessionMeta? {
        val list = listSessions()
        val existing = list.find { it.id == sessionId } ?: return null
        val file = File(rootDir, existing.filename)
        file.parentFile?.mkdirs()
        appendLineCrashSafe(file, segmentToJsonLine(segment))

        val updated = existing.copy(
            updatedAtMs = segment.timestampMs,
            durationMs = maxOf(existing.durationMs, durationMs),
            segmentCount = existing.segmentCount + 1,
            previewText = existing.previewText.ifBlank { segment.text.take(160) }
        )
        writeIndex(list.map { if (it.id == sessionId) updated else it })
        return updated
    }

    @Synchronized
    fun updateDuration(sessionId: String, durationMs: Long) {
        val list = listSessions()
        if (list.none { it.id == sessionId }) return
        val updated = list.map {
            if (it.id == sessionId) {
                it.copy(durationMs = maxOf(it.durationMs, durationMs), updatedAtMs = System.currentTimeMillis())
            } else {
                it
            }
        }
        writeIndex(updated)
    }

    @Synchronized
    fun saveSummary(sessionId: String, summaryMarkdown: String): SessionMeta? {
        val list = listSessions()
        var target: SessionMeta? = null
        val updated = list.map {
            if (it.id == sessionId) {
                val copy = it.copy(summaryMarkdown = summaryMarkdown)
                target = copy
                copy
            } else {
                it
            }

            @Synchronized
            fun updateSpeakerNames(sessionId: String, speakerNames: Map<String, String>): SessionMeta? {
                val list = listSessions()
                var target: SessionMeta? = null
                val normalized = speakerNames.mapValues { it.value.trim() }.filterValues(String::isNotEmpty)
                val updated = list.map {
                    if (it.id == sessionId) it.copy(speakerNames = normalized).also { target = it } else it
                }
                if (target != null) writeIndex(updated)
                return target
            }

            @Synchronized
            fun updateSegmentSpeakers(sessionId: String, speakerAssignments: Map<Int, String>): Boolean {
                val meta = listSessions().find { it.id == sessionId } ?: return false
                val file = File(rootDir, meta.filename)
                if (!file.exists()) return false
                val segments = parseJsonl(file.readText(Charsets.UTF_8))
                val updated = segments.mapIndexed { index, segment ->
                    segment.copy(speakerId = speakerAssignments[index] ?: segment.speakerId)
                }
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(updated.joinToString(separator = "\n", postfix = if (updated.isEmpty()) "" else "\n") {
                    segmentToJsonLine(it)
                }, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    return false
                }
                return true
            }
        }
        if (target != null) writeIndex(updated)
        return target
    }

    @Synchronized
    fun loadSession(sessionId: String): SessionRecord? {
        val meta = listSessions().find { it.id == sessionId } ?: return null
        val file = File(rootDir, meta.filename)
        val segments = if (file.exists()) {
            parseJsonl(file.readText(Charsets.UTF_8))
        } else {
            emptyList()
        }
        return SessionRecord(meta = meta, segments = segments)
    }

    @Synchronized
    fun deleteSession(sessionId: String) {
        val list = listSessions()
        val victim = list.find { it.id == sessionId }
        if (victim != null) {
            runCatching { File(rootDir, victim.filename).delete() }
        }
        writeIndex(list.filterNot { it.id == sessionId })
    }

    private fun appendLineCrashSafe(file: File, line: String) {
        FileOutputStream(file, true).use { fos ->
            fos.write((line + "\n").toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
    }

    private fun writeIndex(list: List<SessionMeta>) {
        val arr = JSONArray()
        list.forEach { arr.put(metaToJson(it)) }
        val tmp = File(rootDir, "sessions_index.json.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(arr.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        fun segmentToJsonLine(segment: TranscriptSegment): String {
            return JSONObject().apply {
                put("id", segment.id)
                put("text", segment.text)
                put("timestampMs", segment.timestampMs)
                put("offsetMs", segment.offsetMs)
                put("isRtl", segment.isRtl)
                segment.speakerId?.let { put("speakerId", it) }
            }.toString()
        }

        fun parseJsonl(raw: String): List<TranscriptSegment> {
            if (raw.isBlank()) return emptyList()
            val out = ArrayList<TranscriptSegment>()
            raw.lineSequence().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty()) return@forEach
                runCatching {
                    val obj = JSONObject(trimmed)
                    val id = obj.optString("id")
                    val text = obj.optString("text")
                    if (id.isNotBlank() && text.isNotBlank()) {
                        out.add(
                            TranscriptSegment(
                                id = id,
                                text = text,
                                timestampMs = obj.optLong("timestampMs", 0L),
                                offsetMs = obj.optLong("offsetMs", 0L),
                                isRtl = obj.optBoolean("isRtl", BidiHelper.isFirstStrongRtl(text)),
                                speakerId = obj.optString("speakerId", "").takeIf(String::isNotBlank)
                            )
                        )
                    }
                }
            }
            return out
        }

        fun formatMarkdown(record: SessionRecord): String {
            val meta = record.meta
            val dateStr = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.US).format(Date(meta.startedAtMs))
            val modeLabel = if (meta.audioMode == AudioSourceMode.DEVICE_AUDIO) "Device Audio" else "Microphone"
            val sb = StringBuilder()
            sb.appendLine("# ${meta.label}")
            sb.appendLine()
            sb.appendLine("- **Date:** $dateStr")
            sb.appendLine("- **Duration:** ${BidiHelper.formatDurationClock(meta.durationMs)}")
            sb.appendLine("- **Audio Source:** $modeLabel")
            sb.appendLine("- **Segments:** ${record.segments.size}")
            sb.appendLine()
            if (!meta.summaryMarkdown.isNullOrBlank()) {
                sb.appendLine("---")
                sb.appendLine()
                sb.appendLine(meta.summaryMarkdown.trim())
                sb.appendLine()
            }
            sb.appendLine("---")
            sb.appendLine()
            sb.appendLine("## Transcript")
            sb.appendLine()
            for (seg in record.segments) {
                val speaker = record.meta.resolveSpeakerLabel(seg.speakerId)
                if (speaker == null) {
                    sb.appendLine("**[${BidiHelper.formatOffsetBadge(seg.offsetMs)}]** ${seg.text}")
                } else {
                    sb.appendLine("**[${BidiHelper.formatOffsetBadge(seg.offsetMs)}] $speaker:** ${seg.text}")
                }
                sb.appendLine()
            }
            return sb.toString().trimEnd() + "\n"
        }

        private fun metaToJson(meta: SessionMeta): JSONObject = JSONObject().apply {
            put("id", meta.id)
            put("sessionNumber", meta.sessionNumber)
            put("label", meta.label)
            put("filename", meta.filename)
            put("startedAtMs", meta.startedAtMs)
            put("updatedAtMs", meta.updatedAtMs)
            put("durationMs", meta.durationMs)
            put("audioMode", meta.audioMode.name)
            put("segmentCount", meta.segmentCount)
            put("previewText", meta.previewText)
            if (!meta.summaryMarkdown.isNullOrBlank()) {
                put("summaryMarkdown", meta.summaryMarkdown)
            }
            val names = JSONObject()
            meta.speakerNames.forEach { (id, name) -> names.put(id, name) }
            put("speakerNames", names)
        }

        private fun metaFromJson(obj: JSONObject): SessionMeta = SessionMeta(
            id = obj.optString("id"),
            sessionNumber = obj.optInt("sessionNumber", 1),
            label = obj.optString("label", "Session"),
            filename = obj.optString("filename"),
            startedAtMs = obj.optLong("startedAtMs", 0L),
            updatedAtMs = obj.optLong("updatedAtMs", 0L),
            durationMs = obj.optLong("durationMs", 0L),
            audioMode = runCatching {
                AudioSourceMode.valueOf(obj.optString("audioMode", AudioSourceMode.MIC.name))
            }.getOrDefault(AudioSourceMode.MIC),
            segmentCount = obj.optInt("segmentCount", 0),
            previewText = obj.optString("previewText", ""),
            summaryMarkdown = obj.optString("summaryMarkdown", "").takeIf { it.isNotBlank() },
            speakerNames = obj.optJSONObject("speakerNames")?.let { names ->
                buildMap {
                    names.keys().forEach { key -> names.optString(key, "").takeIf(String::isNotBlank)?.let { put(key, it) } }
                }
            } ?: emptyMap()
        )
    }
}
