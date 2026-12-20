package com.livebilingual.app.transcription

import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.EnginePreference
import com.livebilingual.app.model.TranscriptEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

class FailoverTranscriptionClient(
    private val preference: EnginePreference,
    private val geminiApiKey: String?,
    private val deepgramApiKey: String?
) : LiveTranscriptionClient {

    override val engineName: String
        get() = when {
            preference == EnginePreference.DEEPGRAM_NOVA3 && !deepgramApiKey.isNullOrBlank() -> "Deepgram Nova-3"
            !geminiApiKey.isNullOrBlank() -> "Gemini Live"
            !deepgramApiKey.isNullOrBlank() -> "Deepgram Nova-3"
            else -> "Not Configured"
        }

    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = channelFlow {
        val useDeepgramFirst =
            (preference == EnginePreference.DEEPGRAM_NOVA3 && !deepgramApiKey.isNullOrBlank()) ||
                geminiApiKey.isNullOrBlank()

        if (useDeepgramFirst) {
            val dgKey = deepgramApiKey
            if (dgKey.isNullOrBlank()) {
                trySend(TranscriptEvent.Error("No API key saved. Add a Gemini or Deepgram key in Settings."))
                return@channelFlow
            }
            DeepgramNova3LiveAdapter(dgKey).stream(pcm16kMonoChunks).collect { trySend(it) }
            return@channelFlow
        }

        var triggerFailover = false
        val primaryAdapter = GeminiTranscribeLiveAdapter(
            apiKey = geminiApiKey!!,
            hasBackupEngine = !deepgramApiKey.isNullOrBlank()
        )
        val job = launch {
            primaryAdapter.stream(pcm16kMonoChunks)
                .takeWhile { event ->
                    if (event is TranscriptEvent.Error && event.shouldFailover && !deepgramApiKey.isNullOrBlank()) {
                        triggerFailover = true
                        trySend(
                            TranscriptEvent.Status(
                                state = ConnectionState.RECONNECTING,
                                message = "Gemini error — switching automatically to Deepgram Nova-3…",
                                activeEngine = "Deepgram Nova-3"
                            )
                        )
                        false
                    } else {
                        trySend(event)
                        true
                    }
                }
                .collect {}
        }
        job.join()

        if (triggerFailover && !deepgramApiKey.isNullOrBlank()) {
            DeepgramNova3LiveAdapter(deepgramApiKey).stream(pcm16kMonoChunks).collect { trySend(it) }
        }
    }
}
