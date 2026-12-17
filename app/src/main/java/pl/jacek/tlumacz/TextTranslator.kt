package pl.jacek.tlumacz

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await

/** Tłumaczenie na urządzeniu (ML Kit). Modele językowe (~30 MB) pobierają się raz. */
class TextTranslator(targetLang: String) {
    private val target = TranslateLanguage.fromLanguageTag(targetLang)
        ?: error("ML Kit nie obsługuje języka docelowego: $targetLang")
    private val langId = LanguageIdentification.getClient()
    private val translators = HashMap<String, Translator>()

    val targetCode: String get() = target

    suspend fun detect(text: String): String? {
        val tag = langId.identifyLanguage(text).await()
        return if (tag == "und") null else tag
    }

    /** Pobiera model dla pary języków z wyprzedzeniem (żeby pierwsze zdanie nie czekało). */
    suspend fun prepare(srcLang: String) {
        translatorFor(srcLang)
    }

    suspend fun translate(text: String, srcLang: String): String {
        val t = translatorFor(srcLang) ?: return text // ten sam język albo nieobsługiwany
        return t.translate(text).await()
    }

    private suspend fun translatorFor(srcLang: String): Translator? {
        val src = TranslateLanguage.fromLanguageTag(srcLang) ?: return null
        if (src == target) return null
        translators[src]?.let { return it }
        val t = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(target).build()
        )
        t.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        translators[src] = t
        return t
    }

    fun close() {
        translators.values.forEach { it.close() }
        langId.close()
    }
}
