package com.livebilingual.app.transcription

import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.EnginePreference
import com.livebilingual.app.model.TranscriptEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

class FailoverTranscriptionClient(
    private val preference: EnginePreference,
    private val geminiApiKey: String?,
    private val deepgramApiKey: String?,
    private val sonioxApiKey: String? = null,
    private val rawVerbatimMode: Boolean = true,
    private val geminiBilingualLock: Boolean = true
) : LiveTranscriptionClient {

    private fun configuredEngines(): List<EnginePreference> {
        val available = buildSet {
            if (!geminiApiKey.isNullOrBlank()) add(EnginePreference.GEMINI_PRIMARY)
            if (!sonioxApiKey.isNullOrBlank()) add(EnginePreference.SONIOX_LIVE)
            if (!deepgramApiKey.isNullOrBlank()) add(EnginePreference.DEEPGRAM_NOVA3)
        }
        val order = listOf(preference) + listOf(
            EnginePreference.SONIOX_LIVE,
            EnginePreference.GEMINI_PRIMARY,
            EnginePreference.DEEPGRAM_NOVA3
        ).filter { it != preference }
        return order.distinct().filter { it in available }
    }

    override val engineName: String
        get() = when (configuredEngines().firstOrNull()) {
            EnginePreference.GEMINI_PRIMARY -> "Gemini Live"
            EnginePreference.SONIOX_LIVE -> "Soniox Live"
            EnginePreference.DEEPGRAM_NOVA3 -> "Deepgram Nova-3"
            null -> "Not Configured"
        }

    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = channelFlow {
        val engines = configuredEngines()
        if (engines.isEmpty()) {
            trySend(TranscriptEvent.Error("No API key saved. Add a Gemini, Soniox, or Deepgram key in Settings."))
            return@channelFlow
        }

        val audioChunks = MutableSharedFlow<ByteArray>(
            replay = 1,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val audioJob = launch { pcm16kMonoChunks.collect { audioChunks.emit(it) } }
        try {
            for ((index, engine) in engines.withIndex()) {
                var shouldSwitch = false
                val client = createAdapter(engine, index < engines.lastIndex)
                try {
                    client.stream(audioChunks).takeWhile { event ->
                        if (event is TranscriptEvent.Error) {
                            if (event.shouldFailover && index < engines.lastIndex) {
                                shouldSwitch = true
                                trySend(TranscriptEvent.FlushInterim)
                                val next = createAdapter(engines[index + 1], index + 1 < engines.lastIndex).engineName
                                trySend(
                                    TranscriptEvent.Status(
                                        ConnectionState.RECONNECTING,
                                        "Switching to $next…",
                                        next
                                    )
                                )
                            } else {
                                trySend(event)
                            }
                            false
                        } else {
                            trySend(event)
                            true
                        }
                    }.collect {}
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                }
                if (!shouldSwitch) break
            }
        } finally {
            audioJob.cancel()
        }
    }

    private fun createAdapter(engine: EnginePreference, hasBackup: Boolean): LiveTranscriptionClient =
        when (engine) {
            EnginePreference.GEMINI_PRIMARY -> GeminiTranscribeLiveAdapter(
                apiKey = requireNotNull(geminiApiKey),
                hasBackupEngine = hasBackup,
                rawVerbatimMode = rawVerbatimMode,
                geminiBilingualLock = geminiBilingualLock
            )
            EnginePreference.SONIOX_LIVE ->
                SonioxLiveAdapter(requireNotNull(sonioxApiKey), hasBackupEngine = hasBackup)
            EnginePreference.DEEPGRAM_NOVA3 ->
                DeepgramNova3LiveAdapter(
                    requireNotNull(deepgramApiKey),
                    rawVerbatimMode = rawVerbatimMode,
                    hasBackupEngine = hasBackup
                )
        }
}
