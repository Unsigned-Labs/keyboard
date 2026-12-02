package `in`.unsigned.keyboard.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ArrowRowTest {
    private val letters = LayoutPage("letters", listOf(KeyRow(listOf(Key("q", "q")))))
    private val symbols = LayoutPage("symbols", listOf(KeyRow(listOf(Key("1", "1")))))
    private val layout = KeyboardLayout("t", "T", LayoutInput.LATIN, emptySet(), listOf(letters, symbols))

    @Test fun arrowRowIsAddedBelowTheLettersInLeftUpDownRightOrder() {
        val rows = layout.withArrowRow(true).pages[0].rows
        assertEquals(2, rows.size)
        assertEquals(listOf(KeyAction.ARROW, KeyAction.ARROW, KeyAction.ARROW, KeyAction.ARROW), rows[1].keys.map { it.action })
        assertEquals(listOf("left", "up", "down", "right"), rows[1].keys.map { it.target })
    }

    @Test fun otherPagesKeepTheirRows() {
        assertEquals(symbols, layout.withArrowRow(true).pages[1])
    }

    @Test fun offLeavesTheLayoutAlone() {
        assertSame(layout, layout.withArrowRow(false))
    }
}
