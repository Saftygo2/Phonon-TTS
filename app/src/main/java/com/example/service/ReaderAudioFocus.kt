package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import com.example.phonon.InterruptionPolicy

/**
 * Audio focus i odłączenie słuchawek dla czytnika: pauza przy rozmowie, innym dźwięku
 * i [AudioManager.ACTION_AUDIO_BECOMING_NOISY], wznowienie po chwilowej przerwie.
 */
class ReaderAudioFocus(
    private val context: Context,
    private val isPaused: () -> Boolean,
    private val pause: () -> Unit,
    private val resume: () -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val policy = InterruptionPolicy()
    private var receiverRegistered = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> if (policy.onGain()) resume()
            AudioManager.AUDIOFOCUS_LOSS -> {
                policy.cancelAutoResume()
                pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
            -> if (policy.onTransientLoss(isPaused())) pause()
        }
    }

    // Mowy nie ściszamy pod inny dźwięk, tylko wstrzymujemy, żeby nie zgubić słów.
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(focusListener)
        .build()

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                policy.cancelAutoResume()
                pause()
            }
        }
    }

    /** Zwraca false, gdy system odmawia (np. trwa rozmowa). */
    fun request(): Boolean =
        audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    fun abandon() {
        policy.cancelAutoResume()
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    fun onUserAction() = policy.cancelAutoResume()

    fun register() {
        if (receiverRegistered) return
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(noisyReceiver, filter)
        }
        receiverRegistered = true
    }

    fun unregister() {
        if (!receiverRegistered) return
        context.unregisterReceiver(noisyReceiver)
        receiverRegistered = false
    }
}
