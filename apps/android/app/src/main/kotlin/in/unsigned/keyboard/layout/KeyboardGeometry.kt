package `in`.unsigned.keyboard.layout

import kotlin.math.roundToInt

enum class KeyboardMode { FULL, LEFT, RIGHT, SPLIT, FLOATING;
    companion object {
        fun saved(value: String?) = entries.firstOrNull { it.name == value } ?: FULL
    }
}

data class KeyboardFrame(val left: Int, val top: Int, val width: Int, val height: Int)
data class KeySpan(val left: Float, val right: Float)

/** Display geometry only. Layout content remains untouched in its pack. */
object KeyboardGeometry {
    fun rowHeight(percent: Int): Int = (52 * percent.coerceIn(70, 150) / 100f).roundToInt()

    fun frame(width: Int, height: Int, mode: KeyboardMode, keyHeight: Int = height,
              floatingWidth: Int = 70, x: Int = 50, y: Int = 100): KeyboardFrame {
        val w = when (mode) {
            KeyboardMode.LEFT, KeyboardMode.RIGHT -> width * 3 / 4
            KeyboardMode.FLOATING -> width * floatingWidth.coerceIn(50, 100) / 100
            else -> width
        }.coerceAtLeast(1)
        val h = keyHeight.coerceIn(1, height.coerceAtLeast(1))
        val left = when (mode) {
            KeyboardMode.RIGHT -> width - w
            KeyboardMode.FLOATING -> (width - w) * x.coerceIn(0, 100) / 100
            else -> 0
        }
        val top = if (mode == KeyboardMode.FLOATING) (height - h) * y.coerceIn(0, 100) / 100 else height - h
        return KeyboardFrame(left, top, w, h)
    }

    /** Assign whole keys to a half, including wide Space keys; never draw over the gap. */
    fun splitSpan(left: Float, right: Float, width: Float, gap: Float): KeySpan {
        val scale = (width - gap) / width
        val offset = if ((left + right) / 2 >= width / 2) gap else 0f
        val a = left * scale + offset
        val b = right * scale + offset
        return if (offset == 0f) KeySpan(a, minOf(b, (width - gap) / 2))
        else KeySpan(maxOf(a, (width + gap) / 2), b)
    }
}
