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

class SonioxLiveAdapter(
    private val apiKey: String,
    private val hasBackupEngine: Boolean = false,
    private val client: OkHttpClient = defaultHttpClient()
) : LiveTranscriptionClient {
    override val engineName: String = "Soniox Live"
    private val ringBuffer = PcmRingBuffer(PcmRingBuffer.DEFAULT_CAPACITY_BYTES)

    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = channelFlow {
        val activeSocket = AtomicReference<WebSocket?>(null)
        val socketOpen = AtomicBoolean(false)
        val pendingReplay = AtomicBoolean(false)
        val lastAudioSentAt = AtomicLong(System.currentTimeMillis())
        val accumulator = SonioxTokenAccumulator()
        var consecutiveErrors = 0
        var stopped = false

        val audioJob = launch(Dispatchers.IO) {
            pcm16kMonoChunks.collect { chunk ->
                if (chunk.isEmpty()) return@collect
                ringBuffer.push(chunk)
                activeSocket.get()?.takeIf { socketOpen.get() }?.let { socket ->
                    socket.send(chunk.toByteString())
                    lastAudioSentAt.set(System.currentTimeMillis())
                }
            }
            stopped = true
            activeSocket.get()?.let { socket ->
                socket.send(ByteString.EMPTY)
                socket.close(1000, "Capture ended")
            }
        }

        val keepAliveJob = launch(Dispatchers.IO) {
            while (isActive && !stopped) {
                delay(15_000L)
                if (System.currentTimeMillis() - lastAudioSentAt.get() >= 12_000L) {
                    activeSocket.get()?.takeIf { socketOpen.get() }?.send("""{"type":"keepalive"}""")
                }
            }
        }

        val socketLoopJob = launch(Dispatchers.IO) {
            while (isActive && !stopped) {
                trySend(
                    TranscriptEvent.Status(
                        if (consecutiveErrors == 0) ConnectionState.CONNECTING else ConnectionState.RECONNECTING,
                        if (consecutiveErrors == 0) "Connecting Soniox Live…" else "Reconnecting Soniox Live…",
                        engineName
                    )
                )
                val closed = CompletableDeferred<Int>()
                socketOpen.set(false)
                val request = Request.Builder()
                    .url(SONIOX_WS_URL)
                    .header("Authorization", "Bearer $apiKey")
                    .build()
                val socket = client.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(WsParsers.buildSonioxConfigJson(apiKey))
                        socketOpen.set(true)
                        consecutiveErrors = 0
                        lastAudioSentAt.set(System.currentTimeMillis())
                        trySend(TranscriptEvent.Status(ConnectionState.LISTENING, "Listening", engineName))
                        if (pendingReplay.getAndSet(false)) {
                            ringBuffer.drainChunks(PcmRingBuffer.CHUNK_100MS_BYTES)
                                .forEach { webSocket.send(it.toByteString()) }
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) = handleMessage(text)
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handleMessage(bytes.utf8())

                    private fun handleMessage(text: String) {
                        val frame = WsParsers.parseSonioxFrame(text) ?: return
                        if (frame.errorCode != null) {
                            val code = frame.errorCode.toIntOrNull()
                            val authenticationError = code == 401 || code == 403
                            val quotaError = code == 402 || code == 429
                            if (authenticationError || (hasBackupEngine && quotaError)) {
                                trySend(
                                    TranscriptEvent.Error(
                                        if (authenticationError) "Soniox API key was rejected ($code)."
                                        else SecretScrubber.scrub(frame.errorMessage ?: "Soniox quota error ($code)."),
                                        shouldFailover = hasBackupEngine
                                    )
                                )
                                closed.complete(4401)
                            } else if (quotaError) {
                                trySend(
                                    TranscriptEvent.Status(
                                        ConnectionState.RECONNECTING,
                                        "Soniox quota reached — retrying shortly…",
                                        engineName
                                    )
                                )
                                closed.complete(4429)
                            } else {
                                trySend(TranscriptEvent.Error(SecretScrubber.scrub(frame.errorMessage ?: "Soniox error.")))
                                closed.complete(4401)
                            }
                            return
                        }
                        accumulator.onFrame(frame).forEach { event ->
                            trySend(event)
                            if (event is TranscriptEvent.Final) ringBuffer.clear()
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        socketOpen.set(false)
                        accumulator.flush().forEach { trySend(it) }
                        trySend(TranscriptEvent.FlushInterim)
                        closed.complete(code)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        socketOpen.set(false)
                        accumulator.flush().forEach { trySend(it) }
                        trySend(TranscriptEvent.FlushInterim)
                        val status = response?.code ?: 0
                        consecutiveErrors++
                        val authenticationError = status == 401 || status == 403
                        val quotaError = status == 402 || status == 429
                        if (authenticationError || (hasBackupEngine && (quotaError || consecutiveErrors >= 3))) {
                            trySend(
                                TranscriptEvent.Error(
                                    if (authenticationError) "Soniox API key was rejected ($status)."
                                    else SecretScrubber.scrub(t.message ?: "Soniox quota error ($status)."),
                                    shouldFailover = hasBackupEngine
                                )
                            )
                            closed.complete(4401)
                        } else {
                            if (quotaError) {
                                trySend(TranscriptEvent.Status(ConnectionState.RECONNECTING, "Soniox quota reached — retrying shortly…", engineName))
                            }
                            closed.complete(if (quotaError) 4429 else 1006)
                        }
                    }
                })
                activeSocket.set(socket)
                val closeCode = closed.await()
                activeSocket.compareAndSet(socket, null)
                socketOpen.set(false)
                if (stopped || !isActive || closeCode == 4401) break
                pendingReplay.set(true)
                delay(
                    if (closeCode == 4429) minOf(10_000L, 2_000L * consecutiveErrors.coerceAtLeast(1))
                    else minOf(5_000L, 400L * consecutiveErrors.coerceAtLeast(1))
                )
            }
        }

        awaitClose {
            stopped = true
            audioJob.cancel()
            keepAliveJob.cancel()
            socketLoopJob.cancel()
            activeSocket.getAndSet(null)?.let { socket ->
                socket.send(ByteString.EMPTY)
                socket.close(1000, "Stopped")
            }
            ringBuffer.clear()
        }
    }

    companion object {
        const val SONIOX_WS_URL = "wss://stt-rt.soniox.com/transcribe-websocket"

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }
}
