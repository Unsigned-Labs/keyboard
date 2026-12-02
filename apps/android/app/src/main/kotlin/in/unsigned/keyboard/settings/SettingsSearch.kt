package `in`.unsigned.keyboard.settings

import java.util.Locale

data class SettingsSearchEntry(val page: String, val key: String, val title: String, val summary: String)

object SettingsSearch {
    fun match(entries: List<SettingsSearchEntry>, query: String): List<SettingsSearchEntry> {
        val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return emptyList()
        return entries.filter { entry ->
            val text = "${entry.title} ${entry.summary}".lowercase(Locale.ROOT)
            terms.all { it in text }
        }.distinctBy { it.page to it.key }
    }
}
