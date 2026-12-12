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
 * Explicit selected-text action bar above the keys: previews proposed changes (offline IndicTrans2
 * translation, case transforms, or saving a preferred spelling to private language memory) and
 * requires explicit Replace / Insert after / Save confirmation before modifying anything.
 */
@SuppressLint("ViewConstructor")
internal class SelectionActionBar(
    context: Context,
    private val ui: PanelUi,
    private val listener: Listener,
) : LinearLayout(context) {
    interface Listener {
        fun onSelectionActionClose()
        fun onSelectionTranslatePair(pair: LanguagePair)
        fun onSelectionTranslateModels()
        fun onSelectionReplace(proposed: String)
        fun onSelectionInsertAfter(proposed: String)
        fun onSelectionSaveMemory(text: String)
    }

    private sealed interface LanguagePickerState {
        data object Closed : LanguagePickerState
        data object PickingSource : LanguagePickerState
        data object PickingTarget : LanguagePickerState
    }

    private var mode = SelectionActionMode.TRANSLATE
    private var offer = TranslateOffer.NONE
    private var pair: LanguagePair? = null
    private var pickerState: LanguagePickerState = LanguagePickerState.Closed
    private var originalText = ""
    private var proposedText = ""
    private var incognitoMode = false

    private val tabTranslate = ui.text(context.getString(R.string.toolbar_translate), 13f) { switchMode(SelectionActionMode.TRANSLATE) }
    private val tabCase = ui.text(context.getString(R.string.selection_mode_case), 13f) { switchMode(SelectionActionMode.CASE) }
    private val tabRemember = ui.text(context.getString(R.string.selection_mode_remember), 13f) { switchMode(SelectionActionMode.REMEMBER) }

    private val sourceBtn = ui.text("", 13f) { pickLanguage(true) }.apply { background = ui.pressable(12, ui.colors.keyNormal) }
    private val targetBtn = ui.text("", 13f) { pickLanguage(false) }.apply { background = ui.pressable(12, ui.colors.keyNormal) }
    private val swapBtn = ui.icon(R.drawable.ic_kb_swap, context.getString(R.string.translate_swap)) { pair?.let { choose(it.swapped()) } }
    private val langRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(sourceBtn, LayoutParams(0, ui.dp(32f), 1f).apply { marginStart = ui.dp(8f) })
        addView(swapBtn, LayoutParams(ui.dp(44f), ui.dp(32f)))
        addView(targetBtn, LayoutParams(0, ui.dp(32f), 1f).apply { marginEnd = ui.dp(8f) })
    }
    private val langChoices = ChipRow(context, ui, 13f).apply { visibility = GONE }

    private val caseRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        setPadding(ui.dp(8f), ui.dp(2f), ui.dp(8f), ui.dp(2f))
        for ((label, kind) in listOf(
            "UPPER" to CaseTransform.UPPER,
            "lower" to CaseTransform.LOWER,
            "Title Case" to CaseTransform.TITLE,
        )) {
            addView(ui.text(label, 13f) {
                proposedText = SelectionActionPolicy.applyCase(originalText, kind)
                renderPreview()
            }.apply {
                background = ui.pressable(12, ui.colors.keyNormal)
            }, LayoutParams(0, ui.dp(32f), 1f).apply { setMargins(ui.dp(3f), 0, ui.dp(3f), 0) })
        }
    }

    private val diffOriginal = TextView(context).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(ui.colors.textHint)
        textSize = 12f
    }
    private val diffProposed = TextView(context).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(ui.colors.textPrimary)
        textSize = 14f
    }
    private val diffBox = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(ui.dp(10f), ui.dp(6f), ui.dp(10f), ui.dp(6f))
        background = ui.rounded(ui.colors.keyNormal, 12)
        addView(diffOriginal)
        addView(diffProposed)
    }

    private val modelsBtn = ui.text(context.getString(R.string.translate_get_models), 13f) {
        listener.onSelectionTranslateModels()
    }.apply {
        background = ui.pressable(12, ui.colors.keyFunctional)
        visibility = GONE
    }
    private val replaceBtn = ui.text(context.getString(R.string.selection_apply_replace), 13f) {
        if (proposedText.isNotEmpty()) listener.onSelectionReplace(proposedText)
    }.apply { background = ui.pressable(12, ui.colors.keyAction); setTextColor(ui.colors.textOnAction) }
    private val insertBtn = ui.text(context.getString(R.string.selection_apply_insert), 13f) {
        if (proposedText.isNotEmpty()) listener.onSelectionInsertAfter(proposedText)
    }.apply { background = ui.pressable(12, ui.colors.keyFunctional) }
    private val saveBtn = ui.text(context.getString(R.string.selection_save_memory), 13f) {
        if (originalText.isNotEmpty() && !incognitoMode) listener.onSelectionSaveMemory(originalText)
    }.apply {
        background = ui.pressable(12, ui.colors.keyAction)
        setTextColor(ui.colors.textOnAction)
        visibility = GONE
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(ui.colors.keyboardBackground)
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                ui.icon(R.drawable.ic_kb_arrow_left, context.getString(R.string.selection_action_close)) {
                    listener.onSelectionActionClose()
                },
                LayoutParams(ui.dp(44f), LayoutParams.MATCH_PARENT),
            )
            for (tab in listOf(tabTranslate, tabCase, tabRemember)) {
                addView(tab, LayoutParams(0, ui.dp(32f), 1f).apply { marginEnd = ui.dp(6f) })
            }
        }, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(40f)))
        addView(langRow, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(36f)))
        addView(langChoices, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(38f)))
        addView(caseRow, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(36f)))
        addView(diffBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            setMargins(ui.dp(8f), ui.dp(4f), ui.dp(8f), ui.dp(4f))
        })
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(ui.dp(8f), ui.dp(2f), ui.dp(8f), ui.dp(6f))
            addView(modelsBtn, LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(34f)).apply { marginEnd = ui.dp(6f) })
            addView(saveBtn, LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(34f)).apply { marginEnd = ui.dp(6f) })
            addView(insertBtn, LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(34f)).apply { marginEnd = ui.dp(6f) })
            addView(replaceBtn, LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(34f)))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** [initialPair] is null when no translation model is installed. */
    fun open(text: String, offer: TranslateOffer, initialPair: LanguagePair?, incognito: Boolean) {
        originalText = text
        proposedText = ""
        incognitoMode = incognito
        this.offer = offer
        show(initialPair)
        switchMode(SelectionActionMode.TRANSLATE)
    }

    private fun choose(next: LanguagePair) {
        val chosen = offer.choose(next) ?: return
        show(chosen)
        listener.onSelectionTranslatePair(chosen)
    }

    private fun show(next: LanguagePair?) {
        pair = next
        pickerState = LanguagePickerState.Closed
        langChoices.visibility = GONE
        sourceBtn.visibility = if (next == null) INVISIBLE else VISIBLE
        targetBtn.visibility = sourceBtn.visibility
        swapBtn.visibility = if (next != null && offer.offers(next.swapped())) VISIBLE else INVISIBLE
        if (next == null) return
        sourceBtn.text = translateLanguageName(next.source)
        sourceBtn.contentDescription = context.getString(R.string.translate_from, sourceBtn.text)
        targetBtn.text = offer.targetName(next.source, next.target)
        targetBtn.contentDescription = context.getString(R.string.translate_to, targetBtn.text)
    }

    fun showTranslationStatus(message: String, needsModels: Boolean = false) {
        if (mode != SelectionActionMode.TRANSLATE) return
        proposedText = ""
        diffOriginal.text = context.getString(R.string.selection_original_label, originalText)
        diffProposed.text = message
        modelsBtn.visibility = if (needsModels) VISIBLE else GONE
        replaceBtn.isEnabled = false
        insertBtn.isEnabled = false
    }

    fun showTranslationResult(translated: String) {
        if (mode != SelectionActionMode.TRANSLATE) return
        proposedText = translated
        modelsBtn.visibility = GONE
        renderPreview()
    }

    private fun switchMode(next: SelectionActionMode) {
        mode = next
        pickerState = LanguagePickerState.Closed
        langChoices.visibility = GONE
        for ((btn, m) in listOf(
            tabTranslate to SelectionActionMode.TRANSLATE,
            tabCase to SelectionActionMode.CASE,
            tabRemember to SelectionActionMode.REMEMBER,
        )) {
            btn.isSelected = mode == m
            btn.background = ui.pressable(12, if (mode == m) ui.colors.keyFunctional else ui.colors.keyNormal)
        }
        langRow.visibility = if (mode == SelectionActionMode.TRANSLATE) VISIBLE else GONE
        caseRow.visibility = if (mode == SelectionActionMode.CASE) VISIBLE else GONE
        modelsBtn.visibility = GONE
        when (mode) {
            SelectionActionMode.TRANSLATE -> {
                replaceBtn.visibility = VISIBLE
                insertBtn.visibility = VISIBLE
                saveBtn.visibility = GONE
                val pair = pair
                if (pair == null) {
                    showTranslationStatus(context.getString(R.string.translate_needs_model), needsModels = true)
                } else {
                    showTranslationStatus(context.getString(R.string.translate_working))
                    listener.onSelectionTranslatePair(pair)
                }
            }
            SelectionActionMode.CASE -> {
                replaceBtn.visibility = VISIBLE
                insertBtn.visibility = VISIBLE
                saveBtn.visibility = GONE
                proposedText = SelectionActionPolicy.applyCase(originalText, CaseTransform.TITLE)
                renderPreview()
            }
            SelectionActionMode.REMEMBER -> {
                replaceBtn.visibility = GONE
                insertBtn.visibility = GONE
                saveBtn.visibility = VISIBLE
                saveBtn.isEnabled = !incognitoMode && originalText.isNotEmpty()
                diffOriginal.text = context.getString(R.string.selection_original_label, originalText)
                diffProposed.text = if (incognitoMode) {
                    context.getString(R.string.selection_memory_incognito)
                } else {
                    context.getString(R.string.selection_memory_hint)
                }
            }
        }
    }

    private fun renderPreview() {
        diffOriginal.text = context.getString(R.string.selection_original_label, originalText)
        diffProposed.text = if (proposedText.isEmpty()) "" else context.getString(R.string.selection_preview_label, proposedText)
        val actionable = proposedText.isNotEmpty() && proposedText != originalText
        replaceBtn.isEnabled = actionable
        insertBtn.isEnabled = proposedText.isNotEmpty()
    }

    private fun pickLanguage(sourceSide: Boolean) {
        val pair = pair ?: return
        val targetState = if (sourceSide) LanguagePickerState.PickingSource else LanguagePickerState.PickingTarget
        if (pickerState == targetState) {
            pickerState = LanguagePickerState.Closed
            langChoices.visibility = GONE
            return
        }
        pickerState = targetState
        langChoices.show(languageChips(context, offer, pair, sourceSide, ::choose))
    }
}
