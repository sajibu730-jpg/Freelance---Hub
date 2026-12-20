package com.freelancehub.app

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Stable English labels for notification timestamps, with an injectable clock for tests. */
internal object NotificationTimeFormatter {
    fun format(
        createdAt: String,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault()
    ): String {
        if (createdAt.isBlank()) return "Time unavailable"
        return runCatching {
            val instant = runCatching { Instant.parse(createdAt) }
                .getOrElse { java.time.OffsetDateTime.parse(createdAt).toInstant() }
            val seconds = Duration.between(instant, now).seconds
            val notificationDate = instant.atZone(zone).toLocalDate()
            val currentDate = now.atZone(zone).toLocalDate()
            when {
                notificationDate != currentDate -> instant.atZone(zone).format(
                    DateTimeFormatter.ofPattern("dd - MM - yyyy", Locale.ROOT)
                )
                seconds < 0 -> "Just now"
                seconds < 60 -> "Just now"
                seconds < 3600 -> {
                    val minutes = seconds / 60
                    "$minutes ${if (minutes == 1L) "minute" else "minutes"} ago"
                }
                seconds < 86400 -> {
                    val hours = seconds / 3600
                    "$hours ${if (hours == 1L) "hour" else "hours"} ago"
                }
                else -> instant.atZone(zone).format(
                    DateTimeFormatter.ofPattern("dd - MM - yyyy", Locale.ROOT)
                )
            }
        }.getOrElse { createdAt }
    }
}
