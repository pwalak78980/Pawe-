package pl.jacek.tlumacz

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Modele leżą w: Android/data/pl.jacek.tlumacz/files/models/
 *   silero_vad.onnx
 *   whisper-<rozmiar>/<rozmiar>-encoder.int8.onnx, -decoder.int8.onnx, -tokens.txt
 * Aplikacja pobiera je sama przy pierwszym uruchomieniu.
 */
object Models {
    val SIZES = listOf("tiny", "base", "small")
    private const val VAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
    private fun hf(size: String, file: String) =
        "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$size/resolve/main/$file"

    fun dir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "models").apply { mkdirs() }
    fun vad(ctx: Context) = File(dir(ctx), "silero_vad.onnx")
    private fun whisperDir(ctx: Context, size: String) = File(dir(ctx), "whisper-$size")

    data class Whisper(val encoder: String, val decoder: String, val tokens: String, val featureDim: Int)

    private fun files(size: String) = listOf(
        "$size-encoder.int8.onnx", "$size-decoder.int8.onnx", "$size-tokens.txt"
    )

    fun whisper(ctx: Context, size: String): Whisper? {
        val d = whisperDir(ctx, size)
        val f = files(size).map { File(d, it) }
        if (f.any { !it.exists() }) return null
        return Whisper(f[0].absolutePath, f[1].absolutePath, f[2].absolutePath, 80)
    }

    fun isReady(ctx: Context, size: String) = vad(ctx).exists() && whisper(ctx, size) != null

    // ---------- Głosy Piper (polskie) ----------
    val VOICES = mapOf(
        "gosia" to "vits-piper-pl_PL-gosia-medium",
        "darkman" to "vits-piper-pl_PL-darkman-medium",
    )
    private const val TTS_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models"

    fun piperDir(ctx: Context, voice: String) = File(dir(ctx), "piper-$voice")

    fun piperReady(ctx: Context, voice: String): Boolean {
        val d = piperDir(ctx, voice)
        return File(d, "tokens.txt").exists() && (d.listFiles()?.any { it.name.endsWith(".onnx") } == true)
    }

    /** Pobiera paczkę głosu (~60 MB) i wypakowuje z niej tylko model .onnx i tokens.txt. */
    fun downloadVoice(ctx: Context, voice: String, progress: (String) -> Unit) {
        val name = VOICES[voice] ?: error("Nieznany głos: $voice")
        val tmp = File(dir(ctx), "$name.tar.bz2")
        if (!tmp.exists()) {
            fetch("$TTS_URL/$name.tar.bz2", tmp) { done, total ->
                val of = if (total > 0) " / ${total / 1_048_576} MB" else " MB"
                progress("Pobieram głos $voice — ${done / 1_048_576}$of")
            }
        }
        progress("Rozpakowuję głos $voice…")
        val dst = piperDir(ctx, voice).apply { mkdirs() }
        TarArchiveInputStream(BZip2CompressorInputStream(tmp.inputStream().buffered(1 shl 16))).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                val fname = e.name.substringAfterLast('/')
                val wanted = !e.isDirectory && (fname.endsWith(".onnx") || fname == "tokens.txt")
                if (wanted) File(dst, fname).outputStream().use { tar.copyTo(it) }
            }
        }
        tmp.delete()
        if (!piperReady(ctx, voice)) error("Paczka głosu $voice nie zawiera modelu")
    }

    /** Pobiera brakujące pliki. progress(opis) wywoływane co ~1 MB. */
    fun download(ctx: Context, size: String, progress: (String) -> Unit) {
        val jobs = mutableListOf(VAD_URL to vad(ctx))
        val d = whisperDir(ctx, size).apply { mkdirs() }
        files(size).forEach { jobs += hf(size, it) to File(d, it) }
        jobs.filter { !it.second.exists() }.forEachIndexed { i, (url, dst) ->
            fetch(url, dst) { done, total ->
                val mb = done / 1_048_576
                val of = if (total > 0) " / ${total / 1_048_576} MB" else " MB"
                progress("Pobieram modele (${i + 1}): ${dst.name} — $mb$of")
            }
        }
    }

    private fun fetch(url: String, dst: File, onProgress: (Long, Long) -> Unit) {
        val part = File(dst.path + ".part")
        var conn = URL(url).openConnection() as HttpURLConnection
        // HuggingFace/GitHub przekierowują na CDN – podążamy ręcznie (także między hostami)
        repeat(5) {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            val code = conn.responseCode
            if (code in 300..399) {
                val next = URL(URL(conn.url, ""), conn.getHeaderField("Location"))
                conn.disconnect()
                conn = next.openConnection() as HttpURLConnection
            } else {
                if (code != 200) error("HTTP $code przy pobieraniu ${dst.name}")
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var done = 0L
                        var lastReport = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (done - lastReport > 1_048_576) { onProgress(done, total); lastReport = done }
                        }
                    }
                }
                if (total > 0 && part.length() != total) error("Przerwane pobieranie ${dst.name}")
                part.renameTo(dst)
                return
            }
        }
        error("Za dużo przekierowań: $url")
    }
}
