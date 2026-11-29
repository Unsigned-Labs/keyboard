package `in`.unsigned.keyboard

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

internal data class EditorSnapshot(val text: String, val start: Int, val end: Int)

/** Only use an edit receipt when the editor can provide a small complete snapshot. */
internal fun InputConnection.snapshot(): EditorSnapshot? {
    val result = getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 4097 }, 0) ?: return null
    val text = result.text?.toString() ?: return null
    if (result.startOffset != 0 || result.partialStartOffset >= 0 || text.length > 4096 ||
        result.selectionStart !in 0..text.length || result.selectionEnd !in 0..text.length) return null
    return EditorSnapshot(text, result.selectionStart, result.selectionEnd)
}

internal class VerifiedEdit private constructor(
    private val after: EditorSnapshot, val insertedLength: Int, val replacement: String
) {
    fun matches(snapshot: EditorSnapshot?) = snapshot == after
    fun atCursor(start: Int, end: Int) = after.start == start && after.end == end

    companion object {
        fun create(before: EditorSnapshot?, after: EditorSnapshot?, removed: String,
                   inserted: String, replacement: String): VerifiedEdit? {
            if (before == null || after == null || before.start != before.end) return null
            val start = before.start - removed.length
            if (start < 0 || before.text.substring(start, before.start) != removed) return null
            val end = start + inserted.length
            val expected = before.text.replaceRange(start, before.start, inserted)
            if (after != EditorSnapshot(expected, end, end)) return null
            return VerifiedEdit(after, inserted.length, replacement)
        }

        /** Text that appeared just before a collapsed cursor; undoing it restores nothing. */
        fun insertion(previousCursor: Int, after: EditorSnapshot?, inserted: String): VerifiedEdit? {
            if (after == null || inserted.isEmpty() || after.start != after.end) return null
            if (after.start != previousCursor + inserted.length) return null
            if (!after.text.regionMatches(previousCursor, inserted, 0, inserted.length)) return null
            return VerifiedEdit(after, inserted.length, "")
        }
    }
}
