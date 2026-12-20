package com.livebilingual.app.transcription

import com.livebilingual.app.model.TranscriptEvent
import kotlinx.coroutines.flow.Flow

interface LiveTranscriptionClient {
    val engineName: String
    fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent>
}
