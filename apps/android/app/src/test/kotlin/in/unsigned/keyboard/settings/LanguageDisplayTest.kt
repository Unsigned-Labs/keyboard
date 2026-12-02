package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.packs.InputMethodInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class LanguageDisplayTest {
    private val methods = listOf(
        InputMethodInfo("in.unsigned.input.bn.native", "Bangla Native", "BN", "bn_native", null, language = "bn", direct = true),
        InputMethodInfo("in.unsigned.input.bn.phonetic", "Bangla Phonetic", "BN", "qwerty", "bn_scheme", language = "bn"),
        InputMethodInfo("in.unsigned.input.bn.latin", "Bangla Latin", "BN", "qwerty", null, language = "bn"),
        InputMethodInfo("in.unsigned.input.en", "English", "EN", "qwerty", null, language = "en"),
        InputMethodInfo("in.unsigned.input.hi.phonetic", "Hindi Phonetic", "HI", "qwerty", "hi_scheme", language = "hi"),
        InputMethodInfo("in.unsigned.input.as.phonetic", "Assamese Phonetic", "AS", "qwerty", "as_scheme", language = "as"),
    )

    @Test
    fun groupsLanguagesInPreferredOrderAndSortsStylesConsistently() {
        val groups = LanguageDisplay.groupMethods(methods, Locale.ENGLISH)
        assertEquals(listOf("English", "Hindi", "Assamese", "Bengali"), groups.map { it.displayName })
        assertEquals(listOf("", "हिन्दी", "অসমীয়া", "বাংলা"), groups.map { it.nativeName })
        assertEquals(listOf("Romanized", "Phonetic", "বাংলা keys"), groups[3].styles.map { it.styleName })
    }

    @Test
    fun formatsHomeSummaryAndCurrentStyleLabel() {
        assertEquals("English, Hindi, Assamese, Bengali · 6 styles", LanguageDisplay.homeLanguagesSummary(methods, Locale.ENGLISH))
        assertEquals("English · English letters", LanguageDisplay.currentStyleLabel(methods, methods[3], Locale.ENGLISH))
        assertEquals("Hindi · Phonetic", LanguageDisplay.currentStyleLabel(methods, methods[4], Locale.ENGLISH))
    }

    @Test
    fun disambiguatesMultipleNativeLayoutsInSameLanguage() {
        val dupNative = listOf(
            InputMethodInfo("in.unsigned.input.bn.native", "Default", "BN", "bn_native", null, language = "bn", direct = true),
            InputMethodInfo("in.unsigned.input.bn.probhat", "Probhat", "BN", "bn_probhat", null, language = "bn", direct = true),
        )
        val group = LanguageDisplay.groupMethods(dupNative, Locale.ENGLISH).single()
        assertEquals(listOf("বাংলা keys (Default)", "বাংলা keys (Probhat)"), group.styles.map { it.styleName })
    }
}
