package com.livebilingual.app.transcription

import android.util.Base64
import com.livebilingual.app.core.PcmRingBuffer
import com.livebilingual.app.core.SecretScrubber
import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.TranscriptEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class GeminiTranscribeLiveAdapter(
    private val apiKey: String,
    private val hasBackupEngine: Boolean = false,
    private val rawVerbatimMode: Boolean = true,
    private val geminiBilingualLock: Boolean = true,
    private val client: OkHttpClient = defaultHttpClient()
) : LiveTranscriptionClient {

    override val engineName: String = "Gemini Live"

    private val ringBuffer = PcmRingBuffer(PcmRingBuffer.DEFAULT_CAPACITY_BYTES)

    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = channelFlow {
        val activeSocket = AtomicReference<WebSocket?>(null)
        val setupReady = AtomicBoolean(false)
        val plannedRotation = AtomicBoolean(false)
        val pendingReplay = AtomicBoolean(false)
        val resumptionHandle = AtomicReference<String?>(null)
        val finishTurnAckRef = AtomicReference<CompletableDeferred<Unit>?>(null)

        var lastFinalText: String? = null
        var lastFinalAtMs = 0L
        var consecutiveErrors = 0
        val stoppedByCollector = AtomicBoolean(false)
        val socketLoopJobRef = AtomicReference<kotlinx.coroutines.Job?>(null)

        val audioJob = launch(Dispatchers.IO) {
            pcm16kMonoChunks.collect { chunk ->
                if (chunk.isEmpty()) return@collect
                ringBuffer.push(chunk)
                val ws = activeSocket.get()
                if (ws != null && setupReady.get()) {
                    sendAudioFrame(ws, chunk)
                }
            }
            stoppedByCollector.set(true)
            val ws = activeSocket.get()
            if (ws != null && setupReady.get()) {
                val ack = CompletableDeferred<Unit>()
                finishTurnAckRef.set(ack)
                ws.send("""{"realtimeInput":{"audioStreamEnd":true}}""")
                withTimeoutOrNull(1_200L) { ack.await() }
                activeSocket.getAndSet(null)?.close(1000, "Capture ended")
            } else {
                activeSocket.getAndSet(null)?.cancel()
                socketLoopJobRef.get()?.cancel()
            }
        }

        val socketLoopJob = launch(Dispatchers.IO) {
            try {
            var attempt = 0
            while (isActive && !stoppedByCollector.get()) {
                attempt++
                val isReconnect = attempt > 1
                trySend(
                    TranscriptEvent.Status(
                        state = if (isReconnect) ConnectionState.RECONNECTING else ConnectionState.CONNECTING,
                        message = if (isReconnect) "Reconnecting Gemini Live…" else "Connecting Gemini Live…",
                        activeEngine = engineName
                    )
                )

                val socketClosed = CompletableDeferred<Int>()
                val useHandle = resumptionHandle.get()
                setupReady.set(false)

                val url =
                    "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
                val request = Request.Builder().url(url).build()

                val ws = client.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(
                            WsParsers.buildGeminiSetupJson(
                                resumptionHandle = useHandle,
                                geminiBilingualLock = geminiBilingualLock,
                                rawVerbatimMode = rawVerbatimMode
                            )
                        )
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleServerMessage(webSocket, text)
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        handleServerMessage(webSocket, bytes.utf8())
                    }

                    private fun handleServerMessage(webSocket: WebSocket, text: String) {
                        val frames = WsParsers.parseGeminiFrame(text)
                        for (frame in frames) {
                            when (frame) {
                                GeminiServerFrame.SetupComplete -> {
                                    consecutiveErrors = 0
                                    setupReady.set(true)
                                    trySend(
                                        TranscriptEvent.Status(
                                            state = ConnectionState.LISTENING,
                                            message = "Listening",
                                            activeEngine = engineName
                                        )
                                    )
                                    if (pendingReplay.getAndSet(false)) {
                                        val replayChunks = ringBuffer.drainChunks(PcmRingBuffer.CHUNK_100MS_BYTES)
                                        for (chunk in replayChunks) {
                                            sendAudioFrame(webSocket, chunk)
                                        }
                                    }
                                }

                                is GeminiServerFrame.Interim -> {
                                    trySend(TranscriptEvent.Partial(frame.text))
                                }

                                is GeminiServerFrame.Final -> {
                                    val now = System.currentTimeMillis()
                                    if (WsParsers.shouldAcceptFinal(frame.text, lastFinalText, now - lastFinalAtMs)) {
                                        lastFinalText = frame.text
                                        lastFinalAtMs = now
                                        ringBuffer.clear()
                                        trySend(TranscriptEvent.Final(frame.text))
                                    }
                                }

                                is GeminiServerFrame.TurnBoundary -> {
                                    trySend(TranscriptEvent.FlushInterim)
                                    finishTurnAckRef.get()?.complete(Unit)
                                }

                                is GeminiServerFrame.SessionResumption -> {
                                    if (frame.resumable) {
                                        resumptionHandle.set(frame.newHandle)
                                    }
                                }

                                is GeminiServerFrame.GoAway -> {
                                    plannedRotation.set(true)
                                    pendingReplay.set(false)
                                    trySend(TranscriptEvent.FlushInterim)
                                    trySend(
                                        TranscriptEvent.Status(
                                            state = ConnectionState.RECONNECTING,
                                            message = "Refreshing live stream cleanly…",
                                            activeEngine = engineName
                                        )
                                    )
                                    webSocket.close(1000, "Rotating on goAway")
                                }

                                GeminiServerFrame.Ignored -> Unit
                            }
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        setupReady.set(false)
                        trySend(TranscriptEvent.FlushInterim)
                        finishTurnAckRef.get()?.complete(Unit)
                        if (code == 1007 || code == 1008 || code == 1009) {
                            // Server closed due to non-speech/singing/policy/payload frame:
                            // do NOT replay the same audio buffer or stale resumption handle.
                            resumptionHandle.set(null)
                            ringBuffer.clear()
                        } else if (useHandle != null && code != 1000) {
                            resumptionHandle.set(null)
                        }
                        socketClosed.complete(code)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        setupReady.set(false)
                        trySend(TranscriptEvent.FlushInterim)
                        val httpCode = response?.code ?: 0
                        val safeMsg = SecretScrubber.scrub(t.message ?: "Gemini WebSocket error")
                        if (useHandle != null) {
                            resumptionHandle.set(null)
                        }
                        consecutiveErrors++
                        val isAuthError = httpCode == 401 || httpCode == 403
                        val isRateLimited = httpCode == 429
                        if (isAuthError) {
                            trySend(
                                TranscriptEvent.Error(
                                    message = "Gemini API key was rejected ($httpCode).",
                                    shouldFailover = hasBackupEngine
                                )
                            )
                            socketClosed.complete(4401)
                        } else if (hasBackupEngine && (isRateLimited || consecutiveErrors >= 3)) {
                            trySend(
                                TranscriptEvent.Error(
                                    message = if (isRateLimited) {
                                        "Gemini rate limit reached (429)."
                                    } else {
                                        safeMsg
                                    },
                                    shouldFailover = true
                                )
                            )
                            socketClosed.complete(4429)
                        } else {
                            // Keep the user's session alive with automatic recovery instead of terminating
                            trySend(
                                TranscriptEvent.Status(
                                    state = ConnectionState.RECONNECTING,
                                    message = if (isRateLimited) {
                                        "Rate limit hit — retrying shortly…"
                                    } else {
                                        "Reconnecting live stream…"
                                    },
                                    activeEngine = engineName
                                )
                            )
                            socketClosed.complete(if (isRateLimited) 44290 else 1006)
                        }
                    }
                })

                activeSocket.set(ws)
                val closeCode = socketClosed.await()
                activeSocket.compareAndSet(ws, null)
                setupReady.set(false)

                if (stoppedByCollector.get() || !isActive || closeCode == 4401 || closeCode == 4429) {
                    break
                }

                if (plannedRotation.getAndSet(false)) {
                    pendingReplay.set(false)
                    delay(150L)
                } else if (closeCode == 1007 || closeCode == 1008 || closeCode == 1009) {
                    // Clean recovery after singing/noise/policy reset without replaying the offending audio
                    pendingReplay.set(false)
                    resumptionHandle.set(null)
                    ringBuffer.clear()
                    trySend(
                        TranscriptEvent.Status(
                            state = ConnectionState.RECONNECTING,
                            message = "Continuing session…",
                            activeEngine = engineName
                        )
                    )
                    delay(350L)
                } else {
                    pendingReplay.set(closeCode != 44290)
                    val backoffMs = if (closeCode == 44290) {
                        minOf(10_000L, 2_000L * consecutiveErrors.coerceAtLeast(1))
                    } else {
                        minOf(5_000L, 400L * consecutiveErrors.coerceAtLeast(1))
                    }
                    delay(backoffMs)
                }
            }
            } finally {
                if (stoppedByCollector.get()) {
                    withTimeoutOrNull(1_500L) { audioJob.join() }
                }
                close()
            }
        }
        socketLoopJobRef.set(socketLoopJob)

        awaitClose {
            stoppedByCollector.set(true)
            audioJob.cancel()
            socketLoopJob.cancel()
            activeSocket.getAndSet(null)?.close(1000, "Stopped")
            ringBuffer.clear()
        }
    }

    private fun sendAudioFrame(webSocket: WebSocket, pcmBytes: ByteArray) {
        val b64 = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
        val payload =
            """{"realtimeInput":{"audio":{"mimeType":"audio/pcm;rate=16000","data":"$b64"}}}"""
        webSocket.send(payload)
    }

    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }
}
