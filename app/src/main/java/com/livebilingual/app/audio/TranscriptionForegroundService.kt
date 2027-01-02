package com.livebilingual.app.audio

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.livebilingual.app.MainActivity
import com.livebilingual.app.core.BidiHelper
import com.livebilingual.app.core.PreferencesStore
import com.livebilingual.app.model.AudioSourceMode
import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.TranscriptEvent
import com.livebilingual.app.model.TranscriptSegment
import com.livebilingual.app.overlay.FloatingCaptionOverlay
import com.livebilingual.app.storage.SessionStorage
import com.livebilingual.app.transcription.FailoverTranscriptionClient
import com.livebilingual.app.transcription.WsParsers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class TranscriptionForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val captureMutex = Mutex()
    private lateinit var prefsStore: PreferencesStore
    private lateinit var sessionStorage: SessionStorage
    private lateinit var audioManager: AudioCaptureManager
    private lateinit var overlay: FloatingCaptionOverlay

    private var activeJob: Job? = null
    private var stopJob: Job? = null
    private var timerJob: Job? = null
    private var prefsWatchJob: Job? = null
    private var stopCaptureSignal: AtomicBoolean? = null
    private val runGeneration = AtomicLong(0L)
    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null

    private var sessionStartedAtMs: Long = 0L
    private var activeSessionId: String? = null
    private var activeSessionLabel: String? = null
    private var segmentSeq: Int = 0
    private var currentAudioMode: AudioSourceMode = AudioSourceMode.MIC
    private var currentClickThroughLocked: Boolean = false
    private var currentCaptionAlpha: Int = 84

    override fun onCreate() {
        super.onCreate()
        val studio = application as com.livebilingual.app.StudioApplication
        prefsStore = studio.preferences
        sessionStorage = studio.sessions
        audioManager = AudioCaptureManager(applicationContext)
        overlay = FloatingCaptionOverlay(
            context = applicationContext,
            onTapExpand = {
                val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                startActivity(openIntent)
            },
            onVisibilityChanged = { visible ->
                TranscriptionRuntime.update { it.copy(floatingOverlayActive = visible) }
                if (visible) syncOverlayLines()
            }
        )
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTranscriptionAndSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_LOCK -> {
                serviceScope.launch {
                    val nextLocked = !currentClickThroughLocked
                    currentClickThroughLocked = nextLocked
                    prefsStore.setClickThroughLocked(nextLocked)
                    overlay.updateAppearance(currentCaptionAlpha, nextLocked)
                    TranscriptionRuntime.update { it.copy(clickThroughLocked = nextLocked) }
                    updateNotification()
                }
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_OVERLAY -> {
                val show = intent.getBooleanExtra(EXTRA_SHOW_OVERLAY, false)
                serviceScope.launch {
                    prefsStore.setFloatingCaptionsEnabled(show)
                    if (show) {
                        overlay.show(currentCaptionAlpha, currentClickThroughLocked)
                        syncOverlayLines()
                    } else {
                        overlay.remove()
                    }
                    TranscriptionRuntime.update { it.copy(floatingOverlayActive = overlay.isShowing()) }
                    updateNotification()
                }
                return START_NOT_STICKY
            }
            ACTION_RENAME_SPEAKER -> {
                val speakerId = intent.getStringExtra(EXTRA_SPEAKER_ID).orEmpty()
                val name = intent.getStringExtra(EXTRA_SPEAKER_NAME).orEmpty()
                if (speakerId.isNotBlank()) {
                    serviceScope.launch {
                        TranscriptionRuntime.renameSpeaker(speakerId, name)
                        activeSessionId?.let { id ->
                            withContext(Dispatchers.IO) {
                                sessionStorage.updateSpeakerNames(id, TranscriptionRuntime.state.value.speakerNames)
                            }
                        }
                        syncOverlayLines()
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val modeName = intent.getStringExtra(EXTRA_AUDIO_MODE) ?: AudioSourceMode.MIC.name
                val mode = runCatching { AudioSourceMode.valueOf(modeName) }.getOrDefault(AudioSourceMode.MIC)
                val projResultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Activity.RESULT_CANCELED)
                val projData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
                }

                val fgType = if (mode == AudioSourceMode.DEVICE_AUDIO) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgType)

                releaseMediaProjection()
                if (mode == AudioSourceMode.DEVICE_AUDIO) {
                    if (projResultCode != Activity.RESULT_OK || projData == null) {
                        TranscriptionRuntime.postMessage("Device audio permission was cancelled.")
                        stopTranscriptionAndSelf()
                        return START_NOT_STICKY
                    }
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val proj = runCatching { mpm.getMediaProjection(projResultCode, projData) }.getOrNull()
                    if (proj == null) {
                        TranscriptionRuntime.postMessage("Could not start MediaProjection capture.")
                        stopTranscriptionAndSelf()
                        return START_NOT_STICKY
                    }
                    val cb = object : MediaProjection.Callback() {
                        override fun onStop() {
                            TranscriptionRuntime.postMessage("Device audio projection stopped by system.")
                            stopTranscriptionAndSelf()
                        }
                    }
                    proj.registerCallback(cb, null)
                    mediaProjection = proj
                    projectionCallback = cb
                }

                startCapturePipeline(mode)
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapturePipeline(mode: AudioSourceMode) {
        val generation = runGeneration.incrementAndGet()
        stopJob?.cancel()
        stopJob = null
        stopCaptureSignal?.set(true)
        activeJob?.cancel()
        timerJob?.cancel()
        prefsWatchJob?.cancel()

        val stopSignal = AtomicBoolean(false)
        stopCaptureSignal = stopSignal

        activeJob = serviceScope.launch {
            captureMutex.withLock {
                currentAudioMode = mode
                sessionStartedAtMs = System.currentTimeMillis()
                activeSessionId = null
                activeSessionLabel = null
                segmentSeq = 0

                prefsWatchJob = serviceScope.launch {
                    prefsStore.preferencesFlow.collect { prefs ->
                        currentCaptionAlpha = prefs.captionBgAlphaPercent
                        currentClickThroughLocked = prefs.clickThroughLocked
                        if (prefs.floatingCaptionsEnabled && !overlay.isShowing()) {
                            overlay.show(currentCaptionAlpha, currentClickThroughLocked)
                            syncOverlayLines()
                        } else if (!prefs.floatingCaptionsEnabled && overlay.isShowing()) {
                            overlay.remove()
                        } else if (overlay.isShowing()) {
                            overlay.updateAppearance(currentCaptionAlpha, currentClickThroughLocked)
                        }
                        TranscriptionRuntime.update {
                            it.copy(
                                floatingOverlayActive = overlay.isShowing(),
                                clickThroughLocked = currentClickThroughLocked
                            )
                        }
                        updateNotification()
                    }
                }

                timerJob = serviceScope.launch {
                    while (isActive) {
                        delay(500L)
                        TranscriptionRuntime.update {
                            it.copy(elapsedMs = (System.currentTimeMillis() - sessionStartedAtMs).coerceAtLeast(0L))
                        }
                    }
                }

                val prefs = prefsStore.preferencesFlow.first()
                val geminiKey = prefsStore.getGeminiApiKey()
                val deepgramKey = prefsStore.getDeepgramApiKey()
                val sonioxKey = prefsStore.getSonioxApiKey()

                val client = FailoverTranscriptionClient(
                    preference = prefs.enginePreference,
                    geminiApiKey = geminiKey,
                    deepgramApiKey = deepgramKey,
                    sonioxApiKey = sonioxKey,
                    rawVerbatimMode = prefs.rawVerbatimMode,
                    geminiBilingualLock = prefs.geminiBilingualLock,
                    sonioxRegion = prefs.sonioxRegion,
                    tinyAsrLanguage = prefs.tinyAsrLanguage,
                    context = applicationContext,
                    initialTinyAsrLanguageProvider = { prefsStore.getTinyAsrLastDetectedLanguage() },
                    onTinyAsrConfidentLanguage = { lang -> prefsStore.setTinyAsrLastDetectedLanguage(lang) },
                    onSonioxRegionResolved = { resolved -> prefsStore.setSonioxRegion(resolved) }
                )

                TranscriptionRuntime.resetForNewRun(mode, client.engineName)
                updateNotification()
                if (prefs.floatingCaptionsEnabled) {
                    overlay.show(prefs.captionBgAlphaPercent, prefs.clickThroughLocked)
                    syncOverlayLines()
                }

                try {
                    val pcmFlow = audioManager.capturePcmStream(
                        mode = mode,
                        preferBuiltInMic = prefs.preferBuiltInMic,
                        mediaProjection = mediaProjection,
                        stopRequested = stopSignal,
                        onAudioLevel = { level ->
                            TranscriptionRuntime.update { it.copy(audioLevel = level) }
                        },
                        onWarning = { msg ->
                            TranscriptionRuntime.update { it.copy(warningBanner = msg) }
                        }
                    )

                    client.stream(pcmFlow).collect { event ->
                        when (event) {
                            is TranscriptEvent.Status -> {
                                TranscriptionRuntime.update {
                                    it.copy(
                                        connectionState = event.state,
                                        statusMessage = event.message,
                                        activeEngineLabel = event.activeEngine ?: it.activeEngineLabel
                                    )
                                }
                                updateNotification()
                            }

                            is TranscriptEvent.Partial -> {
                                val previousInterim = TranscriptionRuntime.state.value.interimText
                                if (WsParsers.shouldFlushInterimBeforePartial(previousInterim, event.text)) {
                                    commitFinalLine(
                                        previousInterim,
                                        TranscriptionRuntime.state.value.interimSpeakerId
                                    )
                                }
                                TranscriptionRuntime.update {
                                    it.copy(interimText = event.text, interimSpeakerId = event.speakerId)
                                }
                                syncOverlayLines()
                            }

                            is TranscriptEvent.FlushInterim -> {
                                val pending = BidiHelper.normalizeTranscriptText(
                                    TranscriptionRuntime.state.value.interimText
                                )
                                if (pending.isNotEmpty()) {
                                    commitFinalLine(pending, TranscriptionRuntime.state.value.interimSpeakerId)
                                    syncOverlayLines()
                                }
                            }

                            is TranscriptEvent.ClearInterim -> {
                                TranscriptionRuntime.update {
                                    it.copy(interimText = "", interimSpeakerId = null)
                                }
                                syncOverlayLines()
                            }

                            is TranscriptEvent.Final -> {
                                commitFinalLine(event.text, event.speakerId)
                                syncOverlayLines()
                            }

                            is TranscriptEvent.Error -> {
                                TranscriptionRuntime.update {
                                    it.copy(
                                        connectionState = ConnectionState.ERROR,
                                        statusMessage = event.message
                                    )
                                }
                                TranscriptionRuntime.postMessage(event.message)
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (t: Throwable) {
                    val msg = t.message ?: "Live capture interrupted."
                    TranscriptionRuntime.update {
                        it.copy(
                            connectionState = ConnectionState.ERROR,
                            statusMessage = msg
                        )
                    }
                    TranscriptionRuntime.postMessage(msg)
                } finally {
                    withContext(NonCancellable) {
                        timerJob?.cancelAndJoin()
                        prefsWatchJob?.cancelAndJoin()
                        val lingering = BidiHelper.normalizeTranscriptText(
                            TranscriptionRuntime.state.value.interimText
                        )
                        if (lingering.isNotEmpty()) {
                            commitFinalLine(lingering, TranscriptionRuntime.state.value.interimSpeakerId)
                        }
                        activeSessionId?.let { id ->
                            withContext(Dispatchers.IO) {
                                sessionStorage.updateDuration(id, System.currentTimeMillis() - sessionStartedAtMs)
                            }
                        }
                        if (runGeneration.get() == generation && stopJob?.isActive != true) {
                            withContext(Dispatchers.Main) {
                                overlay.remove()
                                releaseMediaProjection()
                                TranscriptionRuntime.update {
                                    it.copy(
                                        audioLevel = 0f,
                                        interimText = "",
                                        interimSpeakerId = null,
                                        floatingOverlayActive = false,
                                        connectionState = if (it.connectionState == ConnectionState.ERROR) {
                                            ConnectionState.ERROR
                                        } else {
                                            ConnectionState.IDLE
                                        }
                                    )
                                }
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                            }
                        } else {
                            updateNotification()
                        }
                    }
                }
            }
        }
    }

    private suspend fun commitFinalLine(rawText: String, speakerId: String? = null) {
        val clean = BidiHelper.normalizeTranscriptText(rawText)
        if (clean.isEmpty()) return

        val now = System.currentTimeMillis()
        val offsetMs = (now - sessionStartedAtMs).coerceAtLeast(0L)
        segmentSeq += 1

        val segment = TranscriptSegment(
            id = "seg_${sessionStartedAtMs}_$segmentSeq",
            text = clean,
            timestampMs = now,
            offsetMs = offsetMs,
            isRtl = BidiHelper.isFirstStrongRtl(clean),
            speakerId = speakerId
        )

        val currentId = activeSessionId
        val label = withContext(Dispatchers.IO) {
            if (currentId == null) {
                val meta = sessionStorage.createSessionWithFirstSegment(
                    startedAtMs = sessionStartedAtMs,
                    audioMode = currentAudioMode,
                    firstSegment = segment
                )
                activeSessionId = meta.id
                activeSessionLabel = meta.label
                meta.label
            } else {
                sessionStorage.appendSegment(currentId, segment, offsetMs)?.label
                    ?: activeSessionLabel
                    ?: "Session"
            }
        }

        TranscriptionRuntime.appendSegment(segment, label)
    }

    private fun syncOverlayLines() {
        if (!overlay.isShowing()) return
        val state = TranscriptionRuntime.state.value
        val lines = ArrayList<String>(3)
        val hasInterim = state.interimText.isNotBlank()
        val maxFinals = if (hasInterim) 2 else 3
        state.segments.takeLast(maxFinals).forEach { segment ->
            lines.add(BidiHelper.formatSpeakerOverlayLine(state.resolveSpeakerLabel(segment.speakerId), segment.text))
        }
        if (hasInterim) {
            lines.add(BidiHelper.formatSpeakerOverlayLine(state.resolveSpeakerLabel(state.interimSpeakerId), state.interimText))
        }
        overlay.updateCaptionLines(lines)
    }

    private fun stopTranscriptionAndSelf() {
        if (stopJob?.isActive == true) return
        val generationAtStop = runGeneration.get()
        val captureJob = activeJob
        val signal = stopCaptureSignal
        signal?.set(true)
        timerJob?.cancel()
        prefsWatchJob?.cancel()
        overlay.remove()

        stopJob = serviceScope.launch(Dispatchers.Main) {
            if (captureJob != null && captureJob.isActive) {
                TranscriptionRuntime.update {
                    it.copy(
                        statusMessage = "Finishing final words…",
                        audioLevel = 0f,
                        floatingOverlayActive = false
                    )
                }
                val finishedCleanly = withTimeoutOrNull(GRACEFUL_STOP_TIMEOUT_MS) {
                    captureJob.join()
                    true
                } ?: false
                if (!finishedCleanly) {
                    captureJob.cancelAndJoin()
                }
            }
            if (runGeneration.get() != generationAtStop) {
                return@launch
            }
            releaseMediaProjection()
            TranscriptionRuntime.update {
                it.copy(
                    connectionState = ConnectionState.IDLE,
                    statusMessage = "Ready",
                    audioLevel = 0f,
                    interimText = "",
                    interimSpeakerId = null,
                    warningBanner = null,
                    floatingOverlayActive = false
                )
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun releaseMediaProjection() {
        val proj = mediaProjection
        val cb = projectionCallback
        mediaProjection = null
        projectionCallback = null
        if (proj != null) {
            if (cb != null) runCatching { proj.unregisterCallback(cb) }
            runCatching { proj.stop() }
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "LiveBilingual Live Capture",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps live bilingual transcription running for multi-hour sessions."
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPending = PendingIntent.getService(
            this,
            11,
            Intent(this, TranscriptionForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleLockPending = PendingIntent.getService(
            this,
            12,
            Intent(this, TranscriptionForegroundService::class.java).apply { action = ACTION_TOGGLE_LOCK },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val state = TranscriptionRuntime.state.value
        val subtitle = "${state.activeEngineLabel} · ${state.statusMessage}"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("LiveBilingual")
            .setContentText(subtitle)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(
                0,
                if (currentClickThroughLocked) "Unlock Captions" else "Lock Captions",
                toggleLockPending
            )
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification()) }
    }

    override fun onDestroy() {
        overlay.remove()
        releaseMediaProjection()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "livebilingual_capture_channel"
        const val NOTIFICATION_ID = 1001
        private const val GRACEFUL_STOP_TIMEOUT_MS = 3_800L

        const val ACTION_START = "com.livebilingual.app.action.START"
        const val ACTION_STOP = "com.livebilingual.app.action.STOP"
        const val ACTION_TOGGLE_LOCK = "com.livebilingual.app.action.TOGGLE_LOCK"
        const val ACTION_TOGGLE_OVERLAY = "com.livebilingual.app.action.TOGGLE_OVERLAY"
        const val ACTION_RENAME_SPEAKER = "com.livebilingual.app.action.RENAME_SPEAKER"
        const val EXTRA_SPEAKER_ID = "speaker_id"
        const val EXTRA_SPEAKER_NAME = "speaker_name"

        const val EXTRA_AUDIO_MODE = "extra_audio_mode"
        const val EXTRA_PROJECTION_RESULT_CODE = "extra_proj_code"
        const val EXTRA_PROJECTION_DATA = "extra_proj_data"
        const val EXTRA_SHOW_OVERLAY = "extra_show_overlay"

        fun startMicIntent(context: Context): Intent =
            Intent(context, TranscriptionForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_AUDIO_MODE, AudioSourceMode.MIC.name)
            }

        fun startDeviceAudioIntent(context: Context, resultCode: Int, data: Intent): Intent =
            Intent(context, TranscriptionForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_AUDIO_MODE, AudioSourceMode.DEVICE_AUDIO.name)
                putExtra(EXTRA_PROJECTION_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, data)
            }

        fun stopIntent(context: Context): Intent =
            Intent(context, TranscriptionForegroundService::class.java).apply {
                action = ACTION_STOP
            }

        fun toggleLockIntent(context: Context): Intent =
            Intent(context, TranscriptionForegroundService::class.java).apply {
                action = ACTION_TOGGLE_LOCK
            }

        fun toggleOverlayIntent(context: Context, show: Boolean): Intent =
            Intent(context, TranscriptionForegroundService::class.java).apply {
                action = ACTION_TOGGLE_OVERLAY
                putExtra(EXTRA_SHOW_OVERLAY, show)
            }

        fun renameSpeakerIntent(context: Context, speakerId: String, speakerName: String): Intent =
            Intent(context, TranscriptionForegroundService::class.java).apply {
                action = ACTION_RENAME_SPEAKER
                putExtra(EXTRA_SPEAKER_ID, speakerId)
                putExtra(EXTRA_SPEAKER_NAME, speakerName)
            }
    }
}
