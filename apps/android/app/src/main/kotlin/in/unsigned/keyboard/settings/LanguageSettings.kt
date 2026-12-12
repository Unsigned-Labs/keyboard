package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.packs.InputMethodInfo
import `in`.unsigned.keyboard.packs.PackInfo

object LanguageSettings {
    const val PREF_CURRENT = "input_method"
    const val PREF_ENABLED = "enabled_input_methods"

    fun enabled(methods: List<InputMethodInfo>, saved: Set<String>?): List<InputMethodInfo> =
        if (saved == null) methods else methods.filter { it.id in saved }.ifEmpty { methods }

    /** Keep selections for absent or temporarily unusable resources. */
    fun updateEnabled(saved: Set<String>?, shownIds: Set<String>, selected: Set<String>): Set<String>? =
        selected.intersect(shownIds).takeIf { it.isNotEmpty() }?.let { (saved.orEmpty() - shownIds) + it }

    fun current(methods: List<InputMethodInfo>, preferred: String?): InputMethodInfo? =
        methods.firstOrNull { it.id == preferred } ?: methods.firstOrNull()

    /**
     * Ways to type among [installed] that weren't on the device before the install. [before]
     * holds the IDs of packs present then; an update of a way to type already there is not new,
     * so it keeps whatever globe key choice the person made.
     */
    internal fun newInputMethodIds(before: Set<String>, installed: Collection<PackInfo>): Set<String> =
        installed.filter { it.kind == "input_method" && it.id !in before }.mapTo(LinkedHashSet()) { it.id }

    /**
     * The globe key set with [newIds] added, keeping every way to type already on it, or null
     * when none of [newIds] can be used yet.
     */
    internal fun withNewInputMethods(
        saved: Set<String>?,
        available: List<InputMethodInfo>,
        newIds: Set<String>,
    ): Set<String>? {
        val usable = available.filterNot { it.fallback }.mapTo(HashSet()) { it.id }
        val added = newIds.intersect(usable)
        if (added.isEmpty()) return null
        val merged = LinkedHashSet<String>()
        if (saved != null) merged.addAll(saved)
        enabled(available, saved).filterNot { it.fallback }.mapTo(merged) { it.id }
        merged.addAll(added)
        return merged
    }
}
