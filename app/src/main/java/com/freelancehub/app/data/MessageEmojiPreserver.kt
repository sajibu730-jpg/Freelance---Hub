package com.freelancehub.app.data

/**
 * Keeps emoji sequences out of machine translation so reactions, flags,
 * skin tones, and joined family emoji survive message translation unchanged.
 */
internal object MessageEmojiPreserver {
    private val emojiRunRegex = Regex("[\\p{So}\\p{Sk}\\x{FE0F}\\x{200D}\\x{20E3}\\x{1F3FB}-\\x{1F3FF}\\x{1F1E6}-\\x{1F1FF}]+")

    fun translateSegments(source: String, translateText: (String) -> String): String {
        val emojiRuns = emojiRunRegex.findAll(source).toList()
        if (emojiRuns.isEmpty()) return translateText(source).trim()

        fun appendTextSegment(result: StringBuilder, segment: String) {
            if (segment.isBlank()) result.append(segment)
            else result.append(translateText(segment))
        }

        val result = StringBuilder(source.length)
        var cursor = 0
        for (emoji in emojiRuns) {
            if (emoji.range.first > cursor) {
                appendTextSegment(result, source.substring(cursor, emoji.range.first))
            }
            result.append(emoji.value)
            cursor = emoji.range.last + 1
        }
        if (cursor < source.length) {
            appendTextSegment(result, source.substring(cursor))
        }
        return result.toString().trim()
    }
}
