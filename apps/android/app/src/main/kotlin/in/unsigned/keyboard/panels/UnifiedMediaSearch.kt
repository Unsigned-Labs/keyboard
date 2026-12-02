package `in`.unsigned.keyboard.panels

import java.text.Normalizer
import java.util.Locale

internal enum class MediaSearchFilter { ALL, EMOJI, KAOMOJI }

internal enum class MediaResultKind { EMOJI, KAOMOJI }

internal data class MediaSearchResult(
    val kind: MediaResultKind,
    val text: String,
    val label: String,
)

internal data class KaomojiCategoryData(
    val id: String,
    val names: List<String>,
    val items: List<String>,
)

/**
 * Offline keyword and literal search over installed kaomoji packs (no network, no GIFs/stickers).
 * Mirrors core/src/emoji.rs folding: trim, NFC, lowercase, curly apostrophe normalized.
 */
internal object KaomojiSearch {
    private val WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")

    fun fold(text: String): String =
        Normalizer.normalize(text.trim(), Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .replace('’', '\'')

    fun search(
        categories: List<KaomojiCategoryData>,
        query: String,
        limit: Int = 32,
    ): List<MediaSearchResult> {
        val folded = fold(query)
        if (folded.isEmpty() || limit <= 0) return emptyList()
        val rawTerms = folded.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val wordTerms = WORD_SPLIT.split(folded).filter { it.isNotEmpty() }
        val terms = if (wordTerms.isNotEmpty()) wordTerms else rawTerms

        data class Scored(val result: MediaSearchResult, val score: Int, val order: Int)
        val matches = mutableListOf<Scored>()
        var order = 0

        for (category in categories) {
            val categoryTexts = buildList {
                add(fold(category.id))
                category.names.forEach { n -> fold(n).takeIf { it.isNotEmpty() }?.let(::add) }
                CATEGORY_KEYWORDS[category.id]?.forEach(::add)
            }
            val categoryLabel = category.names.firstOrNull()?.takeIf { it.isNotBlank() } ?: category.id

            for (item in category.items) {
                val foldedItem = fold(item)
                val itemKeywords = ITEM_KEYWORDS[item].orEmpty()
                val score = scoreItem(folded, terms, rawTerms, foldedItem, itemKeywords, categoryTexts)
                if (score > 0) {
                    val desc = itemKeywords.firstOrNull()?.let { "$it, $item" } ?: "$categoryLabel, $item"
                    matches += Scored(MediaSearchResult(MediaResultKind.KAOMOJI, item, desc), score, order)
                }
                order++
            }
        }

        return matches
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.order })
            .take(limit)
            .map { it.result }
    }

    private fun scoreItem(
        query: String,
        terms: List<String>,
        rawTerms: List<String>,
        foldedItem: String,
        itemKeywords: List<String>,
        categoryTexts: List<String>,
    ): Int {
        if (foldedItem == query) return 12_000
        if (itemKeywords.any { it == query }) return 10_000
        if (foldedItem.contains(query) && query.length >= 2 && rawTerms.size == 1 && !query.all { it.isLetterOrDigit() }) {
            return 9_500
        }
        if (categoryTexts.any { it == query }) return 8_000

        var total = 0
        for (term in terms) {
            var best = 0
            if (foldedItem.contains(term) && !term.all { it.isLetterOrDigit() }) {
                best = maxOf(best, 500)
            }
            for (kw in itemKeywords) {
                best = maxOf(best, matchText(kw, term, weight = 400))
            }
            for (cat in categoryTexts) {
                best = maxOf(best, matchText(cat, term, weight = 250))
            }
            if (best == 0) return 0
            total += best
        }
        return total
    }

    private fun matchText(text: String, term: String, weight: Int): Int {
        if (text == term) return weight * 3
        val words = WORD_SPLIT.split(text).filter { it.isNotEmpty() }
        var best = 0
        for (w in words) {
            if (w == term) best = maxOf(best, weight * 3)
            else if (w.startsWith(term)) best = maxOf(best, weight * 2)
        }
        if (best == 0 && term.length >= 3 && text.contains(term)) {
            best = weight
        }
        return best
    }

    /** Multilingual & English semantic keywords per kaomoji category id. */
    private val CATEGORY_KEYWORDS: Map<String, List<String>> = mapOf(
        "classic" to listOf("classic", "emoticon", "ascii", "retro", "face", "smiley", "smile", "clásico"),
        "happy" to listOf("happy", "smile", "joy", "cheerful", "glad", "yay", "laugh", "grin", "excited", "खुश", "ख़ुश", "आनंद", "খুশি", "আনন্দ", "সুখী"),
        "love" to listOf("love", "heart", "kiss", "romance", "cute", "crush", "adore", "affection", "प्यार", "दिल", "प्रेम", "ভালবাসা", "ভালপোৱা", "হৃদয়"),
        "hug" to listOf("hug", "cuddle", "embrace", "comfort", "warm", "hold", "गले", "आलिंगन", "আলিঙ্গন", "সাৱটি"),
        "sad" to listOf("sad", "cry", "tears", "upset", "sorry", "depressed", "lonely", "weep", "दुख", "दुखी", "रो", "দুখ", "কান্না", "মন খারাপ"),
        "angry" to listOf("angry", "mad", "rage", "furious", "annoyed", "grumpy", "upset", "frustrated", "गुस्सा", "नाराज", "রাগ", "খং", "ক্রোধ"),
        "surprise" to listOf("surprise", "shock", "shocked", "wow", "omg", "amazed", "astonished", "startled", "हैरान", "आश्चर्य", "অবাক", "আচৰিত"),
        "playful" to listOf("playful", "smug", "cheeky", "tease", "fun", "cool", "wink", "mischief", "dance", "शरारती", "मजा", "দুষ্টু", "ধেমালি"),
        "animals" to listOf("animal", "animals", "pet", "cute", "creature", "जानवर", "पशु", "প্রাণী", "জন্তু"),
        "greeting" to listOf("greeting", "greetings", "hello", "hi", "hey", "wave", "bye", "goodbye", "welcome", "namaste", "नमस्ते", "হ্যালো", "নমস্কাৰ", "নমস্কার", "বিদায়"),
    )

    /** Specific keywords for iconic kaomoji items so direct queries rank them first. */
    private val ITEM_KEYWORDS: Map<String, List<String>> = mapOf(
        ":-)" to listOf("smile", "happy", "classic"),
        ":)" to listOf("smile", "happy", "classic"),
        ";-)" to listOf("wink", "flirt", "playful"),
        ":-D" to listOf("grin", "laugh", "big smile", "happy"),
        "xD" to listOf("laugh", "lol", "rofl", "funny", "haha"),
        ":-P" to listOf("tongue", "silly", "playful", "blep"),
        ":-(" to listOf("frown", "sad", "unhappy"),
        ":'(" to listOf("cry", "tear", "sad"),
        ":-O" to listOf("surprised", "gasp", "shock", "wow"),
        ":-|" to listOf("neutral", "meh", "blank", "straight face"),
        ":-/" to listOf("unsure", "skeptical", "confused", "meh"),
        ":-*" to listOf("kiss", "love", "smooch"),
        "<3" to listOf("heart", "love"),
        "</3" to listOf("broken heart", "heartbreak", "sad"),
        "B-)" to listOf("cool", "sunglasses", "shades"),
        "8-)" to listOf("glasses", "cool", "nerd"),
        "O:-)" to listOf("angel", "innocent", "halo"),
        ">:-(" to listOf("angry", "mad", "grumpy"),
        ":-S" to listOf("confused", "awkward", "worried"),
        "^_^" to listOf("happy", "smile", "cute"),
        "-_-" to listOf("annoyed", "unimpressed", "tired", "meh"),
        "o_O" to listOf("confused", "what", "surprised", "raised eyebrow"),
        "T_T" to listOf("cry", "crying", "sad", "tears"),
        "^^;" to listOf("sweat", "nervous", "awkward", "embarrassed"),
        "(ﾉ◕ヮ◕)ﾉ*:・ﾟ✧" to listOf("sparkle", "magic", "celebrate", "excited", "star"),
        "＼(^o^)／" to listOf("yay", "hooray", "celebrate", "cheer"),
        "(╥﹏╥)" to listOf("cry", "sobbing", "tears", "sad"),
        "(T_T)" to listOf("cry", "tears", "sad"),
        "(;_;)" to listOf("cry", "tears", "sad"),
        "(ಥ﹏ಥ)" to listOf("cry", "tears", "emotional"),
        "(ノಠ益ಠ)ノ彡┻━┻" to listOf("tableflip", "flip table", "table", "rage", "angry"),
        "(╯°□°)╯︵ ┻━┻" to listOf("tableflip", "flip table", "table", "rage", "angry"),
        "(¬_¬)" to listOf("side eye", "annoyed", "skeptical", "disapprove"),
        "(ಠ_ಠ)" to listOf("disapprove", "stare", "glare", "look of disapproval"),
        "(^_-)" to listOf("wink", "playful"),
        "( ͡° ͜ʖ ͡°)" to listOf("lenny", "smirk", "smug", "cheeky"),
        "┌(・。・)┘♪" to listOf("dance", "music", "party", "groove"),
        "♪ヽ(^^ヽ)♪" to listOf("dance", "music", "sing", "happy"),
        "(☞ﾟヮﾟ)☞" to listOf("point", "finger guns", "ayy", "cool"),
        "¯\\_(ツ)_/¯" to listOf("shrug", "idk", "dunno", "whatever", "meh"),
        "(⌐■_■)" to listOf("deal with it", "sunglasses", "cool", "shades"),
        "(=^･ω･^=)" to listOf("cat", "kitty", "meow", "kitten", "बिल्ली", "বিড়াল", "মেকুৰী"),
        "(=①ω①=)" to listOf("cat", "kitty", "meow"),
        "ʕ•ᴥ•ʔ" to listOf("bear", "teddy", "cute", "भालू", "ভালুক"),
        "ʕ ·ᴥ·ʔ" to listOf("bear", "cute"),
        "(U・ᴥ・U)" to listOf("dog", "puppy", "woof", "कुत्ता", "কুকুর", "কুকুৰ"),
        "▼・ᴥ・▼" to listOf("dog", "puppy", "woof"),
        "(•ㅅ•)" to listOf("bunny", "rabbit", "cute"),
        "/ᐠ｡ꞈ｡ᐟ\\" to listOf("cat", "kitty", "meow"),
        "( ･ω･)" to listOf("hamster", "cute", "animal"),
        "(°)#))<<" to listOf("fish", "swim", "मछली", "মাছ"),
        "~>°)~~~" to listOf("fish", "swim"),
        "<・ )))><<" to listOf("fish", "swim"),
        "m(_ _)m" to listOf("bow", "sorry", "apologize", "thanks", "please", "respect"),
        "(シ_ _)シ" to listOf("bow", "respect", "thanks", "apologize"),
        "(^o^)/" to listOf("wave", "hello", "hi", "bye"),
        "(^_^)/~~" to listOf("bye", "goodbye", "wave"),
    )
}

/** Merges emoji and kaomoji results into a single strip according to the active filter. */
internal object UnifiedMediaSearch {
    private const val LEAD_EMOJI = 6
    private const val LEAD_KAOMOJI = 4

    fun merge(
        emoji: List<MediaSearchResult>,
        kaomoji: List<MediaSearchResult>,
        filter: MediaSearchFilter,
        limit: Int = 80,
    ): List<MediaSearchResult> {
        if (limit <= 0) return emptyList()
        return when (filter) {
            MediaSearchFilter.EMOJI -> emoji.take(limit)
            MediaSearchFilter.KAOMOJI -> kaomoji.take(limit)
            MediaSearchFilter.ALL -> {
                if (emoji.isEmpty()) return kaomoji.take(limit)
                if (kaomoji.isEmpty()) return emoji.take(limit)
                val out = ArrayList<MediaSearchResult>(minOf(limit, emoji.size + kaomoji.size))
                val leadEmoji = emoji.take(LEAD_EMOJI)
                val leadKaomoji = kaomoji.take(LEAD_KAOMOJI)
                out.addAll(leadEmoji)
                out.addAll(leadKaomoji)
                out.addAll(emoji.drop(leadEmoji.size))
                out.addAll(kaomoji.drop(leadKaomoji.size))
                out.take(limit)
            }
        }
    }
}
