package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.translate.LanguagePair
import `in`.unsigned.keyboard.translate.TranslateOffer
import `in`.unsigned.keyboard.translate.translateLanguageName

/**
 * Translate bar above the keys: source and target language, swap, the text being typed (the
 * keyboard types into it, so phonetic styles work) and the state of its translation, which
 * goes straight into the app's field.
 */
@SuppressLint("ViewConstructor")
internal class TranslateBar(context: Context, private val ui: PanelUi, private val listener: Listener) : LinearLayout(context) {
    interface Listener {
        fun onTranslateClose()
        fun onTranslatePair(pair: LanguagePair)
        fun onTranslateModels()
    }

    private var offer = TranslateOffer.NONE
    private var pair: LanguagePair? = null
    private var picking: Boolean? = null // true: source, false: target, null: not picking
    private val source = ui.text("", 15f) { pick(true) }.apply { background = ui.pressable(14, ui.colors.keyNormal) }
    private val target = ui.text("", 15f) { pick(false) }.apply { background = ui.pressable(14, ui.colors.keyNormal) }
    private val swap = ui.icon(R.drawable.ic_kb_swap, context.getString(R.string.translate_swap)) { pair?.let { choose(it.swapped()) } }
    private val input = TextView(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.START
        setTextColor(ui.colors.textPrimary)
        setHintTextColor(ui.colors.textHint)
        textSize = 16f
        setPadding(ui.dp(12f), 0, ui.dp(12f), 0)
        background = ui.rounded(ui.colors.keyNormal, 18)
    }
    private val status = ui.text("", 13f).apply { setTextColor(ui.colors.textHint); gravity = Gravity.CENTER_VERTICAL or Gravity.START; setPadding(ui.dp(12f), 0, ui.dp(8f), 0) }
    private val action = ui.text(context.getString(R.string.translate_get_models), 14f) { listener.onTranslateModels() }.apply {
        background = ui.pressable(12, ui.colors.keyFunctional)
        visibility = GONE
    }
    private val choices = ChipRow(context, ui, 15f).apply { visibility = GONE }
    private val statusRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(status, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(action, LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(34f)).apply { marginEnd = ui.dp(8f) })
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(ui.colors.keyboardBackground)
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.icon(R.drawable.ic_kb_arrow_left, context.getString(R.string.translate_close)) { listener.onTranslateClose() },
                LayoutParams(ui.dp(48f), LayoutParams.MATCH_PARENT))
            addView(source, LayoutParams(0, ui.dp(36f), 1f))
            addView(swap, LayoutParams(ui.dp(48f), LayoutParams.MATCH_PARENT))
            addView(target, LayoutParams(0, ui.dp(36f), 1f).apply { marginEnd = ui.dp(8f) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44f)))
        addView(choices, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(44f)))
        addView(input, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(40f)).apply { setMargins(ui.dp(8f), 0, ui.dp(8f), 0) })
        addView(statusRow, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(38f)))
    }

    /** The directions installed models offer and the pair to show; a null pair when no model is installed. */
    fun setPair(offer: TranslateOffer, pair: LanguagePair?) {
        this.offer = offer
        show(pair)
    }

    private fun choose(next: LanguagePair) {
        val chosen = offer.choose(next) ?: return
        show(chosen)
        listener.onTranslatePair(chosen)
    }

    private fun show(pair: LanguagePair?) {
        this.pair = pair
        picking = null
        choices.visibility = GONE
        source.visibility = if (pair == null) INVISIBLE else VISIBLE
        target.visibility = source.visibility
        swap.visibility = if (pair != null && offer.offers(pair.swapped())) VISIBLE else INVISIBLE
        if (pair == null) {
            input.hint = ""
            return
        }
        source.text = translateLanguageName(pair.source)
        source.contentDescription = context.getString(R.string.translate_from, translateLanguageName(pair.source))
        target.text = offer.targetName(pair.source, pair.target)
        target.contentDescription = context.getString(R.string.translate_to, target.text)
        input.hint = context.getString(R.string.translate_hint, translateLanguageName(pair.source))
    }

    /** The typed text, as the active style writes it. */
    fun showInput(text: String) {
        input.text = text
        val pair = pair
        input.contentDescription = if (text.isEmpty() || pair == null) input.hint else context.getString(R.string.translate_input, translateLanguageName(pair.source), text)
    }

    /** [needsModels]: offer the way to Translation settings. */
    fun showStatus(message: String, needsModels: Boolean = false) {
        status.text = message
        action.visibility = if (needsModels) VISIBLE else GONE
        if (needsModels) announceForAccessibility(message)
    }

    private fun pick(sourceSide: Boolean) {
        val pair = pair ?: return
        if (picking == sourceSide) { picking = null; choices.visibility = GONE; return }
        picking = sourceSide
        choices.show(languageChips(context, offer, pair, sourceSide, ::choose))
    }
}
