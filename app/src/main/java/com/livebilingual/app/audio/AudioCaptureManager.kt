package com.livebilingual.app.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.PowerManager
import com.livebilingual.app.model.AudioSourceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class AudioCaptureManager(private val context: Context) {

    @SuppressLint("MissingPermission")
    fun capturePcmStream(
        mode: AudioSourceMode,
        preferBuiltInMic: Boolean,
        mediaProjection: MediaProjection?,
        stopRequested: AtomicBoolean = AtomicBoolean(false),
        onAudioLevel: (Float) -> Unit,
        onWarning: (String?) -> Unit
    ): Flow<ByteArray> = flow {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_100MS_BYTES * 4)

        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        val record = if (mode == AudioSourceMode.DEVICE_AUDIO) {
            val proj = requireNotNull(mediaProjection) {
                "MediaProjection is required for Device Audio capture."
            }
            val playbackConfig = AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            AudioRecord.Builder()
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(minBuf)
                .setAudioPlaybackCaptureConfig(playbackConfig)
                .build()
        } else {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(minBuf)
                .build()
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord failed to initialize for mode $mode.")
        }

        if (mode == AudioSourceMode.MIC && preferBuiltInMic) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val builtInMic = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (builtInMic != null) {
                record.setPreferredDevice(builtInMic)
            }
        }

        val callbackExecutor = Executors.newSingleThreadExecutor()
        var micSilencedWarningRaised = false
        val recordingCallback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == record.audioSessionId }
                if (mine != null && mine.isClientSilenced) {
                    micSilencedWarningRaised = true
                    onWarning("Microphone is silenced by another app or call.")
                } else if (micSilencedWarningRaised) {
                    micSilencedWarningRaised = false
                    onWarning(null)
                }
            }
        }
        if (mode == AudioSourceMode.MIC) {
            record.registerAudioRecordingCallback(callbackExecutor, recordingCallback)
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LiveBilingual::AudioCapture").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
        var lastWakeRenewAt = System.currentTimeMillis()
        var consecutiveZeroMs = 0L
        var blockedWarningRaised = false

        val chunkBuffer = ByteArray(CHUNK_100MS_BYTES)

        try {
            record.startRecording()
            while (currentCoroutineContext().isActive && !stopRequested.get()) {
                val now = System.currentTimeMillis()
                if (now - lastWakeRenewAt >= WAKE_LOCK_RENEW_INTERVAL_MS) {
                    wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
                    lastWakeRenewAt = now
                }

                var filled = 0
                while (filled < CHUNK_100MS_BYTES && currentCoroutineContext().isActive && !stopRequested.get()) {
                    val read = record.read(chunkBuffer, filled, CHUNK_100MS_BYTES - filled)
                    if (read <= 0) {
                        if (read < 0) {
                            throw IllegalStateException("AudioRecord read error: $read")
                        }
                        break
                    }
                    filled += read
                }

                // Emit complete 100ms chunks, or any partial tail on graceful stop (even byte count for PCM16)
                val usableBytes = filled and 1.inv()
                if (usableBytes > 0 && (filled == CHUNK_100MS_BYTES || stopRequested.get())) {
                    val payload = if (usableBytes == CHUNK_100MS_BYTES) {
                        chunkBuffer.copyOf()
                    } else {
                        chunkBuffer.copyOf(usableBytes)
                    }
                    val level = computeRmsLevelPcm16Le(payload)
                    onAudioLevel(level)

                    if (isAllZeroPcm(payload)) {
                        consecutiveZeroMs += 100L
                        if (consecutiveZeroMs >= BLOCKED_ZERO_THRESHOLD_MS && !blockedWarningRaised) {
                            blockedWarningRaised = true
                            onWarning(
                                if (mode == AudioSourceMode.DEVICE_AUDIO) {
                                    "Zero audio received for >3s — the playing app blocks internal audio capture or is muted."
                                } else {
                                    "Microphone receiving pure silence — another app may have silenced the mic."
                                }
                            )
                        }
                    } else {
                        consecutiveZeroMs = 0L
                        if (blockedWarningRaised) {
                            blockedWarningRaised = false
                            onWarning(null)
                        }
                    }

                    emit(payload)
                }
            }
        } finally {
            if (mode == AudioSourceMode.MIC) {
                runCatching { record.unregisterAudioRecordingCallback(recordingCallback) }
            }
            callbackExecutor.shutdownNow()
            runCatching { record.stop() }
            runCatching { record.release() }
            if (wakeLock.isHeld) {
                runCatching { wakeLock.release() }
            }
            onAudioLevel(0f)
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val CHUNK_100MS_BYTES = 3_200
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L
        private const val WAKE_LOCK_RENEW_INTERVAL_MS = 5 * 60_000L
        private const val BLOCKED_ZERO_THRESHOLD_MS = 3_200L

        fun isAllZeroPcm(bytes: ByteArray): Boolean {
            for (b in bytes) {
                if (b.toInt() != 0) return false
            }
            return true
        }

        fun computeRmsLevelPcm16Le(bytes: ByteArray): Float {
            if (bytes.size < 2) return 0f
            var sumSq = 0.0
            val sampleCount = bytes.size / 2
            var i = 0
            while (i + 1 < bytes.size) {
                val lo = bytes[i].toInt() and 0xFF
                val hi = bytes[i + 1].toInt()
                val sample = (hi shl 8) or lo
                val norm = sample / 32768.0
                sumSq += norm * norm
                i += 2
            }
            val rms = sqrt(sumSq / sampleCount)
            return (rms * 3.2).toFloat().coerceIn(0f, 1f)
        }
    }
}
