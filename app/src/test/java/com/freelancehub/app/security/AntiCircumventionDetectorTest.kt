package com.freelancehub.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AntiCircumventionDetectorTest {
    @Test
    fun benignMarketplaceMessagesHaveNoSignals() {
        listOf(
            "Can you send the updated design?",
            "Let's discuss tomorrow.",
            "WhatsApp support is not available in my country.",
            "I need help with the platform payment page.",
            "The deadline is 2026-12-16.",
            "Our meeting date is 2026/12/16.",
            "Please email me the project brief through the app."
        ).forEach { message ->
            assertEquals(message, AntiCircumventionDetector.Level.NONE, AntiCircumventionDetector.analyze(message).level)
        }
    }

    @Test
    fun emailAddressProducesReminder() {
        val result = AntiCircumventionDetector.analyze("My email is worker@example.com")
        assertTrue(result.signals.contains(AntiCircumventionDetector.Signal.EMAIL_ADDRESS))
        assertEquals(AntiCircumventionDetector.Level.REMINDER, result.level)
    }

    @Test
    fun phoneNumberProducesReminder() {
        val result = AntiCircumventionDetector.analyze("Call me at +1 202 555 0147")
        assertTrue(result.signals.contains(AntiCircumventionDetector.Signal.PHONE_NUMBER))
        assertEquals(AntiCircumventionDetector.Level.REMINDER, result.level)
    }

    @Test
    fun externalMessagingHandleProducesReminder() {
        val result = AntiCircumventionDetector.analyze("Telegram: @freelancer_help")
        assertTrue(result.signals.contains(AntiCircumventionDetector.Signal.EXTERNAL_CONTACT_HANDLE))
        assertEquals(AntiCircumventionDetector.Level.REMINDER, result.level)
    }

    @Test
    fun explicitOffPlatformPaymentSuggestsReview() {
        val result = AntiCircumventionDetector.analyze("Please pay me directly outside the platform")
        assertTrue(result.signals.contains(AntiCircumventionDetector.Signal.EXTERNAL_PAYMENT_REQUEST))
        assertEquals(AntiCircumventionDetector.Level.REVIEW_SUGGESTED, result.level)
    }

    @Test
    fun movingWorkOutsidePlatformSuggestsReview() {
        val result = AntiCircumventionDetector.analyze("Let's move this project outside the platform")
        assertTrue(result.signals.contains(AntiCircumventionDetector.Signal.OFF_PLATFORM_WORK_REQUEST))
        assertEquals(AntiCircumventionDetector.Level.REVIEW_SUGGESTED, result.level)
    }

    @Test
    fun fullWidthDigitsAreNormalizedForPhoneDetection() {
        val result = AntiCircumventionDetector.analyze("Call me at ＋１ ２０２ ５５５ ０１４７")
        assertTrue(result.signals.contains(AntiCircumventionDetector.Signal.PHONE_NUMBER))
    }

    @Test
    fun dateDoesNotTriggerPhoneNumberReminder() {
        val result = AntiCircumventionDetector.analyze("The deadline is 2026-12-16.")
        assertFalse(result.signals.contains(AntiCircumventionDetector.Signal.PHONE_NUMBER))
        assertEquals(AntiCircumventionDetector.Level.NONE, result.level)
    }

    @Test
    fun arabicIndicDigitsAreNormalizedForPhoneDetection() {
        val result = AntiCircumventionDetector.analyze("Call me at +٩٧١ ٥٠ ١٢٣ ٤٥٦٧")
        assertTrue(result.signals.contains(AntiCircumventionDetector.Signal.PHONE_NUMBER))
    }

    @Test
    fun emptyMessageHasNoReminder() {
        val result = AntiCircumventionDetector.analyze("   ")
        assertFalse(result.shouldShowReminder)
        assertEquals(AntiCircumventionDetector.Level.NONE, result.level)
    }
}
