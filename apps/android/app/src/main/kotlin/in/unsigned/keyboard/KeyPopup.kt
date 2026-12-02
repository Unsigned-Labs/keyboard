package `in`.unsigned.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.PopupWindow
import `in`.unsigned.keyboard.theme.KeyboardColorScheme

/** A panel above a key that never takes touches, so the finger keeps driving the keyboard. */
internal class KeyPopup(private val anchor: View) {
    private val content = Content(anchor.context)
    private val window = PopupWindow(content, 0, 0, false).apply {
        isTouchable = false
        isFocusable = false
        isClippingEnabled = false
        animationStyle = 0
        setBackgroundDrawable(null)
        inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
    }
    private val frame = RectF()
    private var columns = 1

    var items: List<String> = emptyList()
        private set
    var selected = -1
        private set
    val isShowing get() = window.isShowing

    fun setColors(scheme: KeyboardColorScheme) = content.setColors(scheme)

    /**
     * Shows [items] in rows of cells the size of [key], the first one above the key. Later rows
     * are stacked above, so the finger below the panel always points into the first row.
     */
    fun show(key: RectF, items: List<String>, selected: Int, textScale: Float = 1f) {
        if (items.isEmpty()) return dismiss()
        this.items = items
        this.selected = selected
        val cellW = key.width()
        val cellH = key.height()
        columns = items.size.coerceAtMost((anchor.width / cellW).toInt().coerceAtLeast(1))
        val rows = (items.size + columns - 1) / columns
        val w = columns * cellW
        val h = rows * cellH
        val left = key.left.coerceAtMost(anchor.width - w).coerceAtLeast(0f)
        frame.set(left, key.top - h, left + w, key.top)
        content.layout(items, columns, cellW, cellH, textScale)
        content.selected = selected
        val origin = IntArray(2).also(anchor::getLocationInWindow)
        val x = (origin[0] + frame.left).toInt()
        val y = (origin[1] + frame.top).toInt()
        if (window.isShowing) {
            window.update(x, y, w.toInt(), h.toInt())
        } else {
            window.width = w.toInt()
            window.height = h.toInt()
            window.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        }
        content.invalidate()
    }

    /** Picks the cell under a finger at ([x], [y]) in anchor coordinates; far below means none. */
    fun select(x: Float, y: Float, cancelBelow: Float) {
        if (!isShowing) return
        val cellW = frame.width() / columns
        val rows = (items.size + columns - 1) / columns
        val cellH = frame.height() / rows
        val column = ((x - frame.left) / cellW).toInt().coerceIn(0, columns - 1)
        val rowFromBottom = ((frame.bottom - y) / cellH).toInt().coerceIn(0, rows - 1)
        val index = rowFromBottom * columns + column
        val next = if (y > cancelBelow) -1 else index.takeIf { it < items.size } ?: (items.size - 1)
        if (next != selected) {
            selected = next
            content.selected = next
            content.invalidate()
        }
    }

    fun dismiss() {
        if (window.isShowing) window.dismiss()
        items = emptyList()
        selected = -1
    }

    @SuppressLint("ViewConstructor")
    private class Content(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val background = Paint(Paint.ANTI_ALIAS_FLAG)
        private val highlight = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private var textColor = 0
        private var selectedTextColor = 0
        private var items = emptyList<String>()
        private var columns = 1
        private var cellW = 0f
        private var cellH = 0f
        private var textSize = 0f
        var selected = -1

        fun setColors(scheme: KeyboardColorScheme) {
            background.color = scheme.keyNormal
            highlight.color = scheme.keyAction
            textColor = scheme.textPrimary
            selectedTextColor = scheme.textOnAction
            background.setShadowLayer(6f, 0f, 2f, scheme.shadow)
        }

        fun layout(items: List<String>, columns: Int, cellW: Float, cellH: Float, scale: Float) {
            this.items = items
            this.columns = columns
            this.cellW = cellW
            this.cellH = cellH
            textSize = 24 * density * scale
        }

        override fun onDraw(canvas: Canvas) {
            val radius = 8 * density
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, background)
            val rows = (items.size + columns - 1) / columns
            for ((i, item) in items.withIndex()) {
                val left = (i % columns) * cellW
                val top = (rows - 1 - i / columns) * cellH
                if (i == selected) {
                    canvas.drawRoundRect(left + 4, top + 4, left + cellW - 4, top + cellH - 4, radius, radius, highlight)
                }
                text.color = if (i == selected) selectedTextColor else textColor
                text.textSize = textSize
                while (text.measureText(item) > cellW * 0.9f && text.textSize > 10 * density) text.textSize -= density
                val y = top + cellH / 2 - (text.descent() + text.ascent()) / 2
                canvas.drawText(item, left + cellW / 2, y, text)
            }
        }
    }
}
