package `in`.unsigned.keyboard.panels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedMediaSearchTest {
    private val sampleCategories = listOf(
        KaomojiCategoryData("classic", listOf("Classic"), listOf(":-)", "<3", "</3", "T_T")),
        KaomojiCategoryData("happy", listOf("Happy"), listOf("(^▽^)", "(ﾉ◕ヮ◕)ﾉ*:・ﾟ✧")),
        KaomojiCategoryData("love", listOf("Love"), listOf("(♥ω♥)", "(´∀`)♡")),
        KaomojiCategoryData("angry", listOf("Angry"), listOf("(╯°□°)╯︵ ┻━┻", "(¬_¬)")),
        KaomojiCategoryData("playful", listOf("Playful"), listOf("¯\\_(ツ)_/¯", "(⌐■_■)")),
        KaomojiCategoryData("animals", listOf("Animals"), listOf("(=^･ω･^=)", "ʕ•ᴥ•ʔ")),
        KaomojiCategoryData("greeting", listOf("Greetings"), listOf("(^o^)/", "m(_ _)m")),
    )

    @Test fun findsIconicKaomojiByKeywordAndRanksExactFirst() {
        val shrug = KaomojiSearch.search(sampleCategories, "shrug")
        assertEquals(listOf("¯\\_(ツ)_/¯"), shrug.map { it.text })

        val flip = KaomojiSearch.search(sampleCategories, "tableflip")
        assertEquals(listOf("(╯°□°)╯︵ ┻━┻"), flip.map { it.text })

        val cat = KaomojiSearch.search(sampleCategories, "cat")
        assertEquals(listOf("(=^･ω･^=)"), cat.map { it.text })
    }

    @Test fun findsKaomojiByIndicKeywordsAndLiteralSymbols() {
        val namaste = KaomojiSearch.search(sampleCategories, "नमस्ते")
        assertTrue(namaste.any { it.text == "(^o^)/" })

        val loveBn = KaomojiSearch.search(sampleCategories, "ভালবাসা")
        assertTrue(loveBn.any { it.text == "(♥ω♥)" })

        val heart = KaomojiSearch.search(sampleCategories, "<3")
        assertEquals("<3", heart.first().text)

        val cry = KaomojiSearch.search(sampleCategories, "T_T")
        assertEquals("T_T", cry.first().text)
    }

    @Test fun multiTermQueriesRequireEveryTermAndBlankReturnsEmpty() {
        assertEquals(emptyList<MediaSearchResult>(), KaomojiSearch.search(sampleCategories, "   "))
        assertEquals(emptyList<MediaSearchResult>(), KaomojiSearch.search(sampleCategories, "cat tableflip"))
        val brokenHeart = KaomojiSearch.search(sampleCategories, "broken heart")
        assertEquals(listOf("</3"), brokenHeart.map { it.text })
    }

    @Test fun unifiedMergeInterleavesLeadEmojiAndKaomojiAndRespectsFilters() {
        val emoji = (1..10).map { MediaSearchResult(MediaResultKind.EMOJI, "e$it", "emoji $it") }
        val kaomoji = (1..6).map { MediaSearchResult(MediaResultKind.KAOMOJI, "k$it", "kaomoji $it") }

        val all = UnifiedMediaSearch.merge(emoji, kaomoji, MediaSearchFilter.ALL, limit = 16)
        assertEquals(
            listOf("e1", "e2", "e3", "e4", "e5", "e6", "k1", "k2", "k3", "k4", "e7", "e8", "e9", "e10", "k5", "k6"),
            all.map { it.text },
        )

        assertEquals(
            listOf("e1", "e2", "e3"),
            UnifiedMediaSearch.merge(emoji, kaomoji, MediaSearchFilter.EMOJI, limit = 3).map { it.text },
        )
        assertEquals(
            listOf("k1", "k2", "k3"),
            UnifiedMediaSearch.merge(emoji, kaomoji, MediaSearchFilter.KAOMOJI, limit = 3).map { it.text },
        )
        assertEquals(
            listOf("k1", "k2"),
            UnifiedMediaSearch.merge(emptyList(), kaomoji, MediaSearchFilter.ALL, limit = 2).map { it.text },
        )
    }
}
