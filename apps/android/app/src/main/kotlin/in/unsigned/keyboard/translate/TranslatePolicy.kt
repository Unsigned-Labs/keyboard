package `in`.unsigned.keyboard.translate

import android.text.InputType
import `in`.unsigned.keyboard.settings.LanguageDisplay
import java.util.Locale

internal const val PREF_TRANSLATE_PAIR = "translate_pair"
/** Longest text the panel takes (characters); mirrors core translation::MAX_INPUT_CHARS. */
internal const val TRANSLATE_MAX_CHARS = 2000

/** A language's name from the generated language data. */
internal fun translateLanguageName(tag: String) = LanguageDisplay.displayNameForCode(tag)

/**
 * [target]'s name as a translation target. A [preview] direction (its model manifest's
 * `translation.preview_directions`: measured clearly weaker, awaiting review) says so.
 */
internal fun translateTargetName(target: String, preview: Boolean) =
    if (preview) "${translateLanguageName(target)} (preview)" else translateLanguageName(target)

/** A direction's label, e.g. "English → Assamese (preview)". */
internal fun translateDirectionLabel(pair: LanguagePair, preview: Boolean) =
    "${translateLanguageName(pair.source)} → ${translateTargetName(pair.target, preview)}"

/** Why the translate panel can't write into an editor, or null when it may. Incognito is allowed: nothing is learned. */
internal fun translateBlockedReason(inputType: Int): String? {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    val klass = inputType and InputType.TYPE_MASK_CLASS
    return when {
        klass == InputType.TYPE_NULL -> "This field does not accept typed text"
        klass == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        ) -> "Translation is off in password fields"
        klass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD ->
            "Translation is off in password fields"
        klass != InputType.TYPE_CLASS_TEXT -> "Translation is for text fields"
        else -> null
    }
}

internal data class LanguagePair(val source: String, val target: String) {
    fun swapped() = LanguagePair(target, source)
    fun serialize() = "$source>$target"

    companion object {
        /** A pair written by [serialize], or null for anything else. */
        fun parse(saved: String?): LanguagePair? {
            val parts = saved?.split('>') ?: return null
            return if (parts.size == 2 && parts.all { it.isNotEmpty() } && parts[0] != parts[1]) LanguagePair(parts[0], parts[1]) else null
        }
    }

    /** Choosing a language for one side; picking the other side's language swaps them. */
    fun withSource(language: String) = if (language == target) swapped() else copy(source = language)
    fun withTarget(language: String) = if (language == source) swapped() else copy(target = language)
}

/**
 * The directions the installed translation models offer, read from each manifest's source and
 * target languages, and which of them are previews. Languages are listed alphabetically by name.
 */
internal class TranslateOffer(directions: Collection<LanguagePair>, previews: Collection<LanguagePair> = emptyList()) {
    private val byName = compareBy<String>({ translateLanguageName(it).lowercase(Locale.ROOT) }, { it })
    val directions: Set<LanguagePair> = directions.filter { it.source != it.target }.toSet()
    private val previews: Set<LanguagePair> = previews.filter { it in this.directions }.toSet()
    val sources: List<String> = this.directions.map { it.source }.distinct().sortedWith(byName)

    fun isEmpty() = directions.isEmpty()
    fun offers(pair: LanguagePair) = pair in directions
    fun isPreview(pair: LanguagePair) = pair in previews
    fun targets(source: String): List<String> = directions.filter { it.source == source }.map { it.target }.sortedWith(byName)

    /** [target]'s name when translating from [source], marked when that direction is a preview. */
    fun targetName(source: String, target: String) = translateTargetName(target, isPreview(LanguagePair(source, target)))
    fun label(pair: LanguagePair) = translateDirectionLabel(pair, isPreview(pair))

    /** [pair] when offered, else its source into the first target offered for it, else [first]. Null without models. */
    fun choose(pair: LanguagePair): LanguagePair? = if (offers(pair)) pair else firstFrom(pair.source) ?: first()

    /**
     * The pair the bars open with: the remembered pair while a model offers it, else from the
     * typing style's language when a model translates from it, else [first].
     */
    fun initial(saved: String?, typingLanguage: String?): LanguagePair? =
        LanguagePair.parse(saved)?.takeIf(::offers)
            ?: LanguageDisplay.normalizeCode(typingLanguage)?.let(::firstFrom)
            ?: first()

    /** The first source's first direction. */
    fun first(): LanguagePair? = sources.firstNotNullOfOrNull(::firstFrom)

    /** From [source] into its first target by name; a preview direction only when it is the only one. */
    private fun firstFrom(source: String): LanguagePair? {
        val pairs = targets(source).map { LanguagePair(source, it) }
        return pairs.firstOrNull { !isPreview(it) } ?: pairs.firstOrNull()
    }

    companion object {
        val NONE = TranslateOffer(emptyList())

        /** A direction is a preview when the model that serves it (the first offering it, as TranslationModels.forDirection) says so. */
        fun of(models: List<TranslationModel>): TranslateOffer {
            val directions = models.flatMap { it.directions() }.distinct()
            val previews = directions.filter { pair -> models.first { it.offers(pair.source, pair.target) }.isPreview(pair) }
            return TranslateOffer(directions, previews)
        }
    }
}

/**
 * How many characters before the cursor are the panel's previous translation, so a newer one
 * can replace it; null when the field no longer ends with it (the user moved or edited), in
 * which case nothing is deleted.
 */
internal fun previousTranslationLength(beforeCursor: CharSequence?, previous: String): Int? {
    if (previous.isEmpty()) return 0
    return if (beforeCursor != null && beforeCursor.endsWith(previous)) previous.length else null
}
