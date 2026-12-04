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
    private val density = anchor.resources.displayMetrics.density
    private val content = Content(anchor.context)
    private val window = PopupWindow(content, 0, 0, false).apply {
        isTouchable = false
        isFocusable = false
        isClippingEnabled = false
        animationStyle = 0
        elevation = 6f * density
        setBackgroundDrawable(null)
        inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
    }
    private val frame = RectF()
    private val anchorOrigin = IntArray(2)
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
        if (!anchor.isAttachedToWindow || anchor.windowToken == null) return
        this.items = items
        this.selected = selected
        val cellW = key.width()
        val cellH = key.height()
        if (cellW <= 0f || cellH <= 0f) return
        columns = items.size.coerceAtMost((anchor.width / cellW).toInt().coerceAtLeast(1))
        val rows = (items.size + columns - 1) / columns
        val w = columns * cellW
        val h = rows * cellH
        val left = key.left.coerceAtMost(anchor.width - w).coerceAtLeast(0f)
        frame.set(left, key.top - h, left + w, key.top)
        content.layout(items, columns, cellW, cellH, textScale)
        content.selected = selected
        anchor.getLocationInWindow(anchorOrigin)
        val x = (anchorOrigin[0] + frame.left).toInt()
        val y = (anchorOrigin[1] + frame.top).toInt()
        runCatching {
            if (window.isShowing) {
                window.update(x, y, w.toInt(), h.toInt())
            } else {
                window.width = w.toInt()
                window.height = h.toInt()
                window.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
            }
        }.onFailure {
            dismiss()
            return
        }
        content.invalidate()
    }

    /** Picks the cell under a finger at ([x], [y]) in anchor coordinates; far below means none. */
    fun select(x: Float, y: Float, cancelBelow: Float) {
        if (!isShowing || items.isEmpty()) return
        val cellW = frame.width() / columns
        val rows = (items.size + columns - 1) / columns
        val cellH = frame.height() / rows
        if (cellW <= 0f || cellH <= 0f) return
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
        if (window.isShowing) runCatching { window.dismiss() }
        items = emptyList()
        selected = -1
    }

    @SuppressLint("ViewConstructor")
    private class Content(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val scaledDensity = minOf(context.resources.displayMetrics.scaledDensity, density * 1.25f)
        private val background = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val highlight = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private var textColor = 0
        private var selectedTextColor = 0
        private var items = emptyList<String>()
        private var fittedSizes = FloatArray(0)
        private var columns = 1
        private var cellW = 0f
        private var cellH = 0f
        var selected = -1

        fun setColors(scheme: KeyboardColorScheme) {
            background.color = scheme.keyNormal
            border.color = scheme.keyboardSeparator
            highlight.color = scheme.keyAction
            textColor = scheme.textPrimary
            selectedTextColor = scheme.textOnAction
        }

        fun layout(items: List<String>, columns: Int, cellW: Float, cellH: Float, scale: Float) {
            this.items = items
            this.columns = columns
            this.cellW = cellW
            this.cellH = cellH
            val baseSize = 20f * scaledDensity * scale
            val minSize = 10f * scaledDensity
            val step = 1f * density
            val maxW = cellW * 0.9f
            fittedSizes = FloatArray(items.size) { i ->
                var size = baseSize
                text.textSize = size
                while (text.measureText(items[i]) > maxW && size > minSize) {
                    size -= step
                    text.textSize = size
                }
                size
            }
        }

        override fun onDraw(canvas: Canvas) {
            val radius = 8f * density
            val inset = 2f * density
            val halfStroke = border.strokeWidth / 2f
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, background)
            canvas.drawRoundRect(halfStroke, halfStroke, width - halfStroke, height - halfStroke, radius, radius, border)
            val rows = (items.size + columns - 1) / columns
            for (i in items.indices) {
                val item = items[i]
                val left = (i % columns) * cellW
                val top = (rows - 1 - i / columns) * cellH
                if (i == selected) {
                    canvas.drawRoundRect(left + inset, top + inset, left + cellW - inset, top + cellH - inset, radius * 0.75f, radius * 0.75f, highlight)
                }
                text.color = if (i == selected) selectedTextColor else textColor
                text.textSize = if (i < fittedSizes.size) fittedSizes[i] else 20f * scaledDensity
                val y = top + cellH / 2f - (text.descent() + text.ascent()) / 2f
                canvas.drawText(item, left + cellW / 2f, y, text)
            }
        }
    }
}
