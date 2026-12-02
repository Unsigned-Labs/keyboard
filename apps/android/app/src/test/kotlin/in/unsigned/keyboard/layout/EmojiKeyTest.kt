package `in`.unsigned.keyboard.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class EmojiKeyTest {
    private fun layout(vararg bottom: Key) = KeyboardLayout(
        "t", "T", LayoutInput.LATIN, emptySet(),
        listOf(LayoutPage("letters", listOf(KeyRow(listOf(Key("q", "q"))), KeyRow(bottom.toList()))))
    )

    private val space = Key("", action = KeyAction.SPACE, width = 4f)
    private val period = Key(".", ".")

    @Test fun emojiKeyFollowsTheSpaceBarWhichGivesUpOneUnit() {
        val row = layout(Key(",", ","), space, period).withEmojiKey(true).pages[0].rows[1]
        assertEquals(listOf(null, KeyAction.SPACE, KeyAction.EMOJI, null), row.keys.map { it.action })
        assertEquals(3f, row.keys[1].width)
        assertEquals(6f, row.units)
    }

    @Test fun offOrNarrowSpaceBarLeavesTheLayoutAlone() {
        val original = layout(space, period)
        assertSame(original, original.withEmojiKey(false))
        val narrow = layout(space.copy(width = 2f), period)
        assertEquals(narrow, narrow.withEmojiKey(true))
    }

    @Test fun addingTwiceKeepsOneEmojiKey() {
        val once = layout(space, period).withEmojiKey(true)
        assertEquals(once, once.withEmojiKey(true))
    }
}
