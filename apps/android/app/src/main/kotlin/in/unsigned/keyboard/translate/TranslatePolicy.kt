package `in`.unsigned.keyboard.translate

import android.text.InputType

/** Languages the translate panel offers, in menu order (those IndicTrans2 processing supports). */
internal val TRANSLATE_LANGUAGES = listOf("en", "hi", "bn", "as")
internal const val PREF_TRANSLATE_PAIR = "translate_pair"
/** Longest text the panel takes (characters); mirrors core translation::MAX_INPUT_CHARS. */
internal const val TRANSLATE_MAX_CHARS = 2000

internal fun translateLanguageName(tag: String) = when (tag) {
    "en" -> "English"
    "hi" -> "Hindi"
    "bn" -> "Bangla"
    "as" -> "Assamese"
    else -> tag
}

/**
 * Directions published as a preview: measured clearly weaker (docs/translate.md, FLORES-200) and
 * awaiting native-speaker review. They stay available, labelled in the picker and the status.
 */
internal fun isPreviewDirection(source: String, target: String) = source == "en" && target == "as"

/** [target]'s name as offered when translating from [source]: preview directions say so. */
internal fun translateTargetName(source: String, target: String) =
    if (isPreviewDirection(source, target)) "${translateLanguageName(target)} (preview)" else translateLanguageName(target)

/** A direction's label, e.g. "English → Assamese (preview)". */
internal fun translateDirectionLabel(source: String, target: String) =
    "${translateLanguageName(source)} → ${translateTargetName(source, target)}"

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
        /**
         * The saved pair if valid; otherwise translate from the typing style's language when it is
         * an Indian language (into English), else from English into Hindi.
         */
        fun initial(saved: String?, typingLanguage: String?): LanguagePair {
            val parts = saved?.split('>')
            if (parts != null && parts.size == 2 && parts[0] != parts[1] && parts.all { it in TRANSLATE_LANGUAGES }) {
                return LanguagePair(parts[0], parts[1])
            }
            val typing = typingLanguage?.substringBefore('-')?.lowercase()
            return if (typing != null && typing != "en" && typing in TRANSLATE_LANGUAGES) LanguagePair(typing, "en")
            else LanguagePair("en", "hi")
        }
    }

    /** Choosing a language for one side; picking the other side's language swaps them. */
    fun withSource(language: String) = if (language == target) swapped() else copy(source = language)
    fun withTarget(language: String) = if (language == source) swapped() else copy(target = language)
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
