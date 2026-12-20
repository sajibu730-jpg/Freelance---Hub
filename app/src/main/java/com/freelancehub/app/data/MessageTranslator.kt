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
            // Translation is optional: never block delivery because a model is
            // unavailable or translation fails. Preserve and send the original.
            return source
        }
    }

    /**
     * Translate an English message into one of the 58 supported non-English
     * languages. Translation is performed on-device and the downloaded model
     * is released after each operation to avoid retaining 58 translator clients.
     */
    fun translateFromEnglish(sourceText: String, targetLanguageCode: String): String {
        val source = sourceText.trim()
        require(source.isNotEmpty()) { "There is no message text to translate." }
        val targetCode = targetLanguageCode.substringBefore('-').lowercase(Locale.ROOT)
        require(targetCode in supportedLanguageCodes && targetCode != "en") {
            "Choose one of the 58 supported languages."
        }
        val targetLanguage = TranslateLanguage.fromLanguageTag(targetCode)
            ?: throw IllegalArgumentException("This language is not available for translation.")
        val translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(targetLanguage)
                .build()
        )
        return try {
            Tasks.await(translator.downloadModelIfNeeded(DownloadConditions.Builder().build()))
            val translated = Tasks.await(translator.translate(source)).trim()
            check(translated.isNotEmpty()) { "Translation returned an empty result." }
            translated
        } finally {
            translator.close()
        }
    }

    /**
     * Keep emoji grapheme runs outside ML Kit translation. Translation models can
     * otherwise drop or rewrite emoji, especially when Bengali and emoji share a
     * message. Text segments are translated independently and emoji are restored
     * byte-for-byte in their original positions.
     */
    private val emojiRunRegex = Regex("[\\p{So}\\p{Sk}\\x{FE0F}\\x{200D}\\x{20E3}\\x{1F3FB}-\\x{1F3FF}\\x{1F1E6}-\\x{1F1FF}]+")

    fun translateToEnglish(sourceText: String): String {
        val source = sourceText.trim()
        require(source.isNotEmpty()) { "Write a message before sending." }

        val emojiRuns = emojiRunRegex.findAll(source).toList()
        if (emojiRuns.isEmpty()) return translatePlainTextToEnglish(source)

        val result = StringBuilder(source.length)
        var cursor = 0
        for (emoji in emojiRuns) {
            if (emoji.range.first > cursor) {
                result.append(translatePlainTextToEnglish(source.substring(cursor, emoji.range.first)))
            }
            result.append(emoji.value)
            cursor = emoji.range.last + 1
        }
        if (cursor < source.length) {
            result.append(translatePlainTextToEnglish(source.substring(cursor)))
        }
        return result.toString().trim()
    }

    private fun translatePlainTextToEnglish(source: String): String {
        if (source.isBlank()) return source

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
        } catch (_: Exception) {
            // Language detection is best-effort; never reject a valid message.
            return source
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

            // Short codes and abbreviations (for example BD or QRS) are valid
            // messages even when language identification returns "und".
            return source
        }

        // Normalize regional tags (for example, zh-Hans) to the supported
        // base language code before checking the translation catalogue.
        val normalizedLanguageTag = languageTag.substringBefore('-').lowercase(Locale.ROOT)
        if (normalizedLanguageTag !in supportedLanguageCodes) {
            // Unsupported language: send the original text unchanged.
            return source
        }

        val sourceLanguage = TranslateLanguage.fromLanguageTag(normalizedLanguageTag)
            ?: return source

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
            if (translated.isNotEmpty()) translated else source
        } catch (error: Exception) {
            // Keep the message send path available when on-device translation fails.
            source
        } finally {
            translator.close()
        }
    }
}
