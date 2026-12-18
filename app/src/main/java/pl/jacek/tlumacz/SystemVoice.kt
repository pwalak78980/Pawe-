package pl.jacek.tlumacz

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Wspólny interfejs głosu: systemowy TTS albo wbudowany Piper. */
interface Voice {
    val isSpeaking: Boolean
    /** Zwraca opis błędu albo null, gdy gotowe. */
    suspend fun init(): String?
    fun speak(text: String)
    fun shutdown()
}

/**
 * Szybki TTS na systemowym silniku (np. Google TTS, polski głos offline).
 * - baseRate: prędkość bazowa (1.0 = normalnie)
 * - adaptive: im większa kolejka, tym szybciej czyta; przy dużym zatorze
 *   porzuca stare zdania, żeby tłumaczenie nie odjeżdżało od obrazu.
 */
class SystemVoice(ctx: Context, private val locale: Locale, private val baseRate: Float, private val adaptive: Boolean) : Voice {
    private val ready = CompletableDeferred<Boolean>()
    private val tts = TextToSpeech(ctx.applicationContext) { ready.complete(it == TextToSpeech.SUCCESS) }
    private val pending = AtomicInteger(0)
    private val ids = AtomicLong(0)

    override val isSpeaking: Boolean get() = pending.get() > 0

    override suspend fun init(): String? {
        if (!ready.await()) return "Nie udało się uruchomić silnika TTS"
        val res = tts.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED)
            return "Brak głosu TTS dla ${locale.displayLanguage}. Zainstaluj go w ustawieniach syntezatora mowy."
        // USAGE_ASSISTANT – dzięki temu nasz głos nie wpada z powrotem do przechwytywania dźwięku
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { dec() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { dec() }
            override fun onError(utteranceId: String?, errorCode: Int) { dec() }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { dec() }
        })
        return null
    }

    private fun dec() {
        pending.updateAndGet { if (it > 0) it - 1 else 0 }
    }

    override fun speak(text: String) {
        val backlog = pending.get()
        val rate = if (adaptive) (baseRate * (1f + 0.25f * backlog)).coerceAtMost(MAX_RATE) else baseRate
        tts.setSpeechRate(rate)
        val mode = if (adaptive && backlog >= MAX_BACKLOG) {
            pending.set(0) // flush: porzucone zdania i tak dostaną onStop
            TextToSpeech.QUEUE_FLUSH
        } else TextToSpeech.QUEUE_ADD
        pending.incrementAndGet()
        tts.speak(text, mode, null, "u${ids.incrementAndGet()}")
    }

    override fun shutdown() {
        tts.stop()
        tts.shutdown()
    }

    companion object {
        const val MAX_RATE = 3.5f
        const val MAX_BACKLOG = 4
    }
}
