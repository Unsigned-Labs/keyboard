package `in`.unsigned.keyboard

import kotlin.math.hypot

/** A letter-started, single-pointer stroke. Holds never turn into swipe typing. */
internal class GestureStroke(x: Float, y: Float, time: Long, private val keyWidth: Float,
    private val sensitivity: Float, private val holdMillis: Long) {
    data class Point(val x: Float, val y: Float, val time: Long)
    val points = mutableListOf(Point(x, y, time))
    var active = false
        private set
    var cancelled = false
        private set
    private var held = false
    fun add(x: Float, y: Float, time: Long): Boolean {
        if (cancelled || points.size >= 2048) {
            cancelled = true
            active = false
            return false
        }
        val first = points.first()
        if (!active && time - first.time >= holdMillis) held = true
        if (!held && hypot(x - first.x, y - first.y) > keyWidth * 0.8f / sensitivity) active = true
        points.add(Point(x, y, time))
        return active
    }
}

/** Insert separators only before the next gesture, so punctuation attaches to the last word. */
internal fun gestureSeparator(before: String, priorGesture: Boolean): String =
    if (before.isNotEmpty() && !before.last().isWhitespace() &&
        (priorGesture || before.last().isLetterOrDigit() || Character.getType(before.last()) in
            setOf(Character.END_PUNCTUATION.toInt(), Character.OTHER_PUNCTUATION.toInt()))) " " else ""

/** Use the displayed layer's output, never the unshifted legend of a different key. */
internal fun gestureLetter(text: String?): String? = text?.takeIf {
    it.length == 1 && (it[0] in 'a'..'z' || it[0] in 'A'..'Z')
}?.lowercase()
