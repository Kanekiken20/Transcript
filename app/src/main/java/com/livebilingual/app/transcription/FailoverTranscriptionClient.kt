package com.livebilingual.app.transcription

import android.content.Context
import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.EnginePreference
import com.livebilingual.app.model.SonioxRegion
import com.livebilingual.app.model.TinyAsrLanguage
import com.livebilingual.app.model.TranscriptEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch

class FailoverTranscriptionClient(
    private val preference: EnginePreference,
    private val geminiApiKey: String?,
    private val deepgramApiKey: String?,
    private val sonioxApiKey: String? = null,
    private val rawVerbatimMode: Boolean = true,
    private val geminiBilingualLock: Boolean = true,
    private val sonioxRegion: SonioxRegion = SonioxRegion.AUTO,
    private val tinyAsrLanguage: TinyAsrLanguage = TinyAsrLanguage.AUTO,
    private val context: Context? = null,
    private val initialTinyAsrLanguageProvider: suspend () -> String? = { null },
    private val onTinyAsrConfidentLanguage: suspend (String) -> Unit = {},
    private val onSonioxRegionResolved: suspend (SonioxRegion) -> Unit = {},
    private val adapterFactory: ((EnginePreference, Boolean) -> LiveTranscriptionClient)? = null
) : LiveTranscriptionClient {

    private sealed interface StreamPacket {
        data class Audio(val pcm: ByteArray) : StreamPacket
        data object EndOfStream : StreamPacket
    }

    internal fun configuredEngines(): List<EnginePreference> {
        val localAvailable = context != null || adapterFactory != null
        // Strict privacy guarantee: when the user explicitly selects TinyASR Local,
        // never silently fail over to any cloud provider.
        if (preference == EnginePreference.TINYASR_LOCAL) {
            return if (localAvailable) listOf(EnginePreference.TINYASR_LOCAL) else emptyList()
        }
        val available = buildSet {
            if (!geminiApiKey.isNullOrBlank()) add(EnginePreference.GEMINI_PRIMARY)
            if (!sonioxApiKey.isNullOrBlank()) add(EnginePreference.SONIOX_LIVE)
            if (!deepgramApiKey.isNullOrBlank()) add(EnginePreference.DEEPGRAM_NOVA3)
            if (localAvailable) add(EnginePreference.TINYASR_LOCAL)
        }
        val order = listOf(preference) + listOf(
            EnginePreference.SONIOX_LIVE,
            EnginePreference.GEMINI_PRIMARY,
            EnginePreference.DEEPGRAM_NOVA3,
            EnginePreference.TINYASR_LOCAL
        ).filter { it != preference }
        return order.distinct().filter { it in available }
    }

    override val engineName: String
        get() = when (configuredEngines().firstOrNull()) {
            EnginePreference.GEMINI_PRIMARY -> "Gemini Live"
            EnginePreference.SONIOX_LIVE -> "Soniox Live"
            EnginePreference.DEEPGRAM_NOVA3 -> "Deepgram Nova-3"
            EnginePreference.TINYASR_LOCAL -> "TinyASR Local"
            null -> "Not Configured"
        }

    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = channelFlow {
        val engines = configuredEngines()
        if (engines.isEmpty()) {
            trySend(
                TranscriptEvent.Error(
                    "No transcription engine available. Select TinyASR Local or add an API key in Settings."
                )
            )
            return@channelFlow
        }

        val audioPackets = MutableSharedFlow<StreamPacket>(
            replay = 1,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val audioJob = launch {
            try {
                pcm16kMonoChunks.collect { chunk ->
                    if (chunk.isNotEmpty()) {
                        audioPackets.emit(StreamPacket.Audio(chunk))
                    }
                }
            } finally {
                // Always propagate clean end-of-stream so the active engine can flush final words.
                audioPackets.emit(StreamPacket.EndOfStream)
            }
        }

        try {
            for ((index, engine) in engines.withIndex()) {
                var shouldSwitch = false
                val client = createAdapter(engine, index < engines.lastIndex)
                val enginePcmFlow: Flow<ByteArray> = audioPackets.transformWhile { packet ->
                    when (packet) {
                        is StreamPacket.Audio -> {
                            emit(packet.pcm)
                            true
                        }
                        StreamPacket.EndOfStream -> false
                    }
                }
                try {
                    client.stream(enginePcmFlow).takeWhile { event ->
                        if (event is TranscriptEvent.Error) {
                            if (event.shouldFailover && index < engines.lastIndex) {
                                shouldSwitch = true
                                trySend(TranscriptEvent.FlushInterim)
                                val nextEngine = engines[index + 1]
                                val nextLabel = labelFor(nextEngine)
                                trySend(
                                    TranscriptEvent.Status(
                                        ConnectionState.RECONNECTING,
                                        "${event.message} Switching to $nextLabel…",
                                        nextLabel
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
                } catch (cancelled: CancellationException) {
                    throw cancelled
                }
                if (!shouldSwitch) break
            }
        } finally {
            audioJob.cancel()
        }
    }

    private fun labelFor(engine: EnginePreference): String = when (engine) {
        EnginePreference.GEMINI_PRIMARY -> "Gemini Live"
        EnginePreference.SONIOX_LIVE -> "Soniox Live"
        EnginePreference.DEEPGRAM_NOVA3 -> "Deepgram Nova-3"
        EnginePreference.TINYASR_LOCAL -> "TinyASR Local"
    }

    private fun createAdapter(engine: EnginePreference, hasBackup: Boolean): LiveTranscriptionClient {
        adapterFactory?.let { return it(engine, hasBackup) }
        return when (engine) {
            EnginePreference.GEMINI_PRIMARY -> GeminiTranscribeLiveAdapter(
                apiKey = requireNotNull(geminiApiKey),
                hasBackupEngine = hasBackup,
                rawVerbatimMode = rawVerbatimMode,
                geminiBilingualLock = geminiBilingualLock
            )
            EnginePreference.SONIOX_LIVE -> SonioxLiveAdapter(
                rawApiKey = requireNotNull(sonioxApiKey),
                hasBackupEngine = hasBackup,
                region = sonioxRegion,
                onRegionResolved = onSonioxRegionResolved
            )
            EnginePreference.DEEPGRAM_NOVA3 -> DeepgramNova3LiveAdapter(
                apiKey = requireNotNull(deepgramApiKey),
                rawVerbatimMode = rawVerbatimMode,
                hasBackupEngine = hasBackup
            )
            EnginePreference.TINYASR_LOCAL -> TinyAsrLiveAdapter(
                context = requireNotNull(context) { "Android Context is required for TinyASR Local." },
                language = tinyAsrLanguage,
                hasBackupEngine = hasBackup,
                initialAutoLanguageProvider = initialTinyAsrLanguageProvider,
                onConfidentLanguage = onTinyAsrConfidentLanguage
            )
        }
    }
}
