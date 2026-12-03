package `in`.unsigned.keyboard

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

internal const val PREF_LANGUAGE_MEMORY = "language_memory"

/**
 * Private local language memory: preferred spellings, names, and terminology stored only on this
 * device (never synced, never read or modified in incognito or password fields).
 */
internal data class LanguageMemoryEntry(
    val scope: String, // e.g. "as=Beng", "en=Latn", or "*" for all styles
    val trigger: String,
    val preferred: String,
)

internal object LanguageMemory {
    const val SCOPE_ALL = "*"
    const val MAX_ENTRIES = 250
    const val MAX_FIELD_LEN = 64

    fun scopeKey(scope: WordScope?): String =
        if (scope == null) SCOPE_ALL else "${scope.language}=${scope.script}"

    private fun nfc(text: String): String = Normalizer.normalize(text.trim(), Normalizer.Form.NFC)

    private fun fold(text: String): String = nfc(text).lowercase(Locale.ROOT).replace('’', '\'')

    fun decode(saved: String?): List<LanguageMemoryEntry> {
        if (saved.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONArray(saved) }.getOrNull() ?: return emptyList()
        val out = ArrayList<LanguageMemoryEntry>(minOf(array.length(), MAX_ENTRIES))
        val seen = HashSet<Pair<String, String>>()
        for (i in 0 until array.length()) {
            if (out.size >= MAX_ENTRIES) break
            val obj = array.optJSONObject(i) ?: continue
            val scope = obj.optString("s", SCOPE_ALL).trim().ifEmpty { SCOPE_ALL }
            val trigger = nfc(obj.optString("t", ""))
            val preferred = nfc(obj.optString("p", ""))
            if (!validFields(trigger, preferred)) continue
            if (seen.add(scope to fold(trigger))) {
                out += LanguageMemoryEntry(scope, trigger, preferred)
            }
        }
        return out
    }

    fun encode(entries: List<LanguageMemoryEntry>): String {
        val array = JSONArray()
        for (entry in entries.take(MAX_ENTRIES)) {
            array.put(
                JSONObject()
                    .put("s", entry.scope)
                    .put("t", nfc(entry.trigger))
                    .put("p", nfc(entry.preferred))
            )
        }
        return array.toString()
    }

    /**
     * Adds or updates an entry. If [rawTrigger] is blank, the preferred spelling itself becomes
     * the case-insensitive trigger (useful for names & capitalization like "Unsigned" or "Assam").
     */
    fun upsert(
        saved: String?,
        scope: String,
        rawTrigger: String,
        rawPreferred: String,
    ): String {
        val preferred = nfc(rawPreferred)
        val trigger = nfc(rawTrigger).ifEmpty { preferred }
        require(validFields(trigger, preferred)) { "Preferred spelling must be 1–$MAX_FIELD_LEN visible characters" }
        val normalizedScope = scope.trim().ifEmpty { SCOPE_ALL }
        val existing = decode(saved).toMutableList()
        val key = normalizedScope to fold(trigger)
        val idx = existing.indexOfFirst { it.scope == key.first && fold(it.trigger) == key.second }
        val entry = LanguageMemoryEntry(normalizedScope, trigger, preferred)
        if (idx >= 0) {
            existing[idx] = entry
        } else {
            require(existing.size < MAX_ENTRIES) { "Language memory limit ($MAX_ENTRIES entries) reached" }
            existing += entry
        }
        return encode(existing)
    }

    fun remove(saved: String?, scope: String, trigger: String): String {
        val target = fold(trigger)
        return encode(decode(saved).filterNot { it.scope == scope && fold(it.trigger) == target })
    }

    /** Exact trigger match for [typed] in [scope] (scoped match wins over global `*`). */
    fun exactPreferred(entries: List<LanguageMemoryEntry>, scope: WordScope?, typed: String): String? {
        val needle = fold(typed)
        if (needle.isEmpty()) return null
        val key = scopeKey(scope)
        return entries.firstOrNull { it.scope == key && fold(it.trigger) == needle }?.preferred
            ?: entries.firstOrNull { it.scope == SCOPE_ALL && fold(it.trigger) == needle }?.preferred
    }

    /** Prefix and exact trigger matches for candidate suggestions, exact & scoped entries first. */
    fun matches(
        entries: List<LanguageMemoryEntry>,
        scope: WordScope?,
        typed: String,
        limit: Int = 3,
    ): List<String> {
        val needle = fold(typed)
        if (needle.isEmpty() || limit <= 0) return emptyList()
        val key = scopeKey(scope)
        val scoped = entries.filter { it.scope == key || it.scope == SCOPE_ALL }
        val exact = scoped.filter { fold(it.trigger) == needle }
            .sortedBy { if (it.scope == key) 0 else 1 }
        val prefix = scoped.filter {
            val ft = fold(it.trigger)
            ft != needle && ft.startsWith(needle)
        }.sortedWith(compareBy<LanguageMemoryEntry> { if (it.scope == key) 0 else 1 }.thenBy { fold(it.trigger) })
        return (exact + prefix).map { it.preferred }.distinct().take(limit)
    }

    /** True if [word] is a saved preferred spelling so autocorrect never overwrites it. */
    fun isProtected(entries: List<LanguageMemoryEntry>, scope: WordScope?, word: String): Boolean {
        val needle = fold(word)
        if (needle.isEmpty()) return false
        val key = scopeKey(scope)
        return entries.any { (it.scope == key || it.scope == SCOPE_ALL) && fold(it.preferred) == needle }
    }

    private fun validFields(trigger: String, preferred: String): Boolean =
        trigger.isNotEmpty() && trigger.length <= MAX_FIELD_LEN &&
            preferred.isNotEmpty() && preferred.length <= MAX_FIELD_LEN &&
            trigger.none { it.isISOControl() } &&
            preferred.none { it.isISOControl() }
}
