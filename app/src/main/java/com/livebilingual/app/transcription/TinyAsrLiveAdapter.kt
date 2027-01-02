package com.livebilingual.app.transcription

import android.content.Context
import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.TinyAsrLanguage
import com.livebilingual.app.model.TranscriptEvent
import com.livebilingual.app.tinyasr.TinyAsrBackend
import com.livebilingual.app.tinyasr.TinyAsrModelStore
import com.livebilingual.app.tinyasr.TinyAsrNative
import com.livebilingual.app.tinyasr.TinyAsrStreamController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * Offline real-time TinyASR v11 adapter with TinyLID bilingual auto-switching.
 *
 * Runs on a dedicated worker thread pinned to the device's big CPU cores when
 * available, streams `.tzf` tensors from disk for minimal peak RAM, and runs
 * TinyASR's full-context finalization pass when capture stops cleanly.
 */
class TinyAsrLiveAdapter(
    private val language: TinyAsrLanguage,
    private val hasBackupEngine: Boolean,
    private val prepareFiles: suspend (TinyAsrLanguage) -> TinyAsrModelStore.PreparedFiles,
    private val isFilesReady: (TinyAsrLanguage) -> Boolean = { true },
    private val reinstallFile: suspend (String) -> File = { error("Reinstall unsupported") },
    private val backendProvider: () -> TinyAsrBackend = { TinyAsrNative.backend() },
    private val initialAutoLanguageProvider: suspend () -> String? = { null },
    private val onConfidentLanguage: suspend (String) -> Unit = {}
) : LiveTranscriptionClient {

    constructor(
        context: Context,
        language: TinyAsrLanguage,
        hasBackupEngine: Boolean,
        initialAutoLanguageProvider: suspend () -> String? = { null },
        onConfidentLanguage: suspend (String) -> Unit = {}
    ) : this(
        language = language,
        hasBackupEngine = hasBackupEngine,
        prepareFiles = { lang -> TinyAsrModelStore(context.applicationContext).ensureReady(lang) },
        isFilesReady = { lang -> TinyAsrModelStore(context.applicationContext).isReady(lang) },
        reinstallFile = { fileName -> TinyAsrModelStore(context.applicationContext).reinstallFile(fileName) },
        backendProvider = { TinyAsrNative.backend() },
        initialAutoLanguageProvider = initialAutoLanguageProvider,
        onConfidentLanguage = onConfidentLanguage
    )

    override val engineName: String = "TinyASR Local"

    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = channelFlow {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "LiveBilingual-TinyASR").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY + 1
            }
        }
        val dispatcher = executor.asCoroutineDispatcher()

        val job = launch(dispatcher) {
            var backend: TinyAsrBackend? = null
            var enModel = 0L
            var arModel = 0L
            var lidModel = 0L
            var controller: TinyAsrStreamController? = null

            try {
                val alreadyUnpacked = runCatching { isFilesReady(language) }.getOrDefault(false)
                trySend(
                    TranscriptEvent.Status(
                        ConnectionState.CONNECTING,
                        if (alreadyUnpacked) "Loading TinyASR offline model…"
                        else "Unpacking TinyASR offline models (first time only)…",
                        engineName
                    )
                )

                val files = prepareFiles(language)
                if (!alreadyUnpacked) {
                    trySend(
                        TranscriptEvent.Status(
                            ConnectionState.CONNECTING,
                            "Loading TinyASR engine…",
                            engineName
                        )
                    )
                }
                val initialAutoLang = if (language == TinyAsrLanguage.AUTO) {
                    runCatching { initialAutoLanguageProvider() }.getOrNull()
                } else {
                    null
                }

                val native = backendProvider()
                backend = native

                val bigCores = runCatching { native.pinBigCores() }.getOrDefault(0)
                val threads = computeThreadCount(bigCores, Runtime.getRuntime().availableProcessors())
                val lowCpu = bigCores == 1

                if (files.englishModel != null) {
                    enModel = loadModelWithSelfHeal(
                        native = native,
                        modelFile = files.englishModel,
                        fileName = TinyAsrModelStore.ENGLISH_FILE,
                        vadFile = files.vad,
                        threads = threads
                    )
                }
                if (files.arabicModel != null) {
                    arModel = loadModelWithSelfHeal(
                        native = native,
                        modelFile = files.arabicModel,
                        fileName = TinyAsrModelStore.ARABIC_FILE,
                        vadFile = files.vad,
                        threads = threads
                    )
                }
                if (files.lid != null) {
                    lidModel = loadLidWithSelfHeal(
                        native = native,
                        lidFile = files.lid,
                        vadFile = files.vad,
                        threads = threads
                    )
                }

                val pendingConfidentLanguages = ArrayList<String>()
                val streamController = TinyAsrStreamController(
                    backend = native,
                    languageMode = language,
                    englishModelHandle = enModel,
                    arabicModelHandle = arModel,
                    lidHandle = lidModel,
                    beam = DEFAULT_BEAM,
                    lowCpu = lowCpu,
                    engineName = engineName,
                    initialAutoLanguage = initialAutoLang,
                    onConfidentLanguage = { lang -> pendingConfidentLanguages.add(lang) }
                )
                controller = streamController

                streamController.start().forEach { trySend(it) }

                pcm16kMonoChunks.collect { chunk ->
                    if (chunk.isEmpty()) return@collect
                    val pcm = pcm16ToFloat(chunk)
                    val events = streamController.pushChunk(pcm)
                    events.forEach { trySend(it) }
                    if (pendingConfidentLanguages.isNotEmpty()) {
                        val latest = pendingConfidentLanguages.last()
                        pendingConfidentLanguages.clear()
                        launch(Dispatchers.IO) { runCatching { onConfidentLanguage(latest) } }
                    }
                }

                // Graceful EOF: run TinyASR's full-context finalization pass so the last words are never lost.
                val finalEvents = streamController.finish()
                finalEvents.forEach { trySend(it) }
                if (pendingConfidentLanguages.isNotEmpty()) {
                    val latest = pendingConfidentLanguages.last()
                    pendingConfidentLanguages.clear()
                    withContext(Dispatchers.IO) { runCatching { onConfidentLanguage(latest) } }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                val message = when (t) {
                    is UnsatisfiedLinkError -> "TinyASR native library is unavailable on this device ABI."
                    else -> t.message?.takeIf(String::isNotBlank) ?: "TinyASR local transcription failed."
                }
                trySend(
                    TranscriptEvent.Error(
                        message = message,
                        shouldFailover = hasBackupEngine
                    )
                )
            } finally {
                runCatching { controller?.close() }
                val native = backend
                if (native != null) {
                    if (lidModel != 0L) runCatching { native.lidFree(lidModel) }
                    if (enModel != 0L) runCatching { native.freeModel(enModel) }
                    if (arModel != 0L) runCatching { native.freeModel(arModel) }
                }
                close()
            }
        }

        job.invokeOnCompletion {
            executor.shutdown()
        }

        awaitClose {
            job.cancel()
        }
    }

    private suspend fun loadModelWithSelfHeal(
        native: TinyAsrBackend,
        modelFile: File,
        fileName: String,
        vadFile: File,
        threads: Int
    ): Long {
        return try {
            val handle = native.load(modelFile.absolutePath, vadFile.absolutePath, threads)
            check(handle != 0L) { "TinyASR could not load $fileName" }
            handle
        } catch (firstError: Throwable) {
            // Self-heal once if the unpacked file on disk was truncated/corrupted.
            val freshModel = runCatching { reinstallFile(fileName) }.getOrElse { throw firstError }
            val freshVad = runCatching { reinstallFile(TinyAsrModelStore.VAD_FILE) }.getOrDefault(vadFile)
            val handle = native.load(freshModel.absolutePath, freshVad.absolutePath, threads)
            check(handle != 0L) { "TinyASR could not load $fileName after reinstall" }
            handle
        }
    }

    private suspend fun loadLidWithSelfHeal(
        native: TinyAsrBackend,
        lidFile: File,
        vadFile: File,
        threads: Int
    ): Long {
        return try {
            val handle = native.lidLoad(lidFile.absolutePath, vadFile.absolutePath, threads)
            check(handle != 0L) { "TinyLID could not load tinylid.bin" }
            handle
        } catch (firstError: Throwable) {
            val freshLid = runCatching { reinstallFile(TinyAsrModelStore.LID_FILE) }.getOrElse { throw firstError }
            val handle = native.lidLoad(freshLid.absolutePath, vadFile.absolutePath, threads)
            check(handle != 0L) { "TinyLID could not load tinylid.bin after reinstall" }
            handle
        }
    }

    companion object {
        // 0 selects TinyASR's default full-context beam width (4) while keeping streaming greedy.
        private const val DEFAULT_BEAM = 0

        internal fun computeThreadCount(bigCores: Int, totalCores: Int): Int =
            if (bigCores > 0) bigCores.coerceIn(1, 4) else (totalCores / 2).coerceIn(1, 2)

        internal fun pcm16ToFloat(bytes: ByteArray): FloatArray {
            val count = bytes.size / 2
            val samples = FloatArray(count)
            var byteIndex = 0
            for (index in 0 until count) {
                val low = bytes[byteIndex].toInt() and 0xFF
                val high = bytes[byteIndex + 1].toInt()
                val sample = (high shl 8) or low
                samples[index] = (sample / 32768f).coerceIn(-1f, 1f)
                byteIndex += 2
            }
            return samples
        }
    }
}
