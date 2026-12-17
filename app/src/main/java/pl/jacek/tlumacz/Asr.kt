package pl.jacek.tlumacz

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

const val SAMPLE_RATE = 16000
const val VAD_WINDOW = 512

/** Wykrywanie mowy (Silero VAD) – tnie strumień audio na wypowiedzi. */
class SpeechSegmenter(vadPath: String) {
    private val vad = Vad(
        assetManager = null,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = vadPath,
                threshold = 0.5f,
                minSilenceDuration = 0.3f,  // krótka pauza = koniec frazy → niskie opóźnienie
                minSpeechDuration = 0.25f,
                windowSize = VAD_WINDOW,
                maxSpeechDuration = 8.0f,   // długi monolog i tak zostanie pocięty
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
        ),
    )

    /** Podaj okno 512 próbek; zwraca gotowe wypowiedzi (może być pusto). */
    fun feed(window: FloatArray): List<FloatArray> {
        vad.acceptWaveform(window)
        val out = mutableListOf<FloatArray>()
        while (!vad.empty()) {
            out += vad.front().samples
            vad.pop()
        }
        return out
    }

    fun flush(): List<FloatArray> {
        vad.flush()
        val out = mutableListOf<FloatArray>()
        while (!vad.empty()) { out += vad.front().samples; vad.pop() }
        return out
    }

    fun reset() = vad.reset()
    fun release() = vad.release()
}

data class AsrResult(val text: String, val lang: String?)

/** Rozpoznawanie mowy offline – Whisper przez sherpa-onnx. */
class Asr(model: Models.Whisper, language: String, threads: Int = 4) {
    private val recognizer = OfflineRecognizer(
        assetManager = null,
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = model.featureDim),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = model.encoder,
                    decoder = model.decoder,
                    language = if (language == "auto") "" else language, // "" = autodetekcja
                    task = "transcribe",
                ),
                tokens = model.tokens,
                modelType = "whisper",
                numThreads = threads,
            ),
        ),
    )

    fun transcribe(samples: FloatArray): AsrResult {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            val r = recognizer.getResult(stream)
            val lang = r.lang.filter { it.isLetter() }.lowercase().ifEmpty { null }
            return AsrResult(cleanup(r.text), lang)
        } finally {
            stream.release()
        }
    }

    fun release() = recognizer.release()

    companion object {
        // Typowe „halucynacje” Whispera na ciszy/muzyce
        private val junk = Regex("""^\s*[\[(♪*].*[\])♪*]\s*$""")
        private val junkPhrases = setOf(
            "thank you.", "thanks for watching!", "thank you for watching.",
            "you", "bye.", "dziękuję.", "napisy stworzone przez społeczność amara.org",
        )

        fun cleanup(text: String): String {
            val t = text.trim()
            if (t.isEmpty() || junk.matches(t)) return ""
            if (t.lowercase() in junkPhrases) return ""
            return t
        }
    }
}
