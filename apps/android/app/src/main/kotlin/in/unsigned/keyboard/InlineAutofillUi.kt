package `in`.unsigned.keyboard

import android.content.Context
import android.os.Build
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import kotlin.math.roundToInt

internal class InlineSession {
    private var generation = 0L
    fun advance(): Long = ++generation
    fun isCurrent(token: Long) = generation == token
}

/**
 * Places views rendered by the autofill service's process. The keyboard never sees the
 * dataset values: a tap on a chip is handled by the platform, which fills the field itself.
 */
internal class InlineAutofillUi(private val context: Context) {
    private val session = InlineSession()
    private val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    val view = HorizontalScrollView(context).apply {
        visibility = View.GONE
        isHorizontalScrollBarEnabled = false
        addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    fun clear() {
        session.advance()
        row.removeAllViews()
        view.visibility = View.GONE
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun request(): InlineSuggestionsRequest {
        val styles = UiVersions.newStylesBuilder().addStyle(InlineSuggestionUi.newStyleBuilder().build()).build()
        val chip = InlinePresentationSpec.Builder(Size(dp(48), dp(32)), Size(dp(320), dp(36)))
            .setStyle(styles).build()
        return InlineSuggestionsRequest.Builder(listOf(chip)).setMaxSuggestionCount(MAX_CHIPS).build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun show(response: InlineSuggestionsResponse, shown: (Boolean) -> Unit) {
        clear()
        val suggestions = response.inlineSuggestions.take(MAX_CHIPS)
        shown(false)
        if (suggestions.isEmpty()) return
        val token = session.advance()
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        for (suggestion in suggestions) {
            val slot = FrameLayout(context)
            row.addView(slot, LinearLayout.LayoutParams(wrap, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginStart = dp(4); marginEnd = dp(4)
            })
            suggestion.inflate(context, Size(wrap, wrap), context.mainExecutor) { content ->
                if (content != null && session.isCurrent(token)) {
                    val size = content.layoutParams
                    slot.addView(content, FrameLayout.LayoutParams(size?.width ?: wrap, size?.height ?: wrap, Gravity.CENTER_VERTICAL))
                    if (view.visibility != View.VISIBLE) {
                        view.visibility = View.VISIBLE
                        shown(true)
                    }
                }
            }
        }
    }

    private companion object { const val MAX_CHIPS = 6 }
}
