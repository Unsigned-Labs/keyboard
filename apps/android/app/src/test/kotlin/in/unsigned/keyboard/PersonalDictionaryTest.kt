package `in`.unsigned.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonalDictionaryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun canonicallyEquivalentWordsAreStoredOnce() {
        val asBeng = WordScope.of("as", "Beng")!!
        val directory = folder.newFolder()
        val dictionary = PersonalDictionary(directory)
        assertTrue(dictionary.add(asBeng, "বড়"))
        assertFalse(dictionary.add(asBeng, "বড়"))
        assertEquals(listOf("বড়"), PersonalDictionary(directory).words(asBeng))
    }

    @Test fun removalAffectsOnlyTheExactLanguageAndScript() {
        val directory = folder.newFolder()
        val dictionary = PersonalDictionary(directory)
        val asBeng = WordScope.of("as", "Beng")!!
        val asLatn = WordScope.of("as", "Latn")!!
        val bnBeng = WordScope.of("bn", "Beng")!!
        listOf(asBeng, asLatn, bnBeng).forEach { dictionary.add(it, "example") }
        assertTrue(dictionary.remove(asBeng, "example"))
        val reopened = PersonalDictionary(directory)
        assertEquals(emptyList<String>(), reopened.words(asBeng))
        assertEquals(listOf("example"), reopened.words(asLatn))
        assertEquals(listOf("example"), reopened.words(bnBeng))
    }

    @Test fun englishPersonalCompletionPreservesTypedDefaultAndDeduplicates() {
        val personal = englishPersonalCandidates("cal", listOf("Calico", "Callisto", "tiger"))
        assertEquals(listOf("cal", "Calico", "Callisto", "calendar"),
            mergePersonalCandidates(listOf("cal", "calico", "calendar"), personal, 4, ignoreCase = true))
    }

    @Test fun phoneticPersonalCandidatesDoNotReplaceDefaultAndDeduplicateNfc() {
        assertEquals(listOf("কথা", "বড়", "kotha"),
            mergePersonalCandidates(listOf("কথা", "বড়", "kotha"), listOf("বড়"), 3))
    }
}
