package com.livebilingual.app.transcription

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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class DeepgramNova3LiveAdapter(
    private val apiKey: String,
    private val rawVerbatimMode: Boolean = true,
    private val hasBackupEngine: Boolean = false,
    private val client: OkHttpClient = defaultHttpClient()
) : LiveTranscriptionClient {

    override val engineName: String = "Deepgram Nova-3"

    private val ringBuffer = PcmRingBuffer(PcmRingBuffer.DEFAULT_CAPACITY_BYTES)

    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = channelFlow {
        val activeSocket = AtomicReference<WebSocket?>(null)
        val socketOpen = AtomicBoolean(false)
        val pendingReplay = AtomicBoolean(false)
        val lastAudioSentAt = AtomicLong(System.currentTimeMillis())
        val accumulator = DeepgramSentenceAccumulator()

        var lastFinalText: String? = null
        var lastFinalAtMs = 0L
        var consecutiveErrors = 0
        var stoppedByCollector = false

        val audioJob = launch(Dispatchers.IO) {
            pcm16kMonoChunks.collect { chunk ->
                if (chunk.isEmpty()) return@collect
                ringBuffer.push(chunk)
                val ws = activeSocket.get()
                if (ws != null && socketOpen.get()) {
                    ws.send(chunk.toByteString())
                    lastAudioSentAt.set(System.currentTimeMillis())
                }
            }
            stoppedByCollector = true
            accumulator.flushPendingEvent()?.let { trySend(it) }
            activeSocket.getAndSet(null)?.close(1000, "Capture ended")
        }

        val keepAliveJob = launch(Dispatchers.IO) {
            while (isActive && !stoppedByCollector) {
                delay(5_000L)
                val ws = activeSocket.get()
                if (ws != null && socketOpen.get() && (System.currentTimeMillis() - lastAudioSentAt.get()) >= 4_500L) {
                    ws.send("""{"type":"KeepAlive"}""")
                }
            }
        }

        val socketLoopJob = launch(Dispatchers.IO) {
            var attempt = 0
            while (isActive && !stoppedByCollector) {
                attempt++
                val isReconnect = attempt > 1
                trySend(
                    TranscriptEvent.Status(
                        state = if (isReconnect) ConnectionState.RECONNECTING else ConnectionState.CONNECTING,
                        message = if (isReconnect) "Reconnecting Deepgram Nova-3…" else "Connecting Deepgram Nova-3…",
                        activeEngine = engineName
                    )
                )

                val socketClosed = CompletableDeferred<Int>()
                socketOpen.set(false)

                val request = Request.Builder()
                    .url(buildWsUrl(rawVerbatimMode))
                    .header("Authorization", "Token $apiKey")
                    .build()

                val ws = client.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        consecutiveErrors = 0
                        socketOpen.set(true)
                        lastAudioSentAt.set(System.currentTimeMillis())
                        trySend(
                            TranscriptEvent.Status(
                                state = ConnectionState.LISTENING,
                                message = "Listening",
                                activeEngine = engineName
                            )
                        )
                        if (pendingReplay.getAndSet(false)) {
                            val chunks = ringBuffer.drainChunks(PcmRingBuffer.CHUNK_100MS_BYTES)
                            for (chunk in chunks) {
                                webSocket.send(chunk.toByteString())
                            }
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleServerMessage(text)
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        handleServerMessage(bytes.utf8())
                    }

                    private fun handleServerMessage(text: String) {
                        val parsed = WsParsers.parseDeepgramFrame(text) ?: return
                        accumulator.consume(parsed).forEach { event ->
                            if (event is TranscriptEvent.Final) {
                                val now = System.currentTimeMillis()
                                if (WsParsers.shouldAcceptFinal(event.text, lastFinalText, now - lastFinalAtMs)) {
                                    lastFinalText = event.text
                                    lastFinalAtMs = now
                                    ringBuffer.clear()
                                    trySend(event)
                                }
                            } else {
                                trySend(event)
                            }
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        socketOpen.set(false)
                        accumulator.flushPendingEvent()?.let { trySend(it) }
                        trySend(TranscriptEvent.FlushInterim)
                        socketClosed.complete(code)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        socketOpen.set(false)
                        accumulator.flushPendingEvent()?.let { trySend(it) }
                        trySend(TranscriptEvent.FlushInterim)
                        consecutiveErrors++
                        val httpCode = response?.code ?: 0
                        val safeMsg = SecretScrubber.scrub(t.message ?: "Deepgram WebSocket error")
                        val authRejected = httpCode == 401 || httpCode == 403
                        val quotaLimited = httpCode == 402 || httpCode == 429
                        if (authRejected || (hasBackupEngine && (quotaLimited || consecutiveErrors >= 3))) {
                            trySend(
                                TranscriptEvent.Error(
                                    message = if (authRejected) {
                                        "Deepgram API key was rejected ($httpCode)."
                                    } else {
                                        safeMsg
                                    },
                                    shouldFailover = hasBackupEngine
                                )
                            )
                            socketClosed.complete(4401)
                        } else {
                            trySend(
                                TranscriptEvent.Status(
                                    ConnectionState.RECONNECTING,
                                    if (quotaLimited) "Deepgram quota reached — retrying shortly…" else "Reconnecting Deepgram…",
                                    engineName
                                )
                            )
                            socketClosed.complete(if (quotaLimited) 4429 else 1006)
                        }
                    }
                })

                activeSocket.set(ws)
                val code = socketClosed.await()
                activeSocket.compareAndSet(ws, null)
                socketOpen.set(false)

                if (stoppedByCollector || !isActive || code == 4401) {
                    break
                }

                pendingReplay.set(true)
                delay(
                    if (code == 4429) minOf(10_000L, 2_000L * consecutiveErrors.coerceAtLeast(1))
                    else minOf(5_000L, 400L * consecutiveErrors.coerceAtLeast(1))
                )
            }
        }

        awaitClose {
            stoppedByCollector = true
            audioJob.cancel()
            keepAliveJob.cancel()
            socketLoopJob.cancel()
            activeSocket.getAndSet(null)?.close(1000, "Stopped")
            ringBuffer.clear()
        }
    }

    companion object {
        const val DEEPGRAM_WS_URL =
            "wss://api.deepgram.com/v1/listen?model=nova-3&language=multi&language_hint=en&language_hint=ar&diarize=true&filler_words=true&punctuate=true&smart_format=false&endpointing=150&encoding=linear16&sample_rate=16000&channels=1&interim_results=true"

        fun buildWsUrl(rawVerbatimMode: Boolean): String =
            DEEPGRAM_WS_URL.replace("smart_format=false", "smart_format=${!rawVerbatimMode}")

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }
}
