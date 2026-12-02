package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import `in`.unsigned.keyboard.R

/**
 * Search box shown above the keys while emoji or clips are searched: the keyboard itself types
 * the query, so every typing style (including phonetic Indic ones) can search.
 */
@SuppressLint("ViewConstructor")
internal class SearchBar(context: Context, private val ui: PanelUi, private val onClose: () -> Unit) : LinearLayout(context) {
    data class Result(val label: String, val description: String, val onClick: () -> Unit)

    private val results = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val scroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(results)
    }
    private val query = TextView(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.START
        setTextColor(ui.colors.textPrimary)
        setHintTextColor(ui.colors.textHint)
        textSize = 16f
        setPadding(ui.dp(12f), 0, ui.dp(12f), 0)
        background = ui.rounded(ui.colors.keyNormal, 18)
    }
    private val empty = ui.text("", 14f).apply { setTextColor(ui.colors.textHint) }

    init {
        orientation = VERTICAL
        setBackgroundColor(ui.colors.keyboardBackground)
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            addView(scroller, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(empty, LayoutParams(0, LayoutParams.MATCH_PARENT, 0f))
        }, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(48f)))
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.icon(R.drawable.ic_kb_arrow_left, context.getString(R.string.search_close)) { onClose() },
                LayoutParams(ui.dp(48f), LayoutParams.MATCH_PARENT))
            addView(query, LayoutParams(0, ui.dp(34f), 1f).apply { marginEnd = ui.dp(8f) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, ui.dp(42f)))
    }

    fun show(text: String, hint: String, found: List<Result>, emptyText: String, large: Boolean) {
        query.text = text
        query.hint = hint
        query.contentDescription = if (text.isEmpty()) hint else context.getString(R.string.search_query, hint, text)
        results.removeAllViews()
        for (result in found) {
            results.addView(ui.text(result.label, if (large) 26f else 14f) { result.onClick() }.apply {
                contentDescription = result.description
                maxLines = 1
                maxWidth = ui.dp(if (large) 64f else 180f)
                ellipsize = TextUtils.TruncateAt.END
                if (!large) background = ui.pressable(14, ui.colors.keyNormal)
            }, LayoutParams(if (large) ui.dp(52f) else LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
                if (!large) setMargins(ui.dp(4f), ui.dp(6f), ui.dp(4f), ui.dp(6f))
            })
        }
        scroller.scrollTo(0, 0)
        val showEmpty = found.isEmpty() && text.isNotBlank()
        empty.text = emptyText
        empty.layoutParams = (empty.layoutParams as LayoutParams).apply { weight = if (showEmpty) 1f else 0f; width = 0 }
        empty.visibility = if (showEmpty) VISIBLE else GONE
        scroller.visibility = if (showEmpty) GONE else VISIBLE
    }
}
