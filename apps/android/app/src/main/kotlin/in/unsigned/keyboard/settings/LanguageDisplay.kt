package `in`.unsigned.keyboard.settings

import android.content.Context
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.packs.InputMethodInfo
import java.util.Locale

internal data class StyleDisplay(
    val method: InputMethodInfo,
    val styleName: String,
    /** The manifest's typing example, `input → output` or the output alone. */
    val example: String?,
)

internal data class LanguageGroup(
    val languageCode: String,
    val displayName: String,
    val nativeName: String,
    val styles: List<StyleDisplay>,
)

/** Pure formatting & grouping of installed typing styles for Home and Languages screens. */
internal object LanguageDisplay {
    fun normalizeCode(languageTag: String?): String? =
        languageTag?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-')?.takeIf { it.isNotEmpty() }

    fun displayNameForCode(code: String, displayLocale: Locale = Locale.ENGLISH): String {
        val normalized = normalizeCode(code) ?: return code
        OnboardingState.languageForCode(normalized)?.let { return it.englishName }
        val localized = Locale.forLanguageTag(normalized).getDisplayLanguage(displayLocale)
        return localized.takeIf { it.isNotBlank() && !it.equals(normalized, ignoreCase = true) } ?: code
    }

    /** The script a BCP 47 tag names explicitly (`hi-Latn` gives `Latn`); null when it keeps the language's usual one. */
    fun explicitScript(languageTags: Collection<String>): String? =
        languageTags.firstNotNullOfOrNull { tag -> Locale.forLanguageTag(tag).script.takeIf { it.isNotEmpty() } }

    fun nativeNameForCode(code: String): String {
        val normalized = normalizeCode(code) ?: return ""
        OnboardingState.languageForCode(normalized)?.let { return it.nativeName }
        return Locale.forLanguageTag(normalized).let { loc ->
            val native = loc.getDisplayLanguage(loc)
            if (native.equals(loc.getDisplayLanguage(Locale.ENGLISH), ignoreCase = true)) "" else native
        }
    }

    fun groupMethods(methods: List<InputMethodInfo>, displayLocale: Locale = Locale.ENGLISH): List<LanguageGroup> {
        val grouped = methods.groupBy { normalizeCode(it.language) ?: "other" }
        val named = grouped.map { (code, group) ->
            val items = group.sortedWith(compareBy(::styleSortRank, { it.name }))
            Triple(code, items, languageDisplayName(code, items.first(), displayLocale))
        }.sortedWith(compareBy({ it.third.lowercase(Locale.ROOT) }, { it.first }))
        return named.map { (code, items, displayName) ->
            val styles = items.map { method ->
                StyleDisplay(
                    method = method,
                    styleName = method.name,
                    example = method.example,
                )
            }
            LanguageGroup(code, displayName, nativeNameForCode(code), styles)
        }
    }

    /** The first four language names, then "+N" for the rest. */
    fun homeLanguageNames(methods: List<InputMethodInfo>, displayLocale: Locale = Locale.ENGLISH): String {
        val groups = groupMethods(methods, displayLocale)
        val names = groups.map { it.displayName }.take(4).joinToString(", ")
        return if (groups.size > 4) "$names +${groups.size - 4}" else names
    }

    private fun styleSortRank(method: InputMethodInfo): Int = when {
        method.fallback -> 0
        !method.direct && method.transliterationId == null -> 1 // Latin / Romanized
        method.transliterationId != null -> 2 // Phonetic
        else -> 3 // Native keys
    }

    private fun languageDisplayName(code: String, sample: InputMethodInfo, displayLocale: Locale): String {
        OnboardingState.languageForCode(code)?.let { return it.englishName }
        return sample.language?.let { Locale.forLanguageTag(it).getDisplayLanguage(displayLocale) }
            ?.takeIf { it.isNotBlank() && !it.equals(code, ignoreCase = true) } ?: sample.name
    }
}

/** "Emoji search in Hindi", naming the script when the pack's language tag sets one: "(English letters)". */
internal fun emojiSearchTitle(context: Context, languageName: String, languageTags: Collection<String>): String {
    val script = LanguageDisplay.explicitScript(languageTags)
        ?: return context.getString(R.string.setup_emoji_search_title, languageName)
    val scriptName = if (script == "Latn") {
        context.getString(R.string.setup_script_latin)
    } else {
        Locale.Builder().setScript(script).build().getDisplayScript(context.resources.configuration.locales[0])
    }
    return context.getString(R.string.setup_emoji_search_title_script, languageName, scriptName)
}
