package pl.jacek.tlumacz

import android.content.Context
import android.content.Intent

enum class Source { MIC, PLAYBACK }

/** Ustawienia jednej sesji tłumaczenia. */
data class Settings(
    val source: Source = Source.PLAYBACK,
    /** Kod ISO 639-1 albo "auto". */
    val srcLang: String = "auto",
    val targetLang: String = "pl",
    /** 1.0 = normalna prędkość mowy. */
    val ttsRate: Float = 1.8f,
    /** Przyspieszaj czytanie, gdy zbiera się kolejka zdań. */
    val adaptiveRate: Boolean = true,
    /** Pokazuj i czytaj tylko tłumaczenie (bez oryginału w logu). */
    val showOriginal: Boolean = true,
    /** Rozmiar Whispera: tiny / base / small. */
    val model: String = "base",
    /** "gosia", "darkman" (Piper, wbudowane, tylko polski) albo "system". */
    val voice: String = "gosia",
) {
    fun toIntent(i: Intent): Intent = i
        .putExtra("source", source.name)
        .putExtra("src", srcLang)
        .putExtra("tgt", targetLang)
        .putExtra("rate", ttsRate)
        .putExtra("adaptive", adaptiveRate)
        .putExtra("orig", showOriginal)
        .putExtra("model", model)
        .putExtra("voice", voice)

    fun save(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("source", source.name)
            .putString("src", srcLang)
            .putString("tgt", targetLang)
            .putFloat("rate", ttsRate)
            .putBoolean("adaptive", adaptiveRate)
            .putBoolean("orig", showOriginal)
            .putString("model", model)
            .putString("voice", voice)
            .apply()
    }

    companion object {
        private const val PREFS = "settings"

        fun fromIntent(i: Intent) = Settings(
            source = Source.valueOf(i.getStringExtra("source") ?: Source.PLAYBACK.name),
            srcLang = i.getStringExtra("src") ?: "auto",
            targetLang = i.getStringExtra("tgt") ?: "pl",
            ttsRate = i.getFloatExtra("rate", 1.8f),
            adaptiveRate = i.getBooleanExtra("adaptive", true),
            showOriginal = i.getBooleanExtra("orig", true),
            model = i.getStringExtra("model") ?: "base",
            voice = i.getStringExtra("voice") ?: "gosia",
        )

        fun load(ctx: Context): Settings {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return Settings(
                source = Source.valueOf(p.getString("source", Source.PLAYBACK.name)!!),
                srcLang = p.getString("src", "auto")!!,
                targetLang = p.getString("tgt", "pl")!!,
                ttsRate = p.getFloat("rate", 1.8f),
                adaptiveRate = p.getBoolean("adaptive", true),
                showOriginal = p.getBoolean("orig", true),
                model = p.getString("model", "base")!!,
                voice = p.getString("voice", "gosia")!!,
            )
        }
    }
}
