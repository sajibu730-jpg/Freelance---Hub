package com.freelancehub.app.data

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale

/**
 * Detects the message language and translates it to English on-device.
 * The source text is never returned to the message repository.
 * ML Kit downloads the required language model when it is first needed.
 */
object MessageTranslator {
    fun translateToEnglish(sourceText: String): String {
        val source = sourceText.trim()
        require(source.isNotEmpty()) { "Write a message before sending." }

        val identifier = LanguageIdentification.getClient()
        val languageTag = try {
            Tasks.await(identifier.identifyLanguage(source))
        } finally {
            identifier.close()
        }

        if (languageTag == "und") {
            // ML Kit can return "und" for very short, common English messages such as "Hi".
            // These are already English, so they can be sent without translation.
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
        ) {
            return source
        }

        val translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(sourceLanguage)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build()
        )

        return try {
            Tasks.await(
                translator.downloadModelIfNeeded(
                    DownloadConditions.Builder().build()
                )
            )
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
