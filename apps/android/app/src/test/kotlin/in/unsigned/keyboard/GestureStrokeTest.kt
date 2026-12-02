package `in`.unsigned.keyboard

import org.junit.Assert.*
import org.junit.Test

class GestureStrokeTest {
    @Test fun letter_drag_becomes_swipe_after_key_relative_threshold() {
        val stroke = GestureStroke(10f, 10f, 0, 40f, 1f, 300)
        assertFalse(stroke.add(20f, 12f, 50))
        assertTrue(stroke.add(60f, 20f, 100))
        assertEquals(listOf(10f, 20f, 60f), stroke.points.map { it.x })
    }
    @Test fun hold_then_drag_remains_long_press() {
        val stroke = GestureStroke(10f, 10f, 0, 40f, 1f, 300)
        assertFalse(stroke.add(60f, 20f, 301))
        assertFalse(stroke.add(100f, 20f, 350))
    }
    @Test fun taps_and_short_jitter_are_not_swipes() {
        val stroke = GestureStroke(10f, 10f, 0, 40f, 1f, 300)
        assertFalse(stroke.add(16f, 12f, 100))
        assertFalse(stroke.active)
    }
    @Test fun gesture_targets_use_active_output_and_exclude_shifted_symbols() {
        assertEquals("q", gestureLetter("Q"))
        assertEquals("z", gestureLetter("z"))
        assertNull(gestureLetter("!"))
        assertNull(gestureLetter("sh"))
        assertNull(gestureLetter(null))
    }
    @Test fun oversized_strokes_cancel_instead_of_committing_truncated_path() {
        val stroke = GestureStroke(10f, 10f, 0, 40f, 1f, 300)
        repeat(2049) { stroke.add(80f, 20f, it.toLong() + 1) }
        assertTrue(stroke.cancelled)
        assertFalse(stroke.active)
    }
    @Test fun gesture_separator_is_lazy_and_does_not_duplicate_existing_space() {
        assertEquals(" ", gestureSeparator("hello", true))
        assertEquals("", gestureSeparator("hello ", true))
        assertEquals("", gestureSeparator("", true))
        assertEquals("", gestureSeparator("(", false))
    }
}
