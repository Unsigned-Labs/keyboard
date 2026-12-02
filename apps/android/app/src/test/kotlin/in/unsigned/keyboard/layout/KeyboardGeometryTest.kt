package `in`.unsigned.keyboard.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardGeometryTest {
    @Test fun oneHandedFramesUseOppositeEdges() {
        assertEquals(KeyboardFrame(0, 0, 750, 300), KeyboardGeometry.frame(1000, 300, KeyboardMode.LEFT))
        assertEquals(KeyboardFrame(250, 0, 750, 300), KeyboardGeometry.frame(1000, 300, KeyboardMode.RIGHT))
    }

    @Test fun floatingFrameIsBoundedAfterRotationOrBadSavedValues() {
        assertEquals(KeyboardFrame(300, 0, 700, 300), KeyboardGeometry.frame(1000, 600, KeyboardMode.FLOATING, 300, 70, 100, 0))
        val frame = KeyboardGeometry.frame(600, 200, KeyboardMode.FLOATING, 900, 200, -10, 200)
        assertEquals(KeyboardFrame(0, 0, 600, 200), frame)
    }

    @Test fun splitKeyNeverSpansTheCentreGap() {
        assertEquals(KeySpan(0f, 90f), KeyboardGeometry.splitSpan(0f, 100f, 1000f, 100f))
        assertEquals(KeySpan(550f, 640f), KeyboardGeometry.splitSpan(450f, 600f, 1000f, 100f))
        for (i in 0..9) {
            val span = KeyboardGeometry.splitSpan(i * 100f, (i + 1) * 100f, 1000f, 100f)
            assertTrue(span.right <= 450f || span.left >= 550f)
        }
    }

    @Test fun heightPercentIsClampedToUsableRange() {
        assertEquals(36, KeyboardGeometry.rowHeight(0))
        assertEquals(52, KeyboardGeometry.rowHeight(100))
        assertEquals(78, KeyboardGeometry.rowHeight(999))
    }
}
