package com.freelancehub.app

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationTimeFormatterTest {
    private val now = Instant.parse("2026-12-20T08:00:00Z")
    private val utc = ZoneId.of("UTC")

    @Test fun recentTimeUsesEnglishJustNow() {
        assertEquals("Just now", NotificationTimeFormatter.format("2026-12-20T07:59:30Z", now, utc))
    }

    @Test fun oneMinuteUsesSingularEnglishUnit() {
        assertEquals("1 minute ago", NotificationTimeFormatter.format("2026-12-20T07:59:00Z", now, utc))
    }

    @Test fun multipleMinutesUsePluralEnglishUnit() {
        assertEquals("5 minutes ago", NotificationTimeFormatter.format("2026-12-20T07:55:00Z", now, utc))
    }

    @Test fun oneHourUsesSingularEnglishUnit() {
        assertEquals("1 hour ago", NotificationTimeFormatter.format("2026-12-20T07:00:00Z", now, utc))
    }

    @Test fun olderNotificationsKeepRequestedDateFormat() {
        assertEquals("19 - 12 - 2026", NotificationTimeFormatter.format("2026-12-19T23:00:00Z", now, utc))
    }

    @Test fun blankTimestampHasEnglishFallback() {
        assertEquals("Time unavailable", NotificationTimeFormatter.format(" ", now, utc))
    }
}
