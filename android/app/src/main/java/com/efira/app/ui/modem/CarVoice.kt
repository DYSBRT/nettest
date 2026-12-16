package com.efira.app.ui.modem

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import com.efira.app.R
import java.util.Locale

/**
 * Car mode's text-to-speech: the phone's engine in the language of the car strings (`car_say_locale`), with
 * navigation-style audio focus (music ducks). A line said before the engine is ready waits for it (only the last one);
 * lines arriving during speech are queued. Phones without an engine stay silent.
 */
internal class CarVoice(context: Context) {
    private val app = context.applicationContext
    private var ready = false
    private var waiting: String? = null
    private var count = 0
    private var engine: TextToSpeech? = null

    init {
        engine = TextToSpeech(app) { status ->
            // The engine reports readiness after the constructor returns (on the main thread, like everything here).
            val speech = engine
            if (status != TextToSpeech.SUCCESS || speech == null) return@TextToSpeech
            val wanted = Locale.forLanguageTag(app.getString(R.string.car_say_locale))
            if (speech.setLanguage(wanted) < TextToSpeech.LANG_AVAILABLE) speech.setLanguage(Locale.US)
            speech.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            ready = true
            waiting?.let(::say)
            waiting = null
        }
    }

    fun say(text: String) {
        val speech = engine ?: return
        if (!ready) {
            waiting = text
            return
        }
        speech.speak(text, TextToSpeech.QUEUE_ADD, null, "car-${count++}")
    }

    fun close() {
        engine?.let {
            it.stop()
            it.shutdown()
        }
        engine = null
        ready = false
    }
}
