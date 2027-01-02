package com.livebilingual.app.tinyasr

import com.livebilingual.app.core.BidiHelper
import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.TinyAsrLanguage
import com.livebilingual.app.model.TranscriptEvent
import kotlin.math.sqrt

/**
 * Manages live TinyASR streaming and (in AUTO mode) turn-by-turn TinyLID
 * bilingual switching between English (en-US) and Egyptian Arabic (ar-EG).
 *
 * Keeps only ONE active ASR session running at a time (saving half the CPU and
 * battery compared to dual parallel decoding) while maintaining a trimmed
 * speech-onset utterance buffer (0.5s pre-roll + up to 20s speech) so
 * mid-utterance or short-utterance language switches replay crisp speech into
 * the right model without replaying dead silence or committing gibberish.
 */
internal class TinyAsrStreamController(
    private val backend: TinyAsrBackend,
    private val languageMode: TinyAsrLanguage,
    private val englishModelHandle: Long,
    private val arabicModelHandle: Long,
    private val lidHandle: Long,
    private val beam: Int,
    private val lowCpu: Boolean,
    private val engineName: String,
    initialAutoLanguage: String? = null,
    private val onConfidentLanguage: (String) -> Unit = {}
) : AutoCloseable {

    private var activeLang: String = resolveInitialLanguage(initialAutoLanguage)
    private var activeSession: Long = 0L

    private var utteranceBuf = FloatArray(INITIAL_UTTERANCE_CAPACITY)
    private var utteranceLen = 0
    private var speechStartedInUtterance = false
    private var samplesSinceSpeechStart = 0
    private var checkpointIndex = 0
    private var nextLidSpeechSample = CHECKPOINT_SAMPLES[0]
    private var lidCheckedThisUtterance = false
    private var switchesThisUtterance = 0
    private var lastPartialNonBlank = false
    private var closed = false

    val currentLanguageCode: String
        get() = activeLang

    fun start(): List<TranscriptEvent> {
        openSession(activeLang)
        return listOf(statusEvent())
    }

    fun pushChunk(pcm: FloatArray): List<TranscriptEvent> {
        if (closed || pcm.isEmpty()) return emptyList()
        if (activeSession == 0L) openSession(activeLang)

        if (languageMode == TinyAsrLanguage.AUTO) {
            recordAutoAudio(pcm)
        }

        val raw = backend.sessionPush(activeSession, pcm, pcm.size)
        var parsed = TinyAsrEventsParser.parse(raw)
        val out = ArrayList<TranscriptEvent>()

        if (languageMode == TinyAsrLanguage.AUTO &&
            !speechStartedInUtterance &&
            !parsed.partialText.isNullOrBlank()
        ) {
            // Even quiet speakers below SPEECH_ONSET_RMS trigger speech onset once ASR hears words.
            speechStartedInUtterance = true
            samplesSinceSpeechStart = pcm.size
        }

        if (languageMode == TinyAsrLanguage.AUTO && lidHandle != 0L) {
            // 1. Mid-utterance scheduled LID checkpoints (measured from speech onset, before commit)
            if (parsed.committedLines.isEmpty() &&
                speechStartedInUtterance &&
                switchesThisUtterance < MAX_SWITCHES_PER_UTTERANCE &&
                samplesSinceSpeechStart >= nextLidSpeechSample
            ) {
                val lid = runLid(utteranceLen)
                if (lid != null) {
                    if (lid.speechSamples < MIN_SPEECH_FOR_CHECK_SAMPLES) {
                        nextLidSpeechSample = samplesSinceSpeechStart + SILENCE_RECHECK_STEP_SAMPLES
                    } else {
                        lidCheckedThisUtterance = true
                        advanceCheckpoint()
                        val minProb = thresholdForSpeechSeconds(lid.speechSeconds)
                        if (lid.detected && lid.language != null && lid.probability >= minProb) {
                            val target = canonicalAutoLanguage(lid.language)
                            if (target != null) {
                                onConfidentLanguage(target)
                                if (target != activeLang) {
                                    // Clear stale wrong-language interim BEFORE replaying so the service
                                    // never flushes gibberish into the final transcript.
                                    out.add(TranscriptEvent.ClearInterim)
                                    lastPartialNonBlank = false
                                    parsed = switchAndReplayUtterance(target, finishReplay = false)
                                    out.add(statusEvent())
                                }
                            }
                        }
                    }
                } else {
                    advanceCheckpoint()
                }
            }

            // 2. Short-utterance pre-commit rescue guard:
            // If the active model committed before the first LID checkpoint fired,
            // verify with TinyLID so a short phrase in the other language is not
            // committed as phonetic gibberish.
            if (parsed.committedLines.isNotEmpty() &&
                !lidCheckedThisUtterance &&
                switchesThisUtterance < MAX_SWITCHES_PER_UTTERANCE &&
                utteranceLen >= SHORT_UTTERANCE_MIN_SAMPLES
            ) {
                val lid = runLid(utteranceLen)
                lidCheckedThisUtterance = true
                if (lid != null &&
                    lid.detected &&
                    lid.language != null &&
                    lid.speechSamples >= SHORT_UTTERANCE_MIN_SPEECH_SAMPLES &&
                    lid.probability >= SHORT_UTTERANCE_SWITCH_PROB
                ) {
                    val target = canonicalAutoLanguage(lid.language)
                    if (target != null) {
                        onConfidentLanguage(target)
                        if (target != activeLang) {
                            out.add(TranscriptEvent.ClearInterim)
                            lastPartialNonBlank = false
                            parsed = switchAndReplayUtterance(target, finishReplay = true)
                            out.add(statusEvent())
                        }
                    }
                }
            }
        }

        emitParsedEvents(parsed, out)
        return out
    }

    fun finish(): List<TranscriptEvent> {
        if (closed || activeSession == 0L) return emptyList()
        val out = ArrayList<TranscriptEvent>()

        if (languageMode == TinyAsrLanguage.AUTO &&
            lidHandle != 0L &&
            !lidCheckedThisUtterance &&
            switchesThisUtterance < MAX_SWITCHES_PER_UTTERANCE &&
            speechStartedInUtterance &&
            utteranceLen >= SHORT_UTTERANCE_MIN_SAMPLES
        ) {
            val lid = runLid(utteranceLen)
            if (lid != null &&
                lid.detected &&
                lid.language != null &&
                lid.speechSamples >= SHORT_UTTERANCE_MIN_SPEECH_SAMPLES
            ) {
                val threshold = if (lastPartialNonBlank) FINISH_SWITCH_WITH_PARTIAL_PROB else FINISH_SWITCH_EMPTY_PROB
                val target = canonicalAutoLanguage(lid.language)
                if (target != null && lid.probability >= threshold) {
                    onConfidentLanguage(target)
                    if (target != activeLang) {
                        out.add(TranscriptEvent.ClearInterim)
                        lastPartialNonBlank = false
                        val rescued = switchAndReplayUtterance(target, finishReplay = true)
                        out.add(statusEvent())
                        emitFinishEvents(rescued, out)
                        resetUtteranceState()
                        return out
                    }
                }
            }
        }

        val finished = TinyAsrEventsParser.parse(backend.sessionFinish(activeSession))
        emitFinishEvents(finished, out)
        resetUtteranceState()
        return out
    }

    override fun close() {
        if (closed) return
        closed = true
        closeActiveSession()
    }

    private fun recordAutoAudio(pcm: FloatArray) {
        if (!speechStartedInUtterance) {
            if (computeRms(pcm) >= SPEECH_ONSET_RMS) {
                speechStartedInUtterance = true
                samplesSinceSpeechStart = pcm.size
                appendToUtteranceBuffer(pcm, maxSamples = MAX_UTTERANCE_SAMPLES)
            } else {
                // Keep only a tight 0.5s pre-roll so quiet gaps never bloat replay audio.
                appendToUtteranceBuffer(pcm, maxSamples = PRE_ROLL_SAMPLES)
            }
        } else {
            samplesSinceSpeechStart += pcm.size
            appendToUtteranceBuffer(pcm, maxSamples = MAX_UTTERANCE_SAMPLES)
        }
    }

    private fun emitParsedEvents(parsed: TinyAsrEvents, out: MutableList<TranscriptEvent>) {
        var emittedCommit = false
        for (line in parsed.committedLines) {
            val clean = BidiHelper.normalizeTranscriptText(line)
            if (clean.isNotEmpty()) {
                out.add(TranscriptEvent.Final(clean))
                emittedCommit = true
            }
        }

        if (emittedCommit) {
            lastPartialNonBlank = false
            resetUtteranceState()
        }

        if (parsed.hasPartialEvent) {
            val partial = BidiHelper.normalizeTranscriptText(parsed.partialText.orEmpty())
            if (partial.isNotEmpty()) {
                out.add(TranscriptEvent.Partial(partial))
                lastPartialNonBlank = true
            } else if (lastPartialNonBlank && !emittedCommit) {
                out.add(TranscriptEvent.ClearInterim)
                lastPartialNonBlank = false
            }
        }
        // Note: TinyASR v11 emits diagnostic `eou` (at ~0.24s silence) BEFORE emitting the
        // full-context `commit` (at ~0.48s silence). Never flush interim on `eou`, or every
        // sentence would be duplicated once as interim and again on `commit`.
    }

    private fun emitFinishEvents(parsed: TinyAsrEvents, out: MutableList<TranscriptEvent>) {
        var emittedAny = false
        for (line in parsed.committedLines) {
            val clean = BidiHelper.normalizeTranscriptText(line)
            if (clean.isNotEmpty()) {
                out.add(TranscriptEvent.Final(clean))
                emittedAny = true
            }
        }
        if (!emittedAny) {
            val fallback = BidiHelper.normalizeTranscriptText(parsed.partialText.orEmpty())
            if (fallback.isNotEmpty()) {
                out.add(TranscriptEvent.Final(fallback))
                emittedAny = true
            }
        }
        if (!emittedAny) {
            out.add(TranscriptEvent.FlushInterim)
        }
        lastPartialNonBlank = false
    }

    private fun switchAndReplayUtterance(targetLang: String, finishReplay: Boolean): TinyAsrEvents {
        switchesThisUtterance += 1
        closeActiveSession()
        activeLang = targetLang
        openSession(targetLang)

        val replayAudio = utteranceBuf.copyOf(utteranceLen)
        val pushed = if (replayAudio.isNotEmpty()) {
            TinyAsrEventsParser.parse(backend.sessionPush(activeSession, replayAudio, replayAudio.size))
        } else {
            TinyAsrEvents()
        }

        if (!finishReplay) {
            return pushed
        }

        val finished = TinyAsrEventsParser.parse(backend.sessionFinish(activeSession))
        closeActiveSession()
        openSession(targetLang)

        val combinedCommits = pushed.committedLines + finished.committedLines
        val finalPartial = finished.partialText ?: pushed.partialText
        return TinyAsrEvents(
            committedLines = combinedCommits,
            partialText = finalPartial,
            hasPartialEvent = finished.hasPartialEvent || pushed.hasPartialEvent,
            endOfTurn = finished.endOfTurn || pushed.endOfTurn,
            eouProbability = finished.eouProbability ?: pushed.eouProbability
        )
    }

    private fun runLid(sampleCount: Int): TinyLidResult? {
        if (lidHandle == 0L || sampleCount <= 0) return null
        val raw = backend.lidDetect(lidHandle, utteranceBuf, sampleCount, AUTO_CANDIDATES)
        return TinyAsrEventsParser.parseLid(raw)
    }

    private fun openSession(langCode: String) {
        val modelHandle = modelHandleFor(langCode)
        check(modelHandle != 0L) { "TinyASR model is not loaded for $langCode" }
        val handle = backend.sessionNew(modelHandle, langCode, beam, lowCpu)
        check(handle != 0L) { "TinyASR could not create session for $langCode" }
        activeSession = handle
    }

    private fun closeActiveSession() {
        if (activeSession != 0L) {
            runCatching { backend.sessionFree(activeSession) }
            activeSession = 0L
        }
    }

    private fun modelHandleFor(langCode: String): Long =
        if (langCode.startsWith("ar", ignoreCase = true)) arabicModelHandle else englishModelHandle

    private fun appendToUtteranceBuffer(pcm: FloatArray, maxSamples: Int) {
        val incoming = pcm.size
        if (incoming >= maxSamples) {
            val start = incoming - maxSamples
            ensureCapacity(maxSamples)
            System.arraycopy(pcm, start, utteranceBuf, 0, maxSamples)
            utteranceLen = maxSamples
            return
        }
        val needed = utteranceLen + incoming
        if (needed > maxSamples) {
            val keep = maxSamples - incoming
            val drop = utteranceLen - keep
            if (keep > 0) {
                System.arraycopy(utteranceBuf, drop, utteranceBuf, 0, keep)
            }
            utteranceLen = keep.coerceAtLeast(0)
        }
        ensureCapacity(utteranceLen + incoming)
        System.arraycopy(pcm, 0, utteranceBuf, utteranceLen, incoming)
        utteranceLen += incoming
    }

    private fun ensureCapacity(required: Int) {
        if (utteranceBuf.size >= required) return
        var newCap = utteranceBuf.size
        while (newCap < required) {
            newCap = (newCap * 2).coerceAtMost(MAX_UTTERANCE_SAMPLES)
        }
        utteranceBuf = utteranceBuf.copyOf(newCap)
    }

    private fun advanceCheckpoint() {
        if (checkpointIndex + 1 < CHECKPOINT_SAMPLES.size) {
            checkpointIndex += 1
            nextLidSpeechSample = CHECKPOINT_SAMPLES[checkpointIndex]
        } else {
            nextLidSpeechSample = Int.MAX_VALUE
        }
    }

    private fun resetUtteranceState() {
        utteranceLen = 0
        speechStartedInUtterance = false
        samplesSinceSpeechStart = 0
        checkpointIndex = 0
        nextLidSpeechSample = CHECKPOINT_SAMPLES[0]
        lidCheckedThisUtterance = false
        switchesThisUtterance = 0
    }

    private fun resolveInitialLanguage(initialAutoLanguage: String?): String = when (languageMode) {
        TinyAsrLanguage.ENGLISH -> LANG_EN
        TinyAsrLanguage.ARABIC_EGYPTIAN -> LANG_AR_EG
        TinyAsrLanguage.ARABIC -> LANG_AR
        TinyAsrLanguage.AUTO -> canonicalAutoLanguage(initialAutoLanguage) ?: LANG_EN
    }

    private fun statusEvent(): TranscriptEvent.Status {
        val statusMsg = when (languageMode) {
            TinyAsrLanguage.AUTO -> {
                val activeLabel = if (activeLang.startsWith("ar", ignoreCase = true)) {
                    "Egyptian Arabic"
                } else {
                    "English"
                }
                "Listening offline · Auto ($activeLabel)"
            }
            else -> "Listening offline · ${languageMode.label}"
        }
        return TranscriptEvent.Status(ConnectionState.LISTENING, statusMsg, engineName)
    }

    companion object {
        const val LANG_EN = "en-US"
        const val LANG_AR_EG = "ar-EG"
        const val LANG_AR = "ar"
        const val AUTO_CANDIDATES = "$LANG_EN,$LANG_AR_EG"

        private const val SAMPLE_RATE = 16_000
        private const val PRE_ROLL_SAMPLES = SAMPLE_RATE / 2 // 0.5s pre-roll before speech onset
        private const val INITIAL_UTTERANCE_CAPACITY = 4 * SAMPLE_RATE
        private const val MAX_UTTERANCE_SAMPLES = 20 * SAMPLE_RATE
        private const val SILENCE_RECHECK_STEP_SAMPLES = (0.8f * SAMPLE_RATE).toInt()
        private const val MIN_SPEECH_FOR_CHECK_SAMPLES = (0.7f * SAMPLE_RATE).toLong()
        private const val SHORT_UTTERANCE_MIN_SAMPLES = (0.45f * SAMPLE_RATE).toInt()
        private const val SHORT_UTTERANCE_MIN_SPEECH_SAMPLES = (0.35f * SAMPLE_RATE).toLong()
        private const val SPEECH_ONSET_RMS = 0.0035f

        private const val SHORT_UTTERANCE_SWITCH_PROB = 0.78f
        private const val FINISH_SWITCH_WITH_PARTIAL_PROB = 0.68f
        private const val FINISH_SWITCH_EMPTY_PROB = 0.50f
        private const val MAX_SWITCHES_PER_UTTERANCE = 2

        private val CHECKPOINT_SAMPLES = intArrayOf(
            (1.2f * SAMPLE_RATE).toInt(),
            (2.5f * SAMPLE_RATE).toInt(),
            (5.0f * SAMPLE_RATE).toInt(),
            (10.0f * SAMPLE_RATE).toInt(),
            (18.0f * SAMPLE_RATE).toInt()
        )

        fun computeRms(pcm: FloatArray): Float {
            if (pcm.isEmpty()) return 0f
            var sumSq = 0.0
            for (sample in pcm) {
                sumSq += sample * sample
            }
            return sqrt(sumSq / pcm.size).toFloat()
        }

        fun thresholdForSpeechSeconds(speechSeconds: Float): Float = when {
            speechSeconds < 1.8f -> 0.85f
            speechSeconds < 4.0f -> 0.75f
            else -> 0.62f
        }

        fun canonicalAutoLanguage(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().lowercase()
            return when {
                norm == "en" || norm.startsWith("en-") || norm.startsWith("en_") -> LANG_EN
                norm == "ar" || norm.startsWith("ar-") || norm.startsWith("ar_") -> LANG_AR_EG
                else -> null
            }
        }
    }
}
