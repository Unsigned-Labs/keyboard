package `in`.unsigned.keyboard.settings

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Every name a person may search a language by: its English and native names and aliases from
 * the generated language list, plus the platform's CLDR name for it written in English and in
 * each offered language (तमिल and তামিল find Tamil).
 */
internal object LanguageNames {
    private val cache = ConcurrentHashMap<String, Set<String>>()

    private val displayLocales: List<Locale> by lazy {
        (listOf(Locale.ENGLISH) + OnboardingState.INDIAN_LANGUAGES.flatMap { it.allCodes }.map(Locale::forLanguageTag))
            .distinct()
    }

    /** CLDR's names for [codes] in English and every offered language, without codes it can't name. */
    fun cldrNames(codes: Set<String>): Set<String> = cache.getOrPut(codes.sorted().joinToString(",")) {
        val names = LinkedHashSet<String>()
        for (code in codes) {
            val language = Locale.forLanguageTag(code)
            for (display in displayLocales) {
                val name = language.getDisplayLanguage(display)
                if (name.isNotBlank() && codes.none { it.equals(name, ignoreCase = true) }) names += name
            }
        }
        names
    }

    fun of(language: IndianLanguage): Set<String> =
        linkedSetOf(language.englishName, language.nativeName) + language.searchAliases + cldrNames(language.allCodes)

    /** Names for a BCP 47 tag such as `bn` or `mni-Beng`, matched on its primary subtag. */
    fun forTag(tag: String): Set<String> {
        val code = LanguageDisplay.normalizeCode(tag) ?: return emptySet()
        return OnboardingState.languageForCode(code)?.let(::of) ?: cldrNames(setOf(code))
    }

    fun matches(language: IndianLanguage, query: String): Boolean {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return true
        return language.allCodes.any { it.contains(q) } || of(language).any { it.lowercase(Locale.ROOT).contains(q) }
    }

    fun tagMatches(tag: String, query: String): Boolean {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return true
        return tag.lowercase(Locale.ROOT).contains(q) || forTag(tag).any { it.lowercase(Locale.ROOT).contains(q) }
    }
}
