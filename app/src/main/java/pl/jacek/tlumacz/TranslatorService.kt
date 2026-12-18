package pl.jacek.tlumacz

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Serwis pierwszoplanowy z całym potokiem:
 *   AudioRecord → Silero VAD → Whisper → ML Kit → TextToSpeech
 */
class TranslatorService : Service() {

    private val errors = CoroutineExceptionHandler { _, e ->
        Log.e(TAG, "audio", e)
        Handler(Looper.getMainLooper()).post { fail(e.message ?: e.toString()) }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + errors)
    private var projection: MediaProjection? = null
    @Volatile private var speaker: Voice? = null
    @Volatile private var capturing = false
    @Volatile private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!Bus.running.value) start(intent)
            ACTION_STOP -> stopEverything()
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        stopping = false
        val settings = Settings.fromIntent(intent)

        // Android 14: startForeground z odpowiednim typem MUSI być przed getMediaProjection()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (settings.source == Source.PLAYBACK) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        ServiceCompat.startForeground(this, NOTIF_ID, notification("Uruchamiam…"), type)
        Bus.running.value = true

        if (settings.source == Source.PLAYBACK) {
            val data = IntentCompat.getParcelableExtra(intent, EXTRA_PROJECTION_DATA, Intent::class.java)
            val code = intent.getIntExtra(EXTRA_PROJECTION_CODE, Activity.RESULT_CANCELED)
            if (data == null || code != Activity.RESULT_OK) return fail("Brak zgody na przechwytywanie dźwięku")
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projection = mpm.getMediaProjection(code, data).also {
                it.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() { stopEverything() }
                }, Handler(Looper.getMainLooper()))
            }
        }

        scope.launch {
            try {
                runPipeline(settings)
            } catch (e: Throwable) {
                Log.e(TAG, "pipeline", e)
                withContext(Dispatchers.Main) { fail(e.message ?: e.toString()) }
            }
        }
    }

    private suspend fun runPipeline(s: Settings) {
        if (!Models.isReady(this, s.model)) {
            Models.download(this, s.model) { status(it) }
            if (stopping) return
        }
        // Piper ma tylko polskie głosy – dla innych języków docelowych używamy systemowego TTS
        val usePiper = s.voice in Models.VOICES && s.targetLang == "pl"
        if (usePiper && !Models.piperReady(this, s.voice)) {
            Models.downloadVoice(this, s.voice) { status(it) }
            if (stopping) return
        }
        status("Ładuję modele…")
        val whisper = Models.whisper(this, s.model) ?: error("Brak modelu Whisper")
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val segmenter = SpeechSegmenter(Models.vad(this).absolutePath)
        val asr = Asr(whisper, s.srcLang, threads)
        val tr = TextTranslator(s.targetLang)
        val sp: Voice = if (usePiper)
            PiperVoice(this, Models.piperDir(this, s.voice), s.ttsRate, s.adaptiveRate)
        else
            SystemVoice(this, Locale.forLanguageTag(s.targetLang), s.ttsRate, s.adaptiveRate)
        speaker = sp
        try {
            if (s.srcLang != "auto") {
                status("Pobieram model tłumaczenia (tylko za pierwszym razem)…")
                tr.prepare(s.srcLang)
            }
            sp.init()?.let { error(it) }

            // Kolejka wypowiedzi: gdy ASR nie nadąża, najstarsze fragmenty wypadają
            val segments = Channel<FloatArray>(capacity = 3, onBufferOverflow = BufferOverflow.DROP_OLDEST)

            if (stopping) return               // użytkownik zatrzymał w trakcie ładowania
            val rec = AudioCapture.create(projection)
            capturing = true
            // Wątek nagrywania
            scope.launch(Dispatchers.IO) {
                val shorts = ShortArray(VAD_WINDOW)
                val floats = FloatArray(VAD_WINDOW)
                var muted = false
                try {
                    rec.startRecording()
                    while (isActive && capturing) {
                        val n = rec.read(shorts, 0, VAD_WINDOW, AudioRecord.READ_BLOCKING)
                        if (n < 0) break               // źródło zamknięte
                        if (n != VAD_WINDOW) continue
                        // Tryb mikrofonu: nie słuchamy, gdy sami mówimy (inaczej tłumaczylibyśmy siebie)
                        if (s.source == Source.MIC && sp.isSpeaking) {
                            if (!muted) { segmenter.reset(); muted = true }
                            continue
                        }
                        muted = false
                        for (i in 0 until VAD_WINDOW) floats[i] = shorts[i] / 32768f
                        for (seg in segmenter.feed(floats)) segments.trySend(seg)
                    }
                } finally {
                    runCatching { rec.stop() }
                    rec.release()
                    segments.close()
                }
            }

            status(if (s.source == Source.MIC) "Słucham mikrofonu…" else "Słucham dźwięku z telefonu…")

            // Rozpoznawanie → tłumaczenie → mowa (kończy się, gdy nagrywanie zamknie kanał)
            for (seg in segments) {
                if (!capturing) break
                val t0 = System.currentTimeMillis()
                val r = asr.transcribe(seg)
                if (r.text.isBlank()) continue
                val src = if (s.srcLang != "auto") s.srcLang else (r.lang ?: tr.detect(r.text) ?: "en")
                val out = try {
                    tr.translate(r.text, src)
                } catch (e: Exception) {
                    Log.w(TAG, "translate", e); r.text
                }
                if (!capturing) break
                sp.speak(out)
                Bus.lines.tryEmit(Line(r.text, out, src, System.currentTimeMillis() - t0))
            }
        } finally {
            // Obiekty natywne zwalniamy dopiero tutaj – nigdy w trakcie decode()
            capturing = false
            asr.release()
            segmenter.release()
            tr.close()
        }
    }

    private fun status(text: String) {
        Bus.status.value = text
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private fun fail(msg: String) {
        Bus.status.value = "Błąd: $msg"
        stopEverything(keepStatus = true)
    }

    private fun stopEverything(keepStatus: Boolean = false) {
        if (stopping) return
        stopping = true
        capturing = false             // pętla nagrywania i potok same się zakończą i posprzątają
        speaker?.shutdown(); speaker = null
        projection?.stop(); projection = null
        Bus.running.value = false
        if (!keepStatus) Bus.status.value = "Zatrzymany"
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopEverything()
        // nie anulujemy scope od razu – potok musi zwolnić obiekty natywne w finally;
        // kończy się sam w ciągu ~jednego zdania
        super.onDestroy()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Tłumaczenie", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TranslatorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Zatrzymaj", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val ACTION_START = "pl.jacek.tlumacz.START"
        const val ACTION_STOP = "pl.jacek.tlumacz.STOP"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        const val EXTRA_PROJECTION_CODE = "projection_code"
        private const val CHANNEL = "tlumacz"
        private const val NOTIF_ID = 1
        private const val TAG = "Tlumacz"
    }
}
