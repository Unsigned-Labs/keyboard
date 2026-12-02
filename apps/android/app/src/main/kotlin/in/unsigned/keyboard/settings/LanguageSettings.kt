package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.packs.InputMethodInfo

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
}
