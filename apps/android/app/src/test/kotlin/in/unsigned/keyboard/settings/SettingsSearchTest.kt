package `in`.unsigned.keyboard.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsSearchTest {
    private val rows = listOf(
        SettingsSearchEntry("configure", "keyboard_mode", "Keyboard mode", "Floating Split"),
        SettingsSearchEntry("resources", "pack:org.example.bn", "বাংলা Probhat", "Keyboard layout"),
        SettingsSearchEntry("configure", "input_method", "Current typing style", "Hindi · Native")
    )

    @Test fun everyQueryTermMustMatchWithoutChangingTheExactTarget() {
        assertEquals(listOf(rows[0]), SettingsSearch.match(rows, "  FLOATING keyboard "))
        assertEquals(emptyList<SettingsSearchEntry>(), SettingsSearch.match(rows, "floating hindi"))
    }
    @Test fun dynamicUnicodeNamesCanBeFound() {
        assertEquals(listOf(rows[1]), SettingsSearch.match(rows, "বাংলা"))
        assertEquals(listOf(rows[2]), SettingsSearch.match(rows, "native"))
    }
    @Test fun blankQueryListsNoResults() {
        assertEquals(emptyList<SettingsSearchEntry>(), SettingsSearch.match(rows, "   "))
    }
}
