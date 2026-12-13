package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Usługa pierwszoplanowa (`mediaPlayback`) odtwarzająca artykuły udostępnione z innych
 * aplikacji oraz teksty z odtwarzacza testowego także po zablokowaniu ekranu lub przejściu w tło.
 *
 * Zarządza blokadą `PARTIAL_WAKE_LOCK` wyłącznie podczas aktywnego czytania oraz natychmiast
 * ją zwalnia przy pauzie, zatrzymaniu i zakończeniu odtwarzania.
 */
class PhononReaderService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playbackJob: Job? = null
    private var cancelToken: AtomicBoolean? = null
    private var pauseToken: AtomicBoolean? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var currentSnippet: String = "Przygotowywanie syntezy mowy…"
    private var currentSegmentIndex: Int = 0
    private var totalSegments: Int = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopPlaybackAndSelf()
                return START_NOT_STICKY
            }

            ACTION_PAUSE -> {
                PhononEngineManager.pauseActiveSynthesis()
                releaseWakeLock()
                updateNotification(isPaused = true)
                return START_NOT_STICKY
            }

            ACTION_RESUME -> {
                acquireWakeLock()
                PhononEngineManager.resumeActiveSynthesis()
                updateNotification(isPaused = false)
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_PAUSE -> {
                val nowPaused = PhononEngineManager.togglePauseActiveSynthesis()
                if (nowPaused) releaseWakeLock() else acquireWakeLock()
                updateNotification(isPaused = nowPaused)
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
        val nextPause = AtomicBoolean(false)
        cancelToken = nextCancel
        pauseToken = nextPause

        if (text.isBlank()) {
            _errorFlow.value = "Brak tekstu do przeczytania."
            stopPlaybackAndSelf()
            return
        }

        playbackJob = serviceScope.launch {
            _errorFlow.value = null
            acquireWakeLock()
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
                    polishNormalizationEnabled = prefs.polishNormalizationEnabled,
                    customDictionary = prefs.customDictionary.associate { it.original to it.phonetic },
                    batchNeutralSentences = prefs.smartBatterySaverEnabled,
                    lookaheadPrefetchEnabled = prefs.lookaheadPrefetchEnabled,
                    cancelToken = nextCancel,
                    pauseToken = nextPause,
                    onSegmentStarted = { segmentText, index, total ->
                        currentSnippet = segmentText.trim().take(140)
                        currentSegmentIndex = index + 1
                        totalSegments = total
                        updateNotification(isPaused = nextPause.get())
                    },
                )
            } catch (t: Throwable) {
                if (!nextCancel.get()) {
                    _errorFlow.value = "Błąd syntezy: ${t.message ?: t}"
                }
            } finally {
                releaseWakeLock()
                if (cancelToken === nextCancel) {
                    stopForegroundCompat()
                    stopSelf()
                }
            }
        }
    }

    private fun stopPlaybackAndSelf() {
        cancelToken?.set(true)
        pauseToken?.set(false)
        PhononEngineManager.cancelActiveSynthesis()
        playbackJob?.cancel()
        playbackJob = null
        releaseWakeLock()
        stopForegroundCompat()
        stopSelf()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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

        val toggleActionIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, PhononReaderService::class.java).apply {
                action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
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

        val progressSuffix = if (totalSegments > 1 && currentSegmentIndex > 0) {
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

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phonon_notification)
            .setContentTitle(title)
            .setContentText(currentSnippet)
            .setStyle(NotificationCompat.BigTextStyle().bigText(currentSnippet))
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(toggleIcon, toggleLabel, toggleActionIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Zatrzymaj", stopActionIntent)
            .build()
    }

    override fun onDestroy() {
        cancelToken?.set(true)
        pauseToken?.set(false)
        PhononEngineManager.cancelActiveSynthesis()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.phonon.action.READER_START"
        const val ACTION_PAUSE = "com.example.phonon.action.READER_PAUSE"
        const val ACTION_RESUME = "com.example.phonon.action.READER_RESUME"
        const val ACTION_TOGGLE_PAUSE = "com.example.phonon.action.READER_TOGGLE_PAUSE"
        const val ACTION_STOP = "com.example.phonon.action.READER_STOP"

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

        fun stopReading(context: Context) {
            PhononEngineManager.cancelActiveSynthesis()
            val intent = Intent(context, PhononReaderService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }
    }
}
