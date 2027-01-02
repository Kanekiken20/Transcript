package com.livebilingual.app.transcription

import com.livebilingual.app.core.PcmRingBuffer
import com.livebilingual.app.core.SecretScrubber
import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.SonioxRegion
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
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class SonioxLiveAdapter(
    rawApiKey: String,
    private val hasBackupEngine: Boolean = false,
    private val region: SonioxRegion = SonioxRegion.AUTO,
    private val onRegionResolved: suspend (SonioxRegion) -> Unit = {},
    private val client: OkHttpClient = defaultHttpClient()
) : LiveTranscriptionClient {

    private val apiKey: String = WsParsers.normalizeSonioxApiKey(rawApiKey)
    override val engineName: String = "Soniox Live"
    private val ringBuffer = PcmRingBuffer(PcmRingBuffer.DEFAULT_CAPACITY_BYTES)

    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = channelFlow {
        if (apiKey.isEmpty()) {
            trySend(TranscriptEvent.Error("Soniox API key is empty.", shouldFailover = hasBackupEngine))
            close()
            return@channelFlow
        }

        val activeSocket = AtomicReference<WebSocket?>(null)
        val socketOpen = AtomicBoolean(false)
        val pendingReplay = AtomicBoolean(false)
        val lastAudioSentAt = AtomicLong(System.currentTimeMillis())
        val finishAckRef = AtomicReference<CompletableDeferred<Unit>?>(null)
        val accumulator = SonioxTokenAccumulator()

        val candidateRegions = region.orderedEndpoints()
        var regionIndex = 0
        var activeModel = WsParsers.SONIOX_MODEL
        var resolvedRegionNotified = false
        var consecutiveErrors = 0
        val stopped = AtomicBoolean(false)
        val socketLoopJobRef = AtomicReference<kotlinx.coroutines.Job?>(null)

        val audioJob = launch(Dispatchers.IO) {
            pcm16kMonoChunks.collect { chunk ->
                if (chunk.isEmpty()) return@collect
                ringBuffer.push(chunk)
                activeSocket.get()?.takeIf { socketOpen.get() }?.let { socket ->
                    socket.send(chunk.toByteString())
                    lastAudioSentAt.set(System.currentTimeMillis())
                }
            }
            stopped.set(true)
            val socket = activeSocket.get()
            if (socket != null && socketOpen.get()) {
                val ack = CompletableDeferred<Unit>()
                finishAckRef.set(ack)
                // Soniox requires an empty TEXT frame ("") to signal end-of-audio and flush final tokens.
                socket.send("")
                withTimeoutOrNull(FINISH_WAIT_TIMEOUT_MS) { ack.await() }
                socket.close(1000, "Capture ended")
            } else {
                activeSocket.getAndSet(null)?.cancel()
                socketLoopJobRef.get()?.cancel()
            }
        }

        val keepAliveJob = launch(Dispatchers.IO) {
            while (isActive && !stopped.get()) {
                delay(15_000L)
                if (System.currentTimeMillis() - lastAudioSentAt.get() >= 12_000L) {
                    activeSocket.get()?.takeIf { socketOpen.get() }?.send("""{"type":"keepalive"}""")
                }
            }
        }

        val socketLoopJob = launch(Dispatchers.IO) {
            try {
                while (isActive && !stopped.get()) {
                    val currentRegion = candidateRegions[regionIndex]
                    val endpointUrl = currentRegion.wsUrl ?: SONIOX_WS_URL
                    val displayEngine = "Soniox Live (${currentRegion.label})"

                    trySend(
                        TranscriptEvent.Status(
                            if (consecutiveErrors == 0) ConnectionState.CONNECTING else ConnectionState.RECONNECTING,
                            if (consecutiveErrors == 0) "Connecting Soniox (${currentRegion.label})…"
                            else "Reconnecting Soniox (${currentRegion.label})…",
                            displayEngine
                        )
                    )

                    val closed = CompletableDeferred<Int>()
                    socketOpen.set(false)
                    var gotValidServerFrame = false

                    val request = Request.Builder()
                        .url(endpointUrl)
                        .header("Authorization", "Bearer $apiKey")
                        .build()

                    val socket = client.newWebSocket(request, object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            webSocket.send(
                                WsParsers.buildSonioxConfigJson(
                                    includeLanguageHints = true,
                                    model = activeModel
                                )
                            )
                            socketOpen.set(true)
                            consecutiveErrors = 0
                            lastAudioSentAt.set(System.currentTimeMillis())
                            trySend(
                                TranscriptEvent.Status(
                                    ConnectionState.LISTENING,
                                    "Listening · ${currentRegion.label}",
                                    displayEngine
                                )
                            )
                            if (pendingReplay.getAndSet(false)) {
                                ringBuffer.drainChunks(PcmRingBuffer.CHUNK_100MS_BYTES)
                                    .forEach { webSocket.send(it.toByteString()) }
                            }
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) = handleMessage(webSocket, text)
                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handleMessage(webSocket, bytes.utf8())

                        private fun handleMessage(webSocket: WebSocket, text: String) {
                            val frame = WsParsers.parseSonioxFrame(text) ?: return
                            if (frame.errorCode != null) {
                                val code = frame.errorCode.toIntOrNull()
                                val isAuthError = code == 401 || code == 403 ||
                                    frame.errorType.equals("unauthenticated", ignoreCase = true)
                                val isQuotaError = code == 402 || code == 429
                                val isModelUnavailable = frame.errorType.equals("model_not_available", ignoreCase = true) ||
                                    (frame.errorMessage?.contains("model", ignoreCase = true) == true && code == 400)

                                if (isAuthError && regionIndex + 1 < candidateRegions.size && !gotValidServerFrame) {
                                    closed.complete(CODE_NEXT_REGION)
                                    webSocket.close(1000, "Switching Soniox region")
                                    return
                                }

                                if (isModelUnavailable && activeModel != WsParsers.SONIOX_FALLBACK_MODEL) {
                                    activeModel = WsParsers.SONIOX_FALLBACK_MODEL
                                    closed.complete(CODE_RETRY_FALLBACK_MODEL)
                                    webSocket.close(1000, "Retrying fallback model")
                                    return
                                }

                                val detail = SecretScrubber.scrub(
                                    frame.errorMessage ?: "Soniox error ${frame.errorCode}"
                                )
                                if (isAuthError || isQuotaError || code == 400 || code == 404) {
                                    if (isQuotaError && !hasBackupEngine) {
                                        trySend(
                                            TranscriptEvent.Status(
                                                ConnectionState.RECONNECTING,
                                                "Soniox quota reached — retrying shortly…",
                                                displayEngine
                                            )
                                        )
                                        closed.complete(CODE_QUOTA_RETRY)
                                    } else {
                                        val msg = if (isAuthError) {
                                            "Soniox API key was rejected (${frame.errorCode}). Check key and region."
                                        } else {
                                            "Soniox: $detail"
                                        }
                                        trySend(TranscriptEvent.Error(msg, shouldFailover = hasBackupEngine))
                                        closed.complete(CODE_FATAL_STOP)
                                    }
                                } else {
                                    trySend(
                                        TranscriptEvent.Error(
                                            "Soniox: $detail",
                                            shouldFailover = hasBackupEngine
                                        )
                                    )
                                    closed.complete(CODE_FATAL_STOP)
                                }
                                return
                            }

                            if (!gotValidServerFrame) {
                                gotValidServerFrame = true
                                if (!resolvedRegionNotified && currentRegion != region) {
                                    resolvedRegionNotified = true
                                    launch(Dispatchers.IO) { runCatching { onRegionResolved(currentRegion) } }
                                }
                            }

                            accumulator.onFrame(frame).forEach { event ->
                                trySend(event)
                                if (event is TranscriptEvent.Final) ringBuffer.clear()
                            }

                            if (frame.finished) {
                                finishAckRef.get()?.complete(Unit)
                                closed.complete(1000)
                            }
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(code, reason)
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            socketOpen.set(false)
                            accumulator.flush().forEach { trySend(it) }
                            trySend(TranscriptEvent.FlushInterim)
                            finishAckRef.get()?.complete(Unit)
                            closed.complete(code)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            socketOpen.set(false)
                            accumulator.flush().forEach { trySend(it) }
                            trySend(TranscriptEvent.FlushInterim)
                            finishAckRef.get()?.complete(Unit)

                            val status = response?.code ?: 0
                            val serverDetail = runCatching {
                                WsParsers.parseSonioxHttpError(response?.body?.string())
                            }.getOrNull()
                            consecutiveErrors++
                            val authenticationError = status == 401 || status == 403
                            val quotaError = status == 402 || status == 429

                            if (authenticationError && regionIndex + 1 < candidateRegions.size && !gotValidServerFrame) {
                                closed.complete(CODE_NEXT_REGION)
                                return
                            }

                            if (authenticationError || (hasBackupEngine && (quotaError || consecutiveErrors >= 3))) {
                                val detail = SecretScrubber.scrub(
                                    serverDetail ?: t.message ?: "Soniox connection failed ($status)."
                                )
                                val message = if (authenticationError) {
                                    "Soniox API key was rejected across all regions ($status): $detail"
                                } else {
                                    "Soniox: $detail"
                                }
                                trySend(
                                    TranscriptEvent.Error(
                                        message = message,
                                        shouldFailover = hasBackupEngine
                                    )
                                )
                                closed.complete(CODE_FATAL_STOP)
                            } else {
                                if (quotaError) {
                                    trySend(
                                        TranscriptEvent.Status(
                                            ConnectionState.RECONNECTING,
                                            "Soniox quota reached — retrying shortly…",
                                            displayEngine
                                        )
                                    )
                                }
                                closed.complete(if (quotaError) CODE_QUOTA_RETRY else 1006)
                            }
                        }
                    })

                    activeSocket.set(socket)
                    val closeCode = closed.await()
                    activeSocket.compareAndSet(socket, null)
                    socketOpen.set(false)

                    if (stopped.get() || !isActive || closeCode == CODE_FATAL_STOP) break

                    when (closeCode) {
                        CODE_NEXT_REGION -> {
                            regionIndex += 1
                            consecutiveErrors = 0
                            pendingReplay.set(true)
                            delay(100L)
                        }
                        CODE_RETRY_FALLBACK_MODEL -> {
                            consecutiveErrors = 0
                            pendingReplay.set(true)
                            delay(150L)
                        }
                        else -> {
                            pendingReplay.set(true)
                            delay(
                                if (closeCode == CODE_QUOTA_RETRY) {
                                    minOf(10_000L, 2_000L * consecutiveErrors.coerceAtLeast(1))
                                } else {
                                    minOf(5_000L, 400L * consecutiveErrors.coerceAtLeast(1))
                                }
                            )
                        }
                    }
                }
            } finally {
                if (stopped.get()) {
                    withTimeoutOrNull(FINISH_WAIT_TIMEOUT_MS + 300L) { audioJob.join() }
                }
                keepAliveJob.cancel()
                close()
            }
        }
        socketLoopJobRef.set(socketLoopJob)

        awaitClose {
            stopped.set(true)
            audioJob.cancel()
            keepAliveJob.cancel()
            socketLoopJob.cancel()
            activeSocket.getAndSet(null)?.let { socket ->
                runCatching { socket.send("") }
                socket.close(1000, "Stopped")
            }
            ringBuffer.clear()
        }
    }

    companion object {
        const val SONIOX_WS_URL = "wss://stt-rt.soniox.com/transcribe-websocket"
        private const val FINISH_WAIT_TIMEOUT_MS = 2_500L
        private const val CODE_FATAL_STOP = 4401
        private const val CODE_QUOTA_RETRY = 4429
        private const val CODE_NEXT_REGION = 4490
        private const val CODE_RETRY_FALLBACK_MODEL = 4491

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }
}
