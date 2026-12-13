package com.example.phonon

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure

/**
 * Wrapper JNA nad natywną biblioteką `libptts_ffi.so` (Gradium Phonon TTS).
 *
 * Wszystkie wywołania są blokujące i nie są thread-safe — muszą być wykonywane
 * wyłącznie z jednego dedykowanego wątku roboczego.
 */
class PhononTTS(modelDir: String, lang: String) : AutoCloseable {
    private var handle: Pointer? =
        lib.ptts_new(modelDir, 0, lang)
            ?: throw IllegalStateException(lib.ptts_last_error(null) ?: "ptts_new failed")

    private var onAudio: (FloatArray) -> Boolean = { true }
    private var thrown: Throwable? = null

    private val onFrame = Lib.FrameFn { pcm, n, _ ->
        try {
            onAudio(pcm.getFloatArray(0, n.toInt()))
        } catch (t: Throwable) {
            thrown = t
            false
        }
    }

    val voices: List<String>
        get() = readNulSeparated(lib.ptts_voices(open()))

    val languages: List<String>
        get() = readNulSeparated(lib.ptts_languages(open()))

    fun setVoice(name: String) = check(lib.ptts_set_voice(open(), name))

    fun addVoice(name: String, path: String) = check(lib.ptts_add_voice(open(), name, path))

    fun setLanguage(lang: String) = check(lib.ptts_set_language(open(), lang))

    fun setTemperature(temperature: Float) = check(lib.ptts_set_temperature(open(), temperature))

    fun setSeed(seed: Long) = lib.ptts_set_seed(open(), seed)

    fun speak(text: String, onAudio: (FloatArray) -> Boolean): Result {
        this.onAudio = onAudio
        thrown = null
        val out = Result()
        val ok = lib.ptts_speak(open(), text, onFrame, null, out)
        thrown?.let {
            thrown = null
            throw it
        }
        check(ok)
        return out
    }

    override fun close() {
        handle?.let { lib.ptts_free(it) }
        handle = null
    }

    private fun open(): Pointer = handle ?: throw IllegalStateException("PhononTTS is closed")

    private fun check(ok: Byte) {
        if (ok.toInt() == 0) {
            throw IllegalStateException(lib.ptts_last_error(handle) ?: "Phonon native call failed")
        }
    }

    private fun readNulSeparated(block: Pointer): List<String> {
        val names = mutableListOf<String>()
        var offset = 0L
        while (true) {
            val name = block.getString(offset, "UTF-8")
            if (name.isEmpty()) return names
            names += name
            offset += name.toByteArray(Charsets.UTF_8).size + 1
        }
    }

    @Structure.FieldOrder("frames", "samples", "ttfaMs", "totalMs")
    class Result : Structure() {
        @JvmField var frames: Int = 0
        @JvmField var samples: Long = 0
        @JvmField var ttfaMs: Double = 0.0
        @JvmField var totalMs: Double = 0.0
    }

    @Suppress("FunctionName")
    private interface Lib : Library {
        fun ptts_new(dir: String, unit: Int, lang: String): Pointer?
        fun ptts_speak(h: Pointer, text: String, cb: FrameFn, user: Pointer?, out: Result): Byte
        fun ptts_voices(h: Pointer): Pointer
        fun ptts_set_voice(h: Pointer, name: String): Byte
        fun ptts_add_voice(h: Pointer, name: String, path: String): Byte
        fun ptts_set_language(h: Pointer, lang: String): Byte
        fun ptts_languages(h: Pointer): Pointer
        fun ptts_set_temperature(h: Pointer, temperature: Float): Byte
        fun ptts_set_seed(h: Pointer, seed: Long)
        fun ptts_last_error(h: Pointer?): String?
        fun ptts_free(h: Pointer)

        fun interface FrameFn : Callback {
            fun invoke(pcm: Pointer, n: Long, user: Pointer?): Boolean
        }
    }

    private companion object {
        val lib: Lib = Native.load("ptts_ffi", Lib::class.java)
    }
}
