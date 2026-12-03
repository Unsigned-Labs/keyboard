package `in`.unsigned.keyboard.panels

import `in`.unsigned.keyboard.translate.TRANSLATE_MAX_CHARS
import `in`.unsigned.keyboard.translate.translateBlockedReason
import java.util.Locale

internal const val SELECTION_ACTION_MAX_CHARS = TRANSLATE_MAX_CHARS

internal enum class SelectionActionMode { TRANSLATE, CASE, REMEMBER }

internal enum class CaseTransform { UPPER, LOWER, TITLE }

internal data class SelectionSnapshot(
    val original: String,
    val start: Int,
    val end: Int,
)

/**
 * Pure-JVM policy for explicit selected-text actions: preview-before-apply, verified selection
 * matching so edits never land on moved text, and strict password/private-field guards.
 */
internal object SelectionActionPolicy {
    fun blockedReason(inputType: Int, hasSession: Boolean): String? {
        if (!hasSession) return "No text field is active"
        return translateBlockedReason(inputType)
    }

    fun extractSelection(raw: CharSequence?): String? {
        val text = raw?.toString()?.trim().orEmpty()
        if (text.isEmpty() || text.length > SELECTION_ACTION_MAX_CHARS) return null
        return text
    }

    fun applyCase(text: String, transform: CaseTransform): String = when (transform) {
        CaseTransform.UPPER -> text.uppercase(Locale.ROOT)
        CaseTransform.LOWER -> text.lowercase(Locale.ROOT)
        CaseTransform.TITLE -> buildString(text.length) {
            var startOfWord = true
            for (ch in text) {
                if (ch.isWhitespace()) {
                    append(ch)
                    startOfWord = true
                } else if (startOfWord) {
                    append(ch.titlecaseChar())
                    startOfWord = false
                } else {
                    append(ch.lowercaseChar())
                }
            }
        }
    }

    /** True only when the editor still holds the exact same selected text we previewed. */
    fun selectionMatches(currentSelected: CharSequence?, snapshot: SelectionSnapshot): Boolean =
        currentSelected?.toString()?.trim() == snapshot.original

    fun insertAfterText(original: String, proposed: String): String = "$original ($proposed)"
}
