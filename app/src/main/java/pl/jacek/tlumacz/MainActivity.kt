package pl.jacek.tlumacz

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    // kod → nazwa. Whisper i ML Kit używają kodów ISO 639-1.
    private val srcLangs = linkedMapOf(
        "auto" to "Wykryj", "en" to "angielski", "de" to "niemiecki", "fr" to "francuski",
        "es" to "hiszpański", "it" to "włoski", "uk" to "ukraiński", "ru" to "rosyjski",
        "cs" to "czeski", "sk" to "słowacki", "nl" to "niderlandzki", "pt" to "portugalski",
        "sv" to "szwedzki", "ja" to "japoński", "ko" to "koreański", "zh" to "chiński", "pl" to "polski",
    )
    private val tgtLangs = srcLangs.filterKeys { it != "auto" }

    private lateinit var sourceGroup: RadioGroup
    private lateinit var srcSpinner: Spinner
    private lateinit var tgtSpinner: Spinner
    private lateinit var modelSpinner: Spinner
    private lateinit var voiceSpinner: Spinner
    private val voiceKeys = listOf("gosia", "darkman", "system")
    private val voiceNames = listOf(
        "Gosia — wbudowany, offline (kobieta)",
        "Darkman — wbudowany, offline (mężczyzna)",
        "Systemowy syntezator mowy",
    )
    private val modelNames = listOf(
        "tiny — ~100 MB, najszybszy", "base — ~160 MB, zalecany", "small — ~360 MB, najdokładniejszy"
    )
    private lateinit var rate: SeekBar
    private lateinit var rateLabel: TextView
    private lateinit var adaptive: CheckBox
    private lateinit var showOriginal: CheckBox
    private lateinit var startStop: Button
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var scroll: ScrollView

    private val log_ = SpannableStringBuilder()

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) startFlow()
        else status.text = "Bez dostępu do nagrywania aplikacja nie zadziała."
    }

    private val projectionRequest = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            launchService(currentSettings(), res.resultCode, res.data)
        } else status.text = "Anulowano zgodę na przechwytywanie dźwięku."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        sourceGroup = findViewById(R.id.sourceGroup)
        srcSpinner = findViewById(R.id.srcLang)
        tgtSpinner = findViewById(R.id.tgtLang)
        modelSpinner = findViewById(R.id.model)
        modelSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, modelNames)
        voiceSpinner = findViewById(R.id.voice)
        voiceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, voiceNames)
        rate = findViewById(R.id.rate)
        rateLabel = findViewById(R.id.rateLabel)
        adaptive = findViewById(R.id.adaptive)
        showOriginal = findViewById(R.id.showOriginal)
        startStop = findViewById(R.id.startStop)
        status = findViewById(R.id.status)
        log = findViewById(R.id.log)
        scroll = findViewById(R.id.scroll)

        srcSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, srcLangs.values.toList())
        tgtSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, tgtLangs.values.toList())

        // Prędkość 1.0× – 4.0× (SeekBar 0..30)
        rate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                rateLabel.text = "Prędkość czytania: %.1f×".format(rateValue())
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        applySettings(Settings.load(this))

        startStop.setOnClickListener {
            if (Bus.running.value) {
                startService(Intent(this, TranslatorService::class.java).setAction(TranslatorService.ACTION_STOP))
            } else {
                val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
                permissions.launch(needed.toTypedArray())
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Bus.running.collect { running ->
                    startStop.text = if (running) "Stop" else "Start"
                    setControlsEnabled(!running)
                } }
                launch { Bus.status.collect { status.text = it } }
                launch { Bus.lines.collect { appendLine(it) } }
            }
        }
    }

    private fun startFlow() {
        val s = currentSettings()
        s.save(this)
        if (s.source == Source.PLAYBACK) {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projectionRequest.launch(mpm.createScreenCaptureIntent())
        } else {
            launchService(s, null, null)
        }
    }

    private fun launchService(s: Settings, code: Int?, data: Intent?) {
        val i = s.toIntent(Intent(this, TranslatorService::class.java).setAction(TranslatorService.ACTION_START))
        if (code != null && data != null) {
            i.putExtra(TranslatorService.EXTRA_PROJECTION_CODE, code)
            i.putExtra(TranslatorService.EXTRA_PROJECTION_DATA, data)
        }
        log_.clear(); log.text = ""
        ContextCompat.startForegroundService(this, i)
    }

    private fun appendLine(l: Line) {
        if (showOriginal.isChecked && l.original != l.translated) {
            val start = log_.length
            log_.append("[${l.lang}] ${l.original}\n")
            log_.setSpan(ForegroundColorSpan(0xFF888888.toInt()), start, log_.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val start = log_.length
        log_.append(l.translated)
        log_.setSpan(StyleSpan(Typeface.BOLD), start, log_.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        log_.append("  (${l.ms} ms)\n\n")
        // trzymaj ostatnie ~20 kB tekstu
        if (log_.length > 20_000) log_.delete(0, log_.length - 15_000)
        log.text = log_
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun rateValue() = 1.0f + rate.progress / 10f

    private fun currentSettings() = Settings(
        source = if (sourceGroup.checkedRadioButtonId == R.id.srcMic) Source.MIC else Source.PLAYBACK,
        srcLang = srcLangs.keys.elementAt(srcSpinner.selectedItemPosition),
        targetLang = tgtLangs.keys.elementAt(tgtSpinner.selectedItemPosition),
        ttsRate = rateValue(),
        adaptiveRate = adaptive.isChecked,
        showOriginal = showOriginal.isChecked,
        model = Models.SIZES[modelSpinner.selectedItemPosition],
        voice = voiceKeys[voiceSpinner.selectedItemPosition],
    )

    private fun applySettings(s: Settings) {
        sourceGroup.check(if (s.source == Source.MIC) R.id.srcMic else R.id.srcPlayback)
        srcSpinner.setSelection(srcLangs.keys.indexOf(s.srcLang).coerceAtLeast(0))
        tgtSpinner.setSelection(tgtLangs.keys.indexOf(s.targetLang).coerceAtLeast(0))
        rate.progress = ((s.ttsRate - 1f) * 10).toInt().coerceIn(0, 30)
        rateLabel.text = "Prędkość czytania: %.1f×".format(rateValue())
        adaptive.isChecked = s.adaptiveRate
        showOriginal.isChecked = s.showOriginal
        modelSpinner.setSelection(Models.SIZES.indexOf(s.model).coerceAtLeast(0))
        voiceSpinner.setSelection(voiceKeys.indexOf(s.voice).coerceAtLeast(0))
    }

    private fun setControlsEnabled(enabled: Boolean) {
        for (i in 0 until sourceGroup.childCount) sourceGroup.getChildAt(i).isEnabled = enabled
        srcSpinner.isEnabled = enabled
        tgtSpinner.isEnabled = enabled
        rate.isEnabled = enabled
        adaptive.isEnabled = enabled
        modelSpinner.isEnabled = enabled
        voiceSpinner.isEnabled = enabled
    }
}
