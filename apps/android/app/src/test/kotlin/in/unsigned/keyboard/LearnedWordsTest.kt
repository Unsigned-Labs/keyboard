package `in`.unsigned.keyboard

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LearnedWordsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun learnedPairsPersistByLanguageAndScriptAndCanBeErased() {
        val latin = WordScope.of("en", "Latn")!!
        val indic = WordScope.of("as", "Beng")!!
        val directory = temp.root
        val store = LearnedWords(directory)
        store.record(latin, null, "Hello")
        store.record(latin, "HELLO", "World")
        store.record(latin, "hello", "World")
        store.record(indic, null, "ভাষা")
        store.record(indic, "ভাষা", "world")
        val reopened = LearnedWords(directory)
        assertEquals(listOf("world" to 2), reopened.followers(latin, "Hello"))
        assertEquals(listOf("ভাষা"), reopened.words(indic))
        reopened.remove(latin, "hello")
        assertTrue(reopened.followers(latin, "hello").isEmpty())
        reopened.clear()
        assertTrue(reopened.scopes().isEmpty())
    }
}
