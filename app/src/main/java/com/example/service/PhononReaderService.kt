package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.ModelRepository
import com.example.data.SettingsStore
import com.example.phonon.PhononEngineManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Usługa pierwszoplanowa (`mediaPlayback`) odtwarzająca artykuły udostępnione z innych
 * aplikacji oraz teksty z odtwarzacza testowego także po zablokowaniu ekranu lub przejściu w tło.
 *
 * - Integruje się z systemowym [MediaSession] (sterowanie z ekranu blokady oraz przycisków
 *   Bluetooth: Play/Pause, Poprzedni/Następny segment, Stop).
 * - Obsługuje wyłącznik czasowy (Sleep Timer: 15/30/45/60 min) z płynnym 2-sekundowym wyciszeniem.
 * - Zarządza blokadą `PARTIAL_WAKE_LOCK` wyłącznie podczas aktywnego czytania.
 */
class PhononReaderService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playbackJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var cancelToken: AtomicBoolean? = null
    private var pauseToken: AtomicBoolean? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaSession: MediaSession? = null
    private lateinit var audioFocus: ReaderAudioFocus

    private var currentSnippet: String = "Przygotowywanie syntezy mowy…"
    private var currentSegmentIndex: Int = 0
    private var totalSegments: Int = 0
    @Volatile
    private var isFadingOut: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        initMediaSession()
        audioFocus = ReaderAudioFocus(
            context = this,
            isPaused = { pauseToken?.get() == true },
            pause = ::pausePlayback,
            resume = ::resumePlayback,
        )
        audioFocus.register()
    }

    private fun initMediaSession() {
        mediaSession = MediaSession(this, "PhononReaderSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    handleResume()
                }

                override fun onPause() {
                    handlePause()
                }

                override fun onSkipToNext() {
                    handleSkipNext()
                }

                override fun onSkipToPrevious() {
                    handleSkipPrevious()
                }

                override fun onStop() {
                    stopPlaybackAndSelf()
                }
            })
            isActive = true
        }
        updateMediaSessionState(isPaused = false)
    }

    private fun releaseMediaSession() {
        mediaSession?.let { session ->
            runCatching {
                session.setPlaybackState(
                    PlaybackState.Builder()
                        .setState(PlaybackState.STATE_STOPPED, 0L, 0f)
                        .build(),
                )
                session.isActive = false
                session.release()
            }
        }
        mediaSession = null
    }

    private fun updateMediaSessionState(isPaused: Boolean) {
        val session = mediaSession ?: return
        val stateCode = if (isPaused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
        val playbackState = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_STOP,
            )
            .setState(stateCode, currentSegmentIndex.toLong(), if (isPaused) 0f else 1f)
            .build()
        session.setPlaybackState(playbackState)

        val progressLabel = if (totalSegments > 0 && currentSegmentIndex > 0) {
            "Phonon TTS • Segment $currentSegmentIndex / $totalSegments"
        } else {
            "Phonon TTS"
        }
        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, currentSnippet.ifBlank { "Phonon TTS" })
            .putString(MediaMetadata.METADATA_KEY_ARTIST, progressLabel)
            .putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, currentSegmentIndex.toLong())
            .putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, totalSegments.toLong())
            .build()
        session.setMetadata(metadata)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopPlaybackAndSelf()
                return START_NOT_STICKY
            }

            ACTION_PAUSE -> {
                handlePause()
                return START_NOT_STICKY
            }

            ACTION_RESUME -> {
                handleResume()
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_PAUSE -> {
                if (pauseToken?.get() == true || PhononEngineManager.isPaused.value) {
                    handleResume()
                } else {
                    handlePause()
                }
                return START_NOT_STICKY
            }

            ACTION_NEXT -> {
                handleSkipNext()
                return START_NOT_STICKY
            }

            ACTION_PREVIOUS -> {
                handleSkipPrevious()
                return START_NOT_STICKY
            }

            ACTION_REFRESH_SLEEP_TIMER -> {
                restartSleepTimerLoopIfNeeded()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val rawText = intent.getStringExtra(EXTRA_TEXT)
                    ?: takeLargePendingText()
                    ?: ""
                val requestedLang = intent.getStringExtra(EXTRA_LANGUAGE_ISO1)
                val requestedVoice = intent.getStringExtra(EXTRA_VOICE_NAME)
                val requestedModelId = intent.getStringExtra(EXTRA_MODEL_ID)

                currentSnippet = rawText.trim().lineSequence().firstOrNull { it.isNotBlank() }
                    ?.take(120)
                    ?: "Przygotowywanie syntezy…"
                currentSegmentIndex = 0
                totalSegments = 0

                val initialNotification = buildNotification(isPaused = false)
                startForegroundCompat(initialNotification)
                startPlayback(
                    text = rawText,
                    requestedModelId = requestedModelId,
                    requestedLanguageIso1 = requestedLang,
                    requestedVoiceName = requestedVoice,
                )
            }
        }
        return START_NOT_STICKY
    }

    private fun handlePause() {
        audioFocus.onUserAction()
        pausePlayback()
    }

    private fun handleResume() {
        audioFocus.onUserAction()
        if (audioFocus.request()) resumePlayback()
    }

    private fun pausePlayback() {
        pauseToken?.set(true)
        PhononEngineManager.pauseActiveSynthesis()
        releaseWakeLock()
        updateMediaSessionState(isPaused = true)
        updateNotification(isPaused = true)
    }

    private fun resumePlayback() {
        pauseToken?.set(false)
        acquireWakeLock()
        PhononEngineManager.resumeActiveSynthesis()
        updateMediaSessionState(isPaused = false)
        updateNotification(isPaused = false)
    }

    private fun handleSkipNext() {
        PhononEngineManager.skipToNextSegment()
    }

    private fun handleSkipPrevious() {
        PhononEngineManager.skipToPreviousSegment()
    }

    private fun restartSleepTimerLoopIfNeeded() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        val targetMinutes = _sleepTimerMinutes.value ?: return
        if (_sleepTimerRemainingSeconds.value == null) {
            _sleepTimerRemainingSeconds.value = targetMinutes * 60
        }
        sleepTimerJob = serviceScope.launch {
            while (isActive && _sleepTimerMinutes.value != null) {
                delay(1000L)
                if (_sleepTimerMinutes.value == null) break
                if (!PhononEngineManager.isPlaying.value || PhononEngineManager.isPaused.value) {
                    continue
                }
                val currentRem = _sleepTimerRemainingSeconds.value ?: break
                val nextRem = (currentRem - 1).coerceAtLeast(0)
                _sleepTimerRemainingSeconds.value = nextRem
                if (nextRem == 0 && !isFadingOut) {
                    isFadingOut = true
                    PhononEngineManager.fadeOutVolume(SLEEP_TIMER_FADE_OUT_MS)
                    _sleepTimerMinutes.value = null
                    _sleepTimerRemainingSeconds.value = null
                    isFadingOut = false
                    stopPlaybackAndSelf()
                    break
                }
            }
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            wakeLock = this
        }
        if (!lock.isHeld) {
            runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (lock.isHeld) {
            runCatching { lock.release() }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startPlayback(
        text: String,
        requestedModelId: String?,
        requestedLanguageIso1: String?,
        requestedVoiceName: String?,
    ) {
        cancelToken?.set(true)
        PhononEngineManager.cancelActiveSynthesis()
        playbackJob?.cancel()

        val nextCancel = AtomicBoolean(false)
        audioFocus.onUserAction()
        // Bez focusu (np. trwa rozmowa) startujemy wstrzymani.
        val startsPaused = text.isNotBlank() && !audioFocus.request()
        val nextPause = AtomicBoolean(startsPaused)
        cancelToken = nextCancel
        pauseToken = nextPause
        isFadingOut = false

        if (text.isBlank()) {
            _errorFlow.value = "Brak tekstu do przeczytania."
            stopPlaybackAndSelf()
            return
        }

        if (startsPaused) {
            releaseWakeLock()
            updateMediaSessionState(isPaused = true)
            updateNotification(isPaused = true)
        }

        restartSleepTimerLoopIfNeeded()

        playbackJob = serviceScope.launch {
            _errorFlow.value = null
            if (!nextPause.get()) {
                acquireWakeLock()
            }
            try {
                val settingsStore = SettingsStore(applicationContext)
                val repository = ModelRepository(applicationContext)

                val (prefs, installed) = withContext(Dispatchers.IO) {
                    settingsStore.getSnapshot() to repository.listInstalledModels()
                }
                PhononEngineManager.setIdleAutoUnloadEnabled(prefs.smartBatterySaverEnabled)

                val targetModelId = requestedModelId ?: prefs.activeModelId
                val model = installed.firstOrNull { it.id == targetModelId } ?: installed.firstOrNull()
                if (model == null) {
                    _errorFlow.value = "Najpierw pobierz lub zaimportuj model w zakładce „Modele”."
                    return@launch
                }

                val resolvedLang = requestedLanguageIso1?.takeIf { it in model.languages }
                    ?: if ("pl" in model.languages) "pl" else (model.languages.firstOrNull() ?: "pl")

                val preferredVoice = requestedVoiceName
                    ?: prefs.activeVoiceByModel[model.id]
                    ?: "default"
                val resolvedVoice = when {
                    preferredVoice in model.voices -> preferredVoice
                    "default" in model.voices -> "default"
                    model.voices.isNotEmpty() -> model.voices.first()
                    else -> "default"
                }
                val dialogueVoice = prefs.dialogueVoiceByModel[model.id]
                    ?.takeIf { it.isNotBlank() && it in model.voices }

                PhononEngineManager.playPreview(
                    modelId = model.id,
                    modelDir = model.dir,
                    languageIso1 = resolvedLang,
                    voiceName = resolvedVoice,
                    dialogueVoiceName = dialogueVoice,
                    text = text,
                    speechRatePercent = prefs.testSpeechRate,
                    pitchPercent = prefs.testPitch,
                    headingPauseMs = prefs.headingPauseMs,
                    paragraphPauseMs = prefs.paragraphPauseMs,
                    autoProsodyEnabled = prefs.autoProsodyEnabled,
                    expressionIntensityPercent = prefs.expressionIntensityPercent,
                    samplingTemperaturePercent = prefs.samplingTemperaturePercent,
                    dynamicTemperatureEnabled = prefs.dynamicTemperatureEnabled,
                    polishNormalizationEnabled = prefs.polishNormalizationEnabled,
                    customDictionary = prefs.customDictionary.associate { it.original to it.phonetic },
                    batchNeutralSentences = prefs.smartBatterySaverEnabled,
                    lookaheadPrefetchEnabled = prefs.lookaheadPrefetchEnabled,
                    skipFootnotesAndSeparators = prefs.skipFootnotesAndSeparators,
                    autoEnglishPronunciationEnabled = prefs.autoEnglishPronunciationEnabled,
                    cancelToken = nextCancel,
                    pauseToken = nextPause,
                    onSegmentStarted = { segmentText, index, total ->
                        currentSnippet = segmentText.trim().take(140)
                        currentSegmentIndex = index + 1
                        totalSegments = total
                        val pausedNow = nextPause.get()
                        updateMediaSessionState(isPaused = pausedNow)
                        updateNotification(isPaused = pausedNow)
                    },
                )
            } catch (t: Throwable) {
                if (!nextCancel.get()) {
                    _errorFlow.value = "Błąd syntezy: ${t.message ?: t}"
                }
            } finally {
                releaseWakeLock()
                if (cancelToken === nextCancel) {
                    sleepTimerJob?.cancel()
                    sleepTimerJob = null
                    audioFocus.abandon()
                    stopForegroundCompat()
                    stopSelf()
                }
            }
        }
    }

    private fun stopPlaybackAndSelf() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        cancelToken?.set(true)
        pauseToken?.set(false)
        playbackJob?.cancel()
        playbackJob = null
        audioFocus.abandon()
        releaseWakeLock()
        releaseMediaSession()
        stopForegroundCompat()
        stopSelf()
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Odtwarzanie w tle Phonon TTS",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Sterowanie czytaniem artykułów i tekstów na zablokowanym ekranie"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(isPaused: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(isPaused))
    }

    private fun buildNotification(isPaused: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val prevActionIntent = PendingIntent.getService(
            this,
            103,
            Intent(this, PhononReaderService::class.java).apply {
                action = ACTION_PREVIOUS
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val toggleActionIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, PhononReaderService::class.java).apply {
                action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val nextActionIntent = PendingIntent.getService(
            this,
            104,
            Intent(this, PhononReaderService::class.java).apply {
                action = ACTION_NEXT
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopActionIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, PhononReaderService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val progressSuffix = if (totalSegments > 0 && currentSegmentIndex > 0) {
            " ($currentSegmentIndex/$totalSegments)"
        } else {
            ""
        }
        val title = if (isPaused) {
            "Phonon TTS — Wstrzymano$progressSuffix"
        } else {
            "Phonon TTS — Czytanie$progressSuffix"
        }

        val toggleLabel = if (isPaused) "Wznów" else "Pauza"
        val toggleIcon = if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phonon_notification)
            .setContentTitle(title)
            .setContentText(currentSnippet)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_previous),
                    "Poprzedni",
                    prevActionIntent,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, toggleIcon),
                    toggleLabel,
                    toggleActionIntent,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_next),
                    "Następny",
                    nextActionIntent,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Zatrzymaj",
                    stopActionIntent,
                ).build(),
            )

        mediaSession?.let { session ->
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
        }

        return builder.build()
    }

    override fun onDestroy() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        cancelToken?.set(true)
        pauseToken?.set(false)
        audioFocus.abandon()
        audioFocus.unregister()
        releaseWakeLock()
        releaseMediaSession()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.phonon.action.READER_START"
        const val ACTION_PAUSE = "com.example.phonon.action.READER_PAUSE"
        const val ACTION_RESUME = "com.example.phonon.action.READER_RESUME"
        const val ACTION_TOGGLE_PAUSE = "com.example.phonon.action.READER_TOGGLE_PAUSE"
        const val ACTION_NEXT = "com.example.phonon.action.READER_NEXT"
        const val ACTION_PREVIOUS = "com.example.phonon.action.READER_PREVIOUS"
        const val ACTION_REFRESH_SLEEP_TIMER = "com.example.phonon.action.REFRESH_SLEEP_TIMER"
        const val ACTION_STOP = "com.example.phonon.action.READER_STOP"

        val SLEEP_TIMER_OPTIONS_MINUTES = listOf(null, 15, 30, 45, 60)
        const val SLEEP_TIMER_FADE_OUT_MS = 2000L

        private const val EXTRA_TEXT = "extra_text"
        private const val EXTRA_MODEL_ID = "extra_model_id"
        private const val EXTRA_LANGUAGE_ISO1 = "extra_language_iso1"
        private const val EXTRA_VOICE_NAME = "extra_voice_name"

        private const val CHANNEL_ID = "phonon_reader_playback"
        private const val NOTIFICATION_ID = 4102
        private const val INLINE_EXTRA_LIMIT = 80_000
        private const val WAKE_LOCK_TAG = "PhononTTS:ReaderWakeLock"
        private const val WAKE_LOCK_TIMEOUT_MS = 10L * 60L * 1000L

        private val _errorFlow = MutableStateFlow<String?>(null)
        val errorFlow: StateFlow<String?> = _errorFlow.asStateFlow()

        private val _sleepTimerMinutes = MutableStateFlow<Int?>(null)
        val sleepTimerMinutes: StateFlow<Int?> = _sleepTimerMinutes.asStateFlow()

        private val _sleepTimerRemainingSeconds = MutableStateFlow<Int?>(null)
        val sleepTimerRemainingSeconds: StateFlow<Int?> = _sleepTimerRemainingSeconds.asStateFlow()

        @Volatile
        private var largePendingText: String? = null

        private fun takeLargePendingText(): String? {
            val value = largePendingText
            largePendingText = null
            return value
        }

        fun clearError() {
            _errorFlow.value = null
        }

        fun formatRemainingTime(totalSeconds: Int): String {
            val safe = totalSeconds.coerceAtLeast(0)
            val mins = safe / 60
            val secs = safe % 60
            return String.format(Locale.US, "%02d:%02d", mins, secs)
        }

        fun setSleepTimer(context: Context, minutes: Int?) {
            val normalized = minutes?.takeIf { it > 0 }
            _sleepTimerMinutes.value = normalized
            _sleepTimerRemainingSeconds.value = normalized?.let { it * 60 }
            if (PhononEngineManager.isPlaying.value) {
                val intent = Intent(context, PhononReaderService::class.java).apply {
                    action = ACTION_REFRESH_SLEEP_TIMER
                }
                runCatching { context.startService(intent) }
            }
        }

        fun startReading(
            context: Context,
            text: String,
            modelId: String? = null,
            languageIso1: String? = null,
            voiceName: String? = null,
        ) {
            _errorFlow.value = null
            val intent = Intent(context, PhononReaderService::class.java).apply {
                action = ACTION_START
                if (text.length <= INLINE_EXTRA_LIMIT) {
                    putExtra(EXTRA_TEXT, text)
                } else {
                    largePendingText = text
                }
                modelId?.let { putExtra(EXTRA_MODEL_ID, it) }
                languageIso1?.let { putExtra(EXTRA_LANGUAGE_ISO1, it) }
                voiceName?.let { putExtra(EXTRA_VOICE_NAME, it) }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun togglePause(context: Context) {
            if (!PhononEngineManager.isPlaying.value) return
            val intent = Intent(context, PhononReaderService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            }
            context.startService(intent)
        }

        fun skipNext(context: Context) {
            if (!PhononEngineManager.isPlaying.value) return
            val intent = Intent(context, PhononReaderService::class.java).apply {
                action = ACTION_NEXT
            }
            context.startService(intent)
        }

        fun skipPrevious(context: Context) {
            if (!PhononEngineManager.isPlaying.value) return
            val intent = Intent(context, PhononReaderService::class.java).apply {
                action = ACTION_PREVIOUS
            }
            context.startService(intent)
        }

        fun stopReading(context: Context) {
            PhononEngineManager.cancelActiveSynthesis()
            val intent = Intent(context, PhononReaderService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }
    }
}
