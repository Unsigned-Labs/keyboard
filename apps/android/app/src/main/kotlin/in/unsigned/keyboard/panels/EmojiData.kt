package `in`.unsigned.keyboard.panels

import android.graphics.Paint
import `in`.unsigned.keyboard.Engine
import org.json.JSONArray
import org.json.JSONObject

internal data class EmojiItem(val emoji: String, val name: String, val tones: List<String>)

internal data class EmojiCategory(val id: String, val items: List<EmojiItem>)

/** The core's emoji catalogue, without emoji this device's fonts can't draw. */
internal object EmojiCatalog {
    private var cached: Pair<String, List<EmojiCategory>>? = null
    private val paint = Paint()
    private val renderable = HashMap<String, Boolean>()

    fun canRender(emoji: String): Boolean = renderable.getOrPut(emoji) { paint.hasGlyph(emoji) }

    fun categories(language: String): List<EmojiCategory> {
        cached?.takeIf { it.first == language }?.let { return it.second }
        val groups = JSONObject(Engine.emojiCatalog(language)).getJSONArray("groups")
        val categories = (0 until groups.length()).map { g ->
            val group = groups.getJSONObject(g)
            val list = group.getJSONArray("emoji")
            EmojiCategory(group.getString("id"), (0 until list.length()).mapNotNull { i ->
                val item = list.getJSONObject(i)
                val emoji = item.getString("e")
                if (!canRender(emoji)) return@mapNotNull null
                val tones = item.getJSONArray("t").strings().takeIf { it.all(::canRender) }.orEmpty()
                EmojiItem(emoji, item.getString("n"), tones)
            })
        }
        cached = language to categories
        return categories
    }

    fun item(emoji: String, language: String): EmojiItem? {
        val base = baseOf(emoji)
        return categories(language).firstNotNullOfOrNull { c -> c.items.firstOrNull { it.emoji == base } }
    }

    /** The base emoji of a skin-tone variant (or the emoji itself). */
    fun baseOf(emoji: String): String {
        cached?.second?.forEach { c -> c.items.forEach { if (emoji == it.emoji || emoji in it.tones) return it.emoji } }
        return emoji
    }

    private fun JSONArray.strings() = (0 until length()).map(::getString)
}

internal object KaomojiCatalog {
    fun load(): List<Pair<String, List<String>>> =
        loadDetailed().map { it.id to it.items }

    fun loadDetailed(): List<KaomojiCategoryData> {
        val json = JSONArray(Engine.kaomojiCatalog())
        return (0 until json.length()).map { i ->
            val category = json.getJSONObject(i)
            val items = category.getJSONArray("items")
            val names = mutableListOf<String>()
            category.optJSONObject("name")?.let { nameMap ->
                val keys = nameMap.keys()
                while (keys.hasNext()) {
                    val v = nameMap.optString(keys.next())
                    if (v.isNotBlank()) names += v
                }
            }
            KaomojiCategoryData(
                id = category.getString("id"),
                names = names,
                items = (0 until items.length()).map(items::getString),
            )
        }
    }
}

/** Recently used emoji and the skin tone last picked for each base emoji, kept as plain text. */
internal object EmojiHistory {
    const val PREF_RECENT = "emoji_recent"
    const val PREF_TONES = "emoji_tones"
    const val MAX_RECENT = 32

    fun recents(saved: String?): List<String> = saved.orEmpty().split('\n').filter { it.isNotEmpty() }

    /** Moves [used] to the front, keeping at most [MAX_RECENT]. */
    fun used(saved: String?, used: String): String =
        (listOf(used) + recents(saved).filter { it != used }).take(MAX_RECENT).joinToString("\n")

    fun tones(saved: String?): Map<String, String> = saved.orEmpty().split('\n').mapNotNull { line ->
        line.split('\t').takeIf { it.size == 2 && it.all(String::isNotEmpty) }?.let { it[0] to it[1] }
    }.toMap()

    /** Remembers [variant] for [base]; picking the base itself forgets the choice. */
    fun withTone(saved: String?, base: String, variant: String): String {
        val map = LinkedHashMap(tones(saved))
        if (variant == base) map.remove(base) else map[base] = variant
        return map.entries.joinToString("\n") { "${it.key}\t${it.value}" }
    }
}
