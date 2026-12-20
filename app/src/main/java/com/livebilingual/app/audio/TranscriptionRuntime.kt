package com.livebilingual.app.audio

import com.livebilingual.app.model.AudioSourceMode
import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.LiveRuntimeState
import com.livebilingual.app.model.TranscriptSegment
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object TranscriptionRuntime {
    private val _state = MutableStateFlow(LiveRuntimeState())
    val state: StateFlow<LiveRuntimeState> = _state.asStateFlow()

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    fun update(transform: (LiveRuntimeState) -> LiveRuntimeState) {
        _state.update(transform)
    }

    fun postMessage(message: String) {
        _snackbarMessages.tryEmit(message)
    }

    fun resetForNewRun(mode: AudioSourceMode, engineLabel: String) {
        _state.update {
            it.copy(
                connectionState = ConnectionState.CONNECTING,
                statusMessage = "Starting…",
                activeEngineLabel = engineLabel,
                audioMode = mode,
                audioLevel = 0f,
                elapsedMs = 0L,
                segments = emptyList(),
                interimText = "",
                interimSpeakerId = null,
                activeSessionLabel = null,
                warningBanner = null,
                speakerNames = emptyMap()
            )
        }
    }

    fun appendSegment(segment: TranscriptSegment, sessionLabel: String) {
        _state.update { current ->
            current.copy(
                segments = current.segments + segment,
                interimText = "",
                interimSpeakerId = null,
                activeSessionLabel = sessionLabel
            )
        }
    }

    fun renameSpeaker(speakerId: String, newName: String) {
        val name = newName.trim()
        _state.update { current ->
            val updated = current.speakerNames.toMutableMap()
            if (name.isEmpty()) updated.remove(speakerId) else updated[speakerId] = name
            current.copy(speakerNames = updated)
        }
    }
}
