package `in`.unsigned.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo

internal const val PREF_INCOGNITO = "incognito_mode"

internal fun isIncognito(manual: Boolean, requiredByEditor: Boolean): Boolean = manual || requiredByEditor

internal fun editorRequiresIncognito(inputType: Int, imeOptions: Int): Boolean {
    if (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return true
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

internal fun editorAllowsSuggestions(inputType: Int): Boolean {
    if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT ||
        inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
    ) return false
    return when (inputType and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_FILTER -> false
        else -> true
    }
}

internal data class EditorKeyAction(val id: Int, val label: Int, val customLabel: String? = null)

internal fun editorKeyAction(options: Int, actionId: Int = 0, actionLabel: CharSequence? = null): EditorKeyAction? {
    if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return null
    if (actionId != 0 && !actionLabel.isNullOrBlank()) {
        return EditorKeyAction(actionId, R.string.key_enter, actionLabel.toString())
    }
    val id = options and EditorInfo.IME_MASK_ACTION
    val label = when (id) {
        EditorInfo.IME_ACTION_GO -> R.string.key_go
        EditorInfo.IME_ACTION_SEARCH -> R.string.key_search
        EditorInfo.IME_ACTION_SEND -> R.string.key_send
        EditorInfo.IME_ACTION_NEXT -> R.string.key_next
        EditorInfo.IME_ACTION_DONE -> R.string.key_done
        EditorInfo.IME_ACTION_PREVIOUS -> R.string.key_previous
        else -> return null
    }
    return EditorKeyAction(id, label)
}

internal const val PREF_AUTO_CAPS = "auto_capitalization"
internal const val PREF_DOUBLE_SPACE = "double_space_period"
internal const val PREF_AUTOSPACE = "autospace_punctuation"
internal const val PREF_LONG_PRESS_DELAY = "long_press_delay_steps"
internal const val LONG_PRESS_DELAY_STEP_MS = 50
internal const val PREF_NUMBER_ROW = "number_row"
internal const val PREF_KEY_PREVIEW = "key_preview"
internal const val PREF_GESTURE_DELETE = "gesture_delete"
internal const val PREF_SPACE_CURSOR = "space_cursor"
internal const val PREF_VIBRATION_MS = "vibration_strength"
internal const val PREF_SOUND_VOLUME = "sound_volume"
internal const val PREF_DIGIT_HINTS = "digit_hints"

/** The caps mode the editor asked for, as [Engine.autoCapitalize] takes it. */
internal fun editorCapsMode(inputType: Int): Int {
    if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return 0
    when (inputType and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI -> return 0
    }
    return when {
        inputType and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0 -> 1
        inputType and InputType.TYPE_TEXT_FLAG_CAP_WORDS != 0 -> 2
        inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0 -> 3
        else -> 0
    }
}

internal fun endsWord(typed: String): Boolean = typed.none { it.isLetterOrDigit() || it == '\'' || it == '’' }

/** Phonetic styles read capitals as different letters, and native scripts have no case. */
internal fun styleUsesAutoCaps(latinLayout: Boolean, transliterates: Boolean): Boolean = latinLayout && !transliterates

internal fun acceptsTransliteration(text: String, alphabet: String, hasComposition: Boolean): Boolean =
    text.isNotEmpty() && text.all { it in alphabet } &&
        (hasComposition || (text.first() != '\'' && text.first() != '’'))

internal const val PREF_SECONDARY_LANGUAGE = "secondary_prediction_language"
internal const val PREF_SMART_HIT = "smart_key_hit_bias"
internal const val PREF_BLOCK_OFFENSIVE = "block_offensive_words"
internal const val PREF_BLOCKED_WORDS = "blocked_words"
internal fun blockKey(word: String): String = java.text.Normalizer.normalize(word.trim().trim('\'', '’'),
    java.text.Normalizer.Form.NFC).lowercase(java.util.Locale.ROOT).replace('’', '\'')
internal fun blockWords(text: String): Set<String> = text.lineSequence().map(::blockKey)
    .filter { it.length in 1..64 && it.any(Char::isLetter) && it.none(Char::isWhitespace) }.take(500).toSet()

internal const val PREF_LEARNING = "on_device_learning"
internal const val PREF_NEXT_WORD = "next_word_prediction"
internal const val PREF_AUTOCORRECT = "autocorrect"
internal const val PREF_PASTE_UNDO = "backspace_undoes_paste"
internal const val PREF_EMOJI_KEY = "emoji_key"
internal const val PREF_EMOJI_SUGGESTIONS = "emoji_suggestions"
internal const val PREF_ARROW_ROW = "arrow_row"
