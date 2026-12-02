package `in`.unsigned.keyboard.panels

import org.junit.Assert.assertEquals
import org.junit.Test

class EmojiHistoryTest {
    @Test fun usedEmojiMovesToTheFrontWithoutDuplicates() {
        var saved: String? = null
        for (emoji in listOf("😀", "👋🏽", "👩‍💻", "😀")) saved = EmojiHistory.used(saved, emoji)
        assertEquals(listOf("😀", "👩‍💻", "👋🏽"), EmojiHistory.recents(saved))
    }

    @Test fun recentsKeepOnlyTheNewestThirtyTwo() {
        var saved: String? = null
        for (n in 0 until 40) saved = EmojiHistory.used(saved, "e$n")
        val recents = EmojiHistory.recents(saved)
        assertEquals(EmojiHistory.MAX_RECENT, recents.size)
        assertEquals("e39", recents.first())
        assertEquals("e8", recents.last())
    }

    @Test fun pickedToneIsRememberedPerBaseAndPickingTheBaseForgetsIt() {
        var saved = EmojiHistory.withTone(null, "👋", "👋🏾")
        saved = EmojiHistory.withTone(saved, "👍", "👍🏻")
        assertEquals(mapOf("👋" to "👋🏾", "👍" to "👍🏻"), EmojiHistory.tones(saved))
        saved = EmojiHistory.withTone(saved, "👋", "👋")
        assertEquals(mapOf("👍" to "👍🏻"), EmojiHistory.tones(saved))
    }

    @Test fun malformedSavedTextIsIgnored() {
        assertEquals(emptyList<String>(), EmojiHistory.recents(""))
        assertEquals(emptyMap<String, String>(), EmojiHistory.tones("👋\n\t👋🏾\n👍\t"))
    }
}
