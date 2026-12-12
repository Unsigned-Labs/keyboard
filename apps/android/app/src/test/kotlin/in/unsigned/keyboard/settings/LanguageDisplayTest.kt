package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.packs.InputMethodInfo
import `in`.unsigned.keyboard.registry.PackFacts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class LanguageDisplayTest {
    private val methods = listOf(
        InputMethodInfo("in.unsigned.input.bn.native", "Bengali · Letters", "BN", "bn_native", null, language = "bn", direct = true),
        InputMethodInfo("in.unsigned.input.bn.phonetic", "Bengali · Phonetic", "BN", "qwerty", "bn_scheme", language = "bn"),
        InputMethodInfo("in.unsigned.input.bn.latin", "Bengali · English letters", "BN", "qwerty", null, language = "bn"),
        InputMethodInfo("in.unsigned.input.en", "English · Letters", "EN", "qwerty", null, language = "en"),
        InputMethodInfo("in.unsigned.input.hi.phonetic", "Hindi · Phonetic", "HI", "qwerty", "hi_scheme", language = "hi"),
        InputMethodInfo("in.unsigned.input.as.phonetic", "Assamese · Phonetic", "AS", "qwerty", "as_scheme", language = "as"),
    )

    @Test
    fun languagesAreOneAlphabeticalListByEnglishName() {
        val groups = LanguageDisplay.groupMethods(methods, Locale.ENGLISH)
        assertEquals(listOf("Assamese", "Bengali", "English", "Hindi"), groups.map { it.displayName })
        assertEquals(listOf("অসমীয়া", "বাংলা", "", "हिन्दी"), groups.map { it.nativeName })
        assertEquals(listOf("Bengali · English letters", "Bengali · Phonetic", "Bengali · Letters"), groups[1].styles.map { it.styleName })
        assertEquals(groups.map { it.languageCode }, LanguageDisplay.groupMethods(methods.reversed(), Locale.ENGLISH).map { it.languageCode })
    }

    @Test
    fun formatsHomeSummary() {
        assertEquals("Assamese, Bengali, English, Hindi", LanguageDisplay.homeLanguageNames(methods, Locale.ENGLISH))
    }

    @Test
    fun aStyleHasThePackNameItHasEverywhere() {
        val bengali = listOf(
            InputMethodInfo("in.unsigned.input.bn.native", "Bengali · Jatiyo", "BN", "bn_native", null, language = "bn", direct = true),
            InputMethodInfo("in.unsigned.input.bn.probhat", "Bengali · Probhat", "BN", "bn_probhat", null, language = "bn", direct = true),
        )
        val group = LanguageDisplay.groupMethods(bengali, Locale.ENGLISH).single()
        assertEquals(listOf("Bengali · Jatiyo", "Bengali · Probhat"), group.styles.map { it.styleName })
    }

    @Test
    fun explicitScriptComesOnlyFromAScriptSubtag() {
        assertEquals("Latn", LanguageDisplay.explicitScript(listOf("hi-Latn")))
        assertEquals("Arab", LanguageDisplay.explicitScript(listOf("pa-Arab")))
        assertNull(LanguageDisplay.explicitScript(listOf("hi")))
        assertNull(LanguageDisplay.explicitScript(emptyList()))
    }

    @Test
    fun examplesComeFromTheManifestAndAStyleWithoutOneShowsNone() {
        fun method(id: String, manifest: String): InputMethodInfo {
            val facts = PackFacts.parse(JSONObject(manifest))
            return InputMethodInfo(
                id, id, "HI", "org.example.layout", facts.inputMethod?.transliteration, language = "hi",
                description = facts.description, example = facts.inputMethod?.example?.text,
            )
        }
        val phonetic = method(
            "org.example.input.phonetic",
            """{"description":"Type Hindi with English letters","input_method":{"layout":"org.example.layout","transliteration":"org.example.scheme","example":{"input":"namaste","output":"नमस्ते"}}}""",
        )
        val native = method("org.example.input.native", """{"input_method":{"layout":"org.example.layout","example":{"output":"क ख ग"}}}""")
        val plain = method("org.example.input.plain", """{"input_method":{"layout":"org.example.layout"}}""")

        val styles = LanguageDisplay.groupMethods(listOf(phonetic, native, plain), Locale.ENGLISH).single().styles.associateBy { it.method.id }
        assertEquals("namaste → नमस्ते", styles.getValue(phonetic.id).example)
        assertEquals("Type Hindi with English letters", styles.getValue(phonetic.id).method.description)
        assertEquals("क ख ग", styles.getValue(native.id).example)
        assertNull(styles.getValue(plain.id).example)
        assertNull(styles.getValue(plain.id).method.description)
    }
}
