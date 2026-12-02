package `in`.unsigned.keyboard.layout

import org.junit.Assert.*
import org.junit.Test

class DigitKeysTest {
    private fun layout(digits: List<String> = emptyList()) = KeyboardLayout(
        "test", "Test", LayoutInput.LATIN, emptySet(), listOf(
            LayoutPage("main", listOf(
                KeyRow(listOf(Key("⇧", action = KeyAction.SHIFT)) + "qwertyuiopx".map { Key(it.toString(), output = it.toString()) }
                    .mapIndexed { i, k -> if (i == 2) k.copy(longPress = listOf("é")) else k }),
                KeyRow(listOf(Key("a", output = "a")))
            )),
            LayoutPage("more", listOf(KeyRow(listOf(Key("b", output = "b")))))
        ), digits
    )

    @Test fun hintsGoOnTheFirstTenLetterKeysOfTheTopRow() {
        val top = layout().withDigits(numberRow = false, hints = true).pages[0].rows[0].keys
        assertEquals(emptyList<String>(), top[0].longPress)
        assertEquals(listOf("1"), top[1].longPress)
        assertEquals(listOf("3", "é"), top[3].longPress)
        assertEquals(listOf("0"), top[10].longPress)
        assertEquals(emptyList<String>(), top[11].longPress)
    }

    @Test fun scriptDigitsComeFirstWithLatinOnLongPress() {
        val bengali = "০১২৩৪৫৬৭৮৯".map(Char::toString)
        val hinted = layout(bengali).withDigits(numberRow = false, hints = true)
        assertEquals(listOf("১", "1"), hinted.pages[0].rows[0].keys[1].longPress)
        val row = layout(bengali).withDigits(numberRow = true, hints = true).pages[0].rows[0].keys
        assertEquals("১২৩৪৫৬৭৮৯০".map(Char::toString), row.map { it.output })
        assertEquals(listOf("0"), row[9].longPress)
    }

    @Test fun numberRowReplacesHintsAndLeavesOtherPagesAlone() {
        val withRow = layout().withDigits(numberRow = true, hints = true)
        assertEquals(3, withRow.pages[0].rows.size)
        assertEquals("1234567890".map(Char::toString), withRow.pages[0].rows[0].keys.map { it.output })
        assertEquals(listOf("é"), withRow.pages[0].rows[1].keys[3].longPress)
        assertEquals(layout().pages[1], withRow.pages[1])
        assertEquals(layout(), layout().withDigits(numberRow = false, hints = false))
    }
}
