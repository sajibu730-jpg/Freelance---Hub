package com.freelancehub.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MessageEmojiPreserverTest {
    @Test
    fun keepsEmojiInOriginalOrderWhileTranslatingTextSegments() {
        val input = "হ্যালো 😀 বন্ধু ❤️"
        val output = MessageEmojiPreserver.translateSegments(input) { "[translated]" }
        assertEquals("[translated]😀[translated]❤️", output)
    }

    @Test
    fun preservesJoinedFamilyEmojiAndRegionalFlag() {
        val family = "👨‍👩‍👧‍👦"
        val flag = "🇦🇪"
        var translatedSegments = 0
        val output = MessageEmojiPreserver.translateSegments("Hello $family $flag") {
            translatedSegments += 1
            it.uppercase()
        }
        assertEquals("HELLO $family $flag", output)
        assertEquals(1, translatedSegments)
    }

    @Test
    fun emojiOnlyMessageDoesNotInvokeTranslator() {
        var translatorCalled = false
        val input = "😀❤️👍"
        val output = MessageEmojiPreserver.translateSegments(input) {
            translatorCalled = true
            "changed"
        }
        assertEquals(input, output)
        assertFalse(translatorCalled)
    }
}
