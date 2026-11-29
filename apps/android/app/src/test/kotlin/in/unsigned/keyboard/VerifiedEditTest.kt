package `in`.unsigned.keyboard

import org.junit.Assert.*
import org.junit.Test

class VerifiedEditTest {
    @Test fun undoRequiresExactTextAndCursor() {
        val before = EditorSnapshot("a Teh suffix", 5, 5)
        val after = EditorSnapshot("a The  suffix", 6, 6)
        val undo = VerifiedEdit.create(before, after, "Teh", "The ", "Teh")!!
        assertEquals(4, undo.insertedLength)
        assertTrue(undo.matches(after))
        assertFalse(undo.matches(after.copy(start = 2, end = 2)))
        assertFalse(undo.matches(after.copy(text = "a The  changed")))
        assertFalse(undo.matches(after.copy(start = 4)))
        assertFalse(undo.matches(null))
        assertNull(VerifiedEdit.create(before, after, "other", "The ", "Teh"))
    }
}
