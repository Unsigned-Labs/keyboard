package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import `in`.unsigned.keyboard.R

/**
 * Interactive styled-text bar above the keys: type in any script (including phonetic Assamese,
 * Bengali, or Hindi) and tap a live-rendered preview card to insert it as a PNG via commitContent.
 */
@SuppressLint("ViewConstructor")
internal class WordStyleBar(
    context: Context,
    private val ui: PanelUi,
    private val listener: Listener,
) : LinearLayout(context) {
    interface Listener {
        fun onWordStyleClose()
        fun onWordStylePick(preset: WordStylePreset, text: String)
    }

    private val previews = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(6f), ui.dp(4f), ui.dp(6f), ui.dp(4f))
    }
    private val scroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(previews)
    }
    private val status = ui.text("", 13f).apply {
        setTextColor(ui.colors.textHint)
        gravity = Gravity.CENTER
        visibility = GONE
    }
    private val input = TextView(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.START
        setTextColor(ui.colors.textPrimary)
        setHintTextColor(ui.colors.textHint)
        textSize = 16f
        setPadding(ui.dp(12f), 0, ui.dp(12f), 0)
        background = ui.rounded(ui.colors.keyNormal, 18)
    }
    private val previewBitmaps = mutableListOf<Bitmap>()

    init {
        orientation = VERTICAL
        setBackgroundColor(ui.colors.keyboardBackground)
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            addView(scroller, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(status, LayoutParams(0, LayoutParams.MATCH_PARENT, 0f))
        }, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(72f)))
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                ui.icon(R.drawable.ic_kb_arrow_left, context.getString(R.string.wordstyle_close)) {
                    listener.onWordStyleClose()
                },
                LayoutParams(ui.dp(48f), LayoutParams.MATCH_PARENT),
            )
            addView(input, LayoutParams(0, ui.dp(34f), 1f).apply { marginEnd = ui.dp(8f) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(42f)))
    }

    fun show(text: String, blockedReason: String?) {
        val hint = context.getString(R.string.wordstyle_hint)
        input.text = text
        input.hint = hint
        input.contentDescription = if (text.isEmpty()) hint else context.getString(R.string.search_query, hint, text)

        recycleBitmaps()
        previews.removeAllViews()

        if (blockedReason != null) {
            showStatus(blockedReason)
            return
        }

        val normalized = WordStylePolicy.normalizeText(text)
        if (normalized.isEmpty()) {
            showStatus(context.getString(R.string.wordstyle_empty_prompt))
            return
        }

        status.visibility = GONE
        (status.layoutParams as LayoutParams).weight = 0f
        scroller.visibility = VISIBLE

        val cardHeight = ui.dp(60f)
        for (preset in WordStylePreset.entries) {
            val bmp = WordStyleRenderer.renderBitmap(normalized, preset, ui.colors, previewScale = 0.45f) ?: continue
            previewBitmaps += bmp
            val cardWidth = ((bmp.width.toFloat() / bmp.height.coerceAtLeast(1)) * cardHeight).toInt()
                .coerceIn(ui.dp(72f), ui.dp(176f))
            val image = ImageView(context).apply {
                setImageBitmap(bmp)
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                contentDescription = context.getString(R.string.wordstyle_send_card, preset.label, normalized)
                background = ui.pressable(10)
                setPadding(ui.dp(2f), ui.dp(2f), ui.dp(2f), ui.dp(2f))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    listener.onWordStylePick(preset, normalized)
                }
            }
            previews.addView(image, LayoutParams(cardWidth, cardHeight).apply {
                marginEnd = ui.dp(8f)
            })
        }
        scroller.scrollTo(0, 0)
    }

    private fun showStatus(message: String) {
        status.text = message
        status.layoutParams = (status.layoutParams as LayoutParams).apply { weight = 1f; width = 0 }
        status.visibility = VISIBLE
        scroller.visibility = GONE
    }

    fun release() {
        recycleBitmaps()
        previews.removeAllViews()
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    private fun recycleBitmaps() {
        previewBitmaps.forEach { if (!it.isRecycled) it.recycle() }
        previewBitmaps.clear()
    }
}
