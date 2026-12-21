package com.livebilingual.app.model

enum class AudioSourceMode {
    MIC,
    DEVICE_AUDIO
}

enum class EnginePreference(val label: String) {
    GEMINI_PRIMARY("Gemini Live"),
    SONIOX_LIVE("Soniox Live"),
    DEEPGRAM_NOVA3("Deepgram Nova-3")
}

enum class ConnectionState {
    IDLE,
    CONNECTING,
    LISTENING,
    RECONNECTING,
    ERROR
}

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

data class TranscriptSegment(
    val id: String,
    val text: String,
    val timestampMs: Long,
    val offsetMs: Long,
    val isRtl: Boolean,
    val speakerId: String? = null
)

sealed interface TranscriptEvent {
    data class Partial(val text: String, val speakerId: String? = null) : TranscriptEvent
    data class Final(val text: String, val speakerId: String? = null) : TranscriptEvent
    data object FlushInterim : TranscriptEvent
    data class Status(
        val state: ConnectionState,
        val message: String,
        val activeEngine: String? = null
    ) : TranscriptEvent
    data class Error(
        val message: String,
        val shouldFailover: Boolean = false
    ) : TranscriptEvent
}

data class SessionMeta(
    val id: String,
    val sessionNumber: Int,
    val label: String,
    val filename: String,
    val startedAtMs: Long,
    val updatedAtMs: Long,
    val durationMs: Long,
    val audioMode: AudioSourceMode,
    val segmentCount: Int,
    val previewText: String,
    val summaryMarkdown: String? = null,
    val speakerNames: Map<String, String> = emptyMap()
) {
    fun matchesLibraryQuery(query: String): Boolean {
        val term = query.trim()
        return term.isEmpty() || label.contains(term, ignoreCase = true) ||
            previewText.contains(term, ignoreCase = true) ||
            summaryMarkdown.orEmpty().contains(term, ignoreCase = true) ||
            speakerNames.values.any { it.contains(term, ignoreCase = true) }
    }

    fun resolveSpeakerLabel(speakerId: String?): String? =
        speakerId?.let { speakerNames[it]?.takeIf(String::isNotBlank) ?: "Speaker $it" }
}

data class SessionRecord(
    val meta: SessionMeta,
    val segments: List<TranscriptSegment>
)

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val preferBuiltInMic: Boolean = true,
    val enginePreference: EnginePreference = EnginePreference.GEMINI_PRIMARY,
    val rawVerbatimMode: Boolean = true,
    val geminiBilingualLock: Boolean = true,
    val captionBgAlphaPercent: Int = 84,
    val clickThroughLocked: Boolean = false,
    val floatingCaptionsEnabled: Boolean = false,
    val hasGeminiKey: Boolean = false,
    val hasDeepgramKey: Boolean = false,
    val hasSonioxKey: Boolean = false,
    val keystoreInvalidated: Boolean = false
)

data class LiveRuntimeState(
    val connectionState: ConnectionState = ConnectionState.IDLE,
    val statusMessage: String = "Ready",
    val activeEngineLabel: String = "Gemini Live",
    val audioMode: AudioSourceMode = AudioSourceMode.MIC,
    val audioLevel: Float = 0f,
    val elapsedMs: Long = 0L,
    val segments: List<TranscriptSegment> = emptyList(),
    val interimText: String = "",
    val interimSpeakerId: String? = null,
    val activeSessionLabel: String? = null,
    val warningBanner: String? = null,
    val floatingOverlayActive: Boolean = false,
    val clickThroughLocked: Boolean = false,
    val speakerNames: Map<String, String> = emptyMap()
) {
    fun resolveSpeakerLabel(speakerId: String?): String? =
        speakerId?.let { speakerNames[it]?.takeIf(String::isNotBlank) ?: "Speaker $it" }
}
