package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.packs.InputMethodInfo
import java.util.Locale

internal data class StyleDisplay(
    val method: InputMethodInfo,
    val styleName: String,
    val example: String,
    val fullLabel: String,
)

internal data class LanguageGroup(
    val languageCode: String,
    val displayName: String,
    val nativeName: String,
    val styles: List<StyleDisplay>,
)

/** Pure formatting & grouping of installed typing styles for Home and Languages screens. */
internal object LanguageDisplay {
    private val preferredOrder = listOf("en", "hi", "as", "bn")

    fun groupMethods(methods: List<InputMethodInfo>, displayLocale: Locale = Locale.ENGLISH): List<LanguageGroup> {
        val grouped = methods.groupBy { it.language?.lowercase(Locale.ROOT)?.substringBefore('-') ?: "other" }
        val sortedKeys = grouped.keys.sortedWith(
            compareBy<String>({ preferredOrder.indexOf(it).let { idx -> if (idx >= 0) idx else Int.MAX_VALUE } }, { it }),
        )
        return sortedKeys.map { code ->
            val items = grouped.getValue(code).sortedWith(compareBy(::styleSortRank, { it.name }))
            val displayName = languageDisplayName(code, items.first(), displayLocale)
            val nativeName = nativeLanguageName(code)
            val baseStyles = items.map { method ->
                val base = baseStyleName(code, method, nativeName)
                method to base
            }
            val duplicateNames = baseStyles.groupingBy { it.second }.eachCount()
            val styles = baseStyles.map { (method, base) ->
                val styleName = if ((duplicateNames[base] ?: 0) > 1) "$base (${method.name})" else base
                val example = styleExample(code, method)
                StyleDisplay(
                    method = method,
                    styleName = styleName,
                    example = example,
                    fullLabel = "$displayName · $styleName",
                )
            }
            LanguageGroup(code, displayName, nativeName, styles)
        }
    }

    fun currentStyleLabel(methods: List<InputMethodInfo>, current: InputMethodInfo?, displayLocale: Locale = Locale.ENGLISH): String {
        val groups = groupMethods(methods, displayLocale)
        val found = groups.asSequence().flatMap { it.styles.asSequence() }.firstOrNull { it.method.id == current?.id }
        return found?.fullLabel ?: current?.name ?: "English · English letters"
    }

    fun homeLanguagesSummary(methods: List<InputMethodInfo>, displayLocale: Locale = Locale.ENGLISH): String {
        val groups = groupMethods(methods, displayLocale)
        val names = groups.map { it.displayName }.take(4).joinToString(", ")
        val suffix = if (groups.size > 4) " +${groups.size - 4}" else ""
        val count = methods.size
        val unit = if (count == 1) "style" else "styles"
        return "$names$suffix · $count $unit"
    }

    private fun styleSortRank(method: InputMethodInfo): Int = when {
        method.fallback -> 0
        !method.direct && method.transliterationId == null -> 1 // Latin / Romanized
        method.transliterationId != null -> 2 // Phonetic
        else -> 3 // Native keys
    }

    private fun languageDisplayName(code: String, sample: InputMethodInfo, displayLocale: Locale): String = when (code) {
        "en" -> "English"
        "hi" -> "Hindi"
        "as" -> "Assamese"
        "bn" -> "Bengali"
        else -> sample.language?.let { Locale.forLanguageTag(it).getDisplayLanguage(displayLocale) }
            ?.takeIf { it.isNotBlank() } ?: sample.name
    }

    private fun nativeLanguageName(code: String): String = when (code) {
        "en" -> ""
        "hi" -> "हिन्दी"
        "as" -> "অসমীয়া"
        "bn" -> "বাংলা"
        else -> Locale.forLanguageTag(code).let { loc ->
            val native = loc.getDisplayLanguage(loc)
            if (native.equals(loc.getDisplayLanguage(Locale.ENGLISH), ignoreCase = true)) "" else native
        }
    }

    private fun baseStyleName(code: String, method: InputMethodInfo, nativeName: String): String = when {
        method.fallback -> "Basic English"
        code == "en" && !method.direct && method.transliterationId == null -> "English letters"
        method.transliterationId != null -> "Phonetic"
        method.direct -> if (nativeName.isNotEmpty()) "$nativeName keys" else "Native keys"
        else -> "Romanized"
    }

    private fun styleExample(code: String, method: InputMethodInfo): String = when {
        code == "en" -> "Hello, how are you?"
        code == "hi" && method.direct -> "क ख ग घ"
        code == "hi" && method.transliterationId != null -> "namaste → नमस्ते"
        code == "hi" -> "aap kaise ho"
        code == "as" && method.direct -> "ক খ গ ঘ"
        code == "as" && method.transliterationId != null -> "nomoskar → নমস্কাৰ"
        code == "as" -> "apuni kene ase"
        code == "bn" && method.direct -> "ক খ গ ঘ"
        code == "bn" && method.transliterationId != null -> "nomoshkar → নমস্কার"
        code == "bn" -> "tumi kemon acho"
        else -> method.name
    }
}
