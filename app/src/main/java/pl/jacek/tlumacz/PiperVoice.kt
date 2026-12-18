package pl.jacek.tlumacz

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wbudowany głos offline: Piper przez sherpa-onnx.
 * Działa bez internetu i bez systemowego syntezatora mowy.
 * Mowa jest generowana kawałkami i od razu grana (AudioTrack), więc startuje szybko.
 */
class PiperVoice(
    private val ctx: Context,
    private val modelDir: File,
    private val baseRate: Float,
    private val adaptive: Boolean,
) : Voice {
    private val queue = LinkedBlockingDeque<String>()
    private val busy = AtomicBoolean(false)
    @Volatile private var running = true
    private val started = CompletableDeferred<String?>()

    override val isSpeaking: Boolean get() = busy.get() || queue.isNotEmpty()

    /** Model ładuje i używa jeden wątek – dzięki temu nigdy nie zwalniamy go w trakcie generowania. */
    override suspend fun init(): String? {
        Thread(::run, "piper-tts").start()
        return started.await()
    }

    override fun speak(text: String) {
        // Duży zator: wyrzucamy stare zdania, żeby głos nie odjeżdżał od obrazu
        if (adaptive && queue.size >= MAX_BACKLOG) queue.clear()
        queue.offer(text)
    }

    override fun shutdown() {
        running = false
        queue.clear()
    }

    private fun run() {
        var tts: OfflineTts? = null
        var track: AudioTrack? = null
        try {
            piperPhonemizeInitialize(ctx.applicationContext)
            val onnx = modelDir.listFiles()?.firstOrNull { it.name.endsWith(".onnx") }
                ?: error("Brak modelu głosu w $modelDir")
            tts = OfflineTts(
                assetManager = null,
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = onnx.absolutePath,
                            tokens = File(modelDir, "tokens.txt").absolutePath,
                        ),
                        numThreads = 2,
                    ),
                ),
            )
            val sr = tts.sampleRate()
            // Rozmiar bufora musi być wielokrotnością ramki (float mono = 4 bajty)
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val bufBytes = (maxOf(minBuf, sr) + 3) / 4 * 4 // ≥ ~250 ms
            track = AudioTrack.Builder()
                // USAGE_ASSISTANT: nasz głos nie wraca do przechwytywania dźwięku
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            val lang = tts.lang().ifEmpty { "pl" }
            started.complete(null)

            while (running) {
                val text = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                busy.set(true)
                try {
                    speakOne(tts, track, sr, lang, text)
                } catch (e: Exception) {
                    Log.w(TAG, "piper", e)
                } finally {
                    busy.set(false)
                }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "piper init", e)
            started.complete("Głos Piper: ${e.message ?: e}")
        } finally {
            busy.set(false)
            runCatching { track?.stop() }
            track?.release()
            tts?.release()
        }
    }

    private fun speakOne(tts: OfflineTts, track: AudioTrack, sr: Int, lang: String, text: String) {
        val backlog = queue.size
        val speed = if (adaptive) (baseRate * (1f + 0.25f * backlog)).coerceAtMost(MAX_RATE) else baseRate

        val ph = piperPhonemizeText(text, lang) ?: return
        val codepoints = try {
            Array(ph.numSentences) { ph.getPhonemes(it) }
        } finally {
            ph.close()
        }

        val head0 = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        var written = 0L
        tts.generateWithConfigAndCallback(
            text = "",
            config = GenerationConfig(speed = speed, phonemeCodepoints = codepoints),
        ) { samples ->
            if (!running) return@generateWithConfigAndCallback 0 // przerwij generowanie
            track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            written += samples.size
            1
        }

        // Czekamy, aż zdanie faktycznie wybrzmi (ważne dla wyciszania mikrofonu)
        val deadline = System.currentTimeMillis() + written * 1000 / sr + 1000
        while (running && System.currentTimeMillis() < deadline) {
            val played = (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL) - head0
            if (played >= written) break
            Thread.sleep(20)
        }
    }

    companion object {
        private const val TAG = "PiperVoice"
        const val MAX_RATE = 3.5f
        const val MAX_BACKLOG = 4
    }
}
