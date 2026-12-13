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
 * Translates messages to English on-device. Bengali is detected directly so
 * sending Bengali does not wait for a separate language-identification request.
 */
object MessageTranslator {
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

        val sourceLanguage = TranslateLanguage.fromLanguageTag(languageTag)
            ?: throw IllegalStateException(
                "Translation to English is not available for this language on this device yet."
            )

        if (sourceLanguage == TranslateLanguage.ENGLISH ||
            languageTag.lowercase(Locale.ROOT).startsWith("en")
        ) return source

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
