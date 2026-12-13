package com.freelancehub.app.data

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale

/**
 * Translates messages to English on-device.
 *
 * ML Kit's documented translation set contains 59 languages including English
 * (58 source languages can therefore be translated into English). Models are
 * downloaded on demand and message text is processed on the device.
 */
object MessageTranslator {
    /**
     * BCP-47 language codes in Google's documented ML Kit translation support
     * list. Keep this in sync with Google's official language support page.
     */
    val supportedLanguageCodes: Set<String> = setOf(
        "af", "ar", "be", "bg", "bn", "ca", "cs", "cy", "da", "de",
        "el", "en", "eo", "es", "et", "fa", "fi", "fr", "ga", "gl",
        "gu", "he", "hi", "hr", "ht", "hu", "id", "is", "it", "ja",
        "ka", "kn", "ko", "lt", "lv", "mk", "mr", "ms", "mt", "nl",
        "no", "pl", "pt", "ro", "ru", "sk", "sl", "sq", "sv", "sw",
        "ta", "te", "th", "tl", "tr", "uk", "ur", "vi", "zh"
    )

    /** Number of non-English source languages supported for translation to English. */
    val supportedSourceLanguageCount: Int
        get() = supportedLanguageCodes.size - 1

    @Volatile private var bengaliTranslator: Translator? = null
    @Volatile private var bengaliModelReady = false
    @Volatile private var bengaliPreparationStarted = false
    private val translatorLock = Any()

    /**
     * Start downloading the Bengali model once and retain the translator for
     * subsequent sends. Do not close it after preparation: the same instance
     * is reused when the user taps Send.
     */
    fun prepareForBengali() {
        if (bengaliPreparationStarted) return
        synchronized(translatorLock) {
            if (bengaliPreparationStarted) return
            bengaliPreparationStarted = true
            val translator = getBengaliTranslatorLocked()
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener { bengaliModelReady = true }
                .addOnFailureListener { bengaliModelReady = false }
        }
    }

    private fun getBengaliTranslatorLocked(): Translator {
        bengaliTranslator?.let { return it }
        return Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.BENGALI)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build()
        ).also { bengaliTranslator = it }
    }

    private fun translateBengali(source: String): String {
        val translator = synchronized(translatorLock) { getBengaliTranslatorLocked() }
        try {
            if (!bengaliModelReady) {
                Tasks.await(translator.downloadModelIfNeeded(DownloadConditions.Builder().build()))
                bengaliModelReady = true
            }
            val translated = Tasks.await(translator.translate(source)).trim()
            check(translated.isNotEmpty()) {
                "English translation returned an empty result. The message was not sent."
            }
            return translated
        } catch (error: Exception) {
            throw IllegalStateException(
                "Could not translate this message to English. Check your internet connection and try again. The message was not sent.",
                error
            )
        }
    }

    fun translateToEnglish(sourceText: String): String {
        val source = sourceText.trim()
        require(source.isNotEmpty()) { "Write a message before sending." }

        // Bengali messages bypass language identification entirely.
        if (Regex("[\\u0980-\\u09FF]").containsMatchIn(source)) {
            return translateBengali(source)
        }

        val detectionText = source
            .replace(Regex("[\\p{So}\\p{Sk}\\x{FE0F}\\x{200D}\\x{1F3FB}-\\x{1F3FF}\\x{1F1E6}-\\x{1F1FF}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (detectionText.isEmpty()) return source

        val identifier = LanguageIdentification.getClient()
        val languageTag = try {
            Tasks.await(identifier.identifyLanguage(detectionText))
        } finally {
            identifier.close()
        }

        if (languageTag == "und") {
            val shortEnglishMessages = setOf(
                "hi", "hello", "hey", "hiya", "howdy",
                "good morning", "good afternoon", "good evening",
                "good night", "thanks", "thank you", "thx",
                "ok", "okay", "yes", "no", "sure",
                "welcome", "bye", "goodbye", "see you"
            )
            val normalized = source.lowercase(Locale.ROOT)
                .replace(Regex("[.!?,]+$"), "")
                .trim()
            if (normalized in shortEnglishMessages) return source

            throw IllegalStateException(
                "We couldn't identify the message language. Please add a few more words and try again."
            )
        }

        // Normalize regional tags (for example, zh-Hans) to the supported
        // base language code before checking the translation catalogue.
        val normalizedLanguageTag = languageTag.substringBefore('-').lowercase(Locale.ROOT)
        if (normalizedLanguageTag !in supportedLanguageCodes) {
            throw IllegalStateException(
                "This language is not in the on-device translation list yet. The message was not sent."
            )
        }

        val sourceLanguage = TranslateLanguage.fromLanguageTag(normalizedLanguageTag)
            ?: throw IllegalStateException(
                "Translation to English is not available for this language on this device yet."
            )

        if (sourceLanguage == TranslateLanguage.ENGLISH) return source

        val translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(sourceLanguage)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build()
        )

        return try {
            Tasks.await(translator.downloadModelIfNeeded(DownloadConditions.Builder().build()))
            val translated = Tasks.await(translator.translate(source)).trim()
            check(translated.isNotEmpty()) {
                "English translation returned an empty result. The message was not sent."
            }
            translated
        } catch (error: Exception) {
            throw IllegalStateException(
                "Could not translate this message to English. Check your internet connection and try again. The message was not sent.",
                error
            )
        } finally {
            translator.close()
        }
    }
}
