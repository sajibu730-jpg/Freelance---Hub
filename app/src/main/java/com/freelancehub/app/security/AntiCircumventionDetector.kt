package com.freelancehub.app.security

import java.text.Normalizer

/**
 * Conservative client-side signal detector for marketplace messages.
 *
 * This is a warning/review aid, never a message ban or a moderation decision.
 * The server remains authoritative and must independently validate all actions.
 */
object AntiCircumventionDetector {
    enum class Signal {
        PHONE_NUMBER,
        EMAIL_ADDRESS,
        EXTERNAL_CONTACT_HANDLE,
        EXTERNAL_PAYMENT_REQUEST,
        OFF_PLATFORM_WORK_REQUEST
    }

    enum class Level { NONE, REMINDER, REVIEW_SUGGESTED }

    data class Assessment(
        val signals: Set<Signal>,
        val level: Level
    ) {
        val shouldShowReminder: Boolean get() = level != Level.NONE
        val shouldSuggestReview: Boolean get() = level == Level.REVIEW_SUGGESTED
    }

    private val emailPattern = Regex(
        "(?i)\\b[A-Z0-9._%+-]{1,64}@[A-Z0-9.-]+\\.[A-Z]{2,}\\b"
    )
    private val phonePattern = Regex(
        "(?<![A-Z0-9])(?:\\+?\\d[\\d().\\s-]{6,}\\d)(?![A-Z0-9])"
    )
    private val dateOnlyPattern = Regex(
        "(?i)\\s*(?:19|20)\\d{2}[-/.](?:0?[1-9]|1[0-2])[-/.](?:0?[1-9]|[12]\\d|3[01])\\s*"
    )
    private val handlePattern = Regex(
        "(?i)(?:telegram|tg|whatsapp|wa\\.me|wechat|signal)\\s*[:：@/]\\s*@?[a-z0-9_.+/-]{3,}"
    )
    private val paymentPattern = Regex(
        "(?i)\\b(?:pay|payment|send|transfer)\\b.{0,45}\\b(?:outside|off[- ]platform|direct|paypal|wise|western union|bank transfer|crypto|usdt|bitcoin)\\b|" +
            "\\b(?:paypal|wise|western union|usdt|bitcoin)\\b.{0,45}\\b(?:pay|payment|send|transfer|outside|direct)\\b"
    )
    private val offPlatformPattern = Regex(
        "(?i)\\b(?:take|move|continue|do|handle)\\b.{0,55}\\b(?:work|job|project|payment|deal)\\b.{0,35}\\b(?:outside|off[- ]platform|privately|directly)\\b|" +
            "\\b(?:outside|off[- ]platform|privately|directly)\\b.{0,35}\\b(?:work|job|project|payment|deal)\\b"
    )

    fun analyze(message: String): Assessment {
        val normalized = normalizeForDetection(message)
        if (normalized.isBlank()) return Assessment(emptySet(), Level.NONE)

        val signals = linkedSetOf<Signal>()
        if (emailPattern.containsMatchIn(normalized)) signals += Signal.EMAIL_ADDRESS
        val containsPhoneNumber = phonePattern.findAll(normalized).any { match ->
            val candidate = match.value.trim()
            !dateOnlyPattern.matches(candidate) && candidate.count { it.isDigit() } >= 7
        }
        if (containsPhoneNumber) signals += Signal.PHONE_NUMBER
        if (handlePattern.containsMatchIn(normalized)) signals += Signal.EXTERNAL_CONTACT_HANDLE
        if (paymentPattern.containsMatchIn(normalized)) signals += Signal.EXTERNAL_PAYMENT_REQUEST
        if (offPlatformPattern.containsMatchIn(normalized)) signals += Signal.OFF_PLATFORM_WORK_REQUEST

        val level = when {
            signals.isEmpty() -> Level.NONE
            Signal.EXTERNAL_PAYMENT_REQUEST in signals ||
                Signal.OFF_PLATFORM_WORK_REQUEST in signals -> Level.REVIEW_SUGGESTED
            else -> Level.REMINDER
        }
        return Assessment(signals, level)
    }

    private fun normalizeForDetection(input: String): String {
        val unicodeNormalized = Normalizer.normalize(input, Normalizer.Form.NFKC)
        val asciiDigits = buildString(unicodeNormalized.length) {
            unicodeNormalized.forEach { char ->
                val digit = Character.digit(char, 10)
                append(if (digit >= 0) ('0'.code + digit).toChar() else char)
            }
        }
        return asciiDigits.lowercase()
    }
}
