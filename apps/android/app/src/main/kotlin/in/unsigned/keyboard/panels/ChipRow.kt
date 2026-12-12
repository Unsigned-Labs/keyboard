package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.translate.LanguagePair
import `in`.unsigned.keyboard.translate.TranslateOffer
import `in`.unsigned.keyboard.translate.translateLanguageName

/**
 * A horizontally scrolling row of choice chips, so a list of any length fits (a translation
 * manifest may offer up to 50 languages). The selected chip is scrolled into view and is
 * reported as selected to accessibility services.
 */
@SuppressLint("ViewConstructor")
internal class ChipRow(context: Context, private val ui: PanelUi, private val sizeSp: Float) : HorizontalScrollView(context) {
    class Chip(val label: String, val description: String, val selected: Boolean, val onClick: () -> Unit)

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(4f), 0, ui.dp(4f), 0)
    }

    init {
        isHorizontalScrollBarEnabled = false
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    fun show(chips: List<Chip>) {
        row.removeAllViews()
        var selected: View? = null
        for (chip in chips) {
            val view = ui.text(chip.label, sizeSp, chip.onClick).apply {
                isSelected = chip.selected
                contentDescription = chip.description
                setPadding(ui.dp(14f), 0, ui.dp(14f), 0)
                background = ui.pressable(14, if (chip.selected) ui.colors.keyFunctional else ui.colors.keyNormal)
            }
            row.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT).apply {
                setMargins(ui.dp(4f), ui.dp(4f), ui.dp(4f), ui.dp(4f))
            })
            if (chip.selected) selected = view
        }
        scrollTo(0, 0)
        selected?.let { view -> post { scrollTo(view.left - ui.dp(8f), 0) } }
        visibility = VISIBLE
    }
}

/** Chips for the languages [offer] has on one side of [pair]; picking one calls [choose] with the new pair. */
internal fun languageChips(context: Context, offer: TranslateOffer, pair: LanguagePair, sourceSide: Boolean, choose: (LanguagePair) -> Unit) =
    (if (sourceSide) offer.sources else offer.targets(pair.source)).map { language ->
        val name = if (sourceSide) translateLanguageName(language) else offer.targetName(pair.source, language)
        val description = context.getString(if (sourceSide) R.string.translate_from else R.string.translate_to, name)
        ChipRow.Chip(name, description, selected = language == (if (sourceSide) pair.source else pair.target)) {
            choose(if (sourceSide) pair.withSource(language) else pair.withTarget(language))
        }
    }
