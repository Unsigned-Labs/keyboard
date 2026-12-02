package `in`.unsigned.keyboard.settings

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.PREF_TOOLBAR_ACTIONS
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.ToolbarActions
import `in`.unsigned.keyboard.ToolbarEntry

/** Pin toolbar actions and order them with Move up / Move down buttons. */
class ToolbarActionsFragment : Fragment() {
    private lateinit var list: LinearLayout
    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(requireContext())

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        val palette = SettingsPalette.of(context)
        val (scroll, content) = createSettingsScrollPage(context, palette)
        content.addView(
            createBackHeader(context, palette, getString(R.string.settings_toolbar_actions), "Choose and order the buttons above the keys.") {
                requireActivity().onBackPressedDispatcher.onBackPressed()
            },
        )
        list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(16)
            setPadding(pad, pad, pad, pad)
        }
        content.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        render()
        arguments?.getString("search_key")?.let { key ->
            scrollToSearchTag(scroll, content, key)
        }
        return scroll
    }

    private fun render() {
        val context = requireContext()
        val entries = ToolbarActions.parse(prefs.getString(PREF_TOOLBAR_ACTIONS, null))
        list.removeAllViews()
        list.addView(TextView(context).apply {
            setText(R.string.settings_toolbar_intro)
            setPadding(0, 0, 0, (12 * resources.displayMetrics.density).toInt())
        })
        entries.forEachIndexed { index, entry ->
            val label = getString(entry.action.label)
            list.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(CheckBox(context).apply {
                    tag = entry.action.id
                    text = label
                    isChecked = entry.pinned
                    setOnCheckedChangeListener { _, checked ->
                        save(entries.map { if (it.action == entry.action) it.copy(pinned = checked) else it })
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(arrow(R.drawable.ic_kb_arrow_up, getString(R.string.settings_toolbar_move_up, label), index > 0) {
                    save(ToolbarActions.move(entries, index, index - 1))
                })
                addView(arrow(R.drawable.ic_kb_arrow_down, getString(R.string.settings_toolbar_move_down, label), index < entries.lastIndex) {
                    save(ToolbarActions.move(entries, index, index + 1))
                })
            })
        }
    }

    private fun arrow(icon: Int, description: String, enabled: Boolean, onClick: () -> Unit) = ImageButton(requireContext()).apply {
        setImageResource(icon)
        contentDescription = description
        isEnabled = enabled
        imageAlpha = if (enabled) 255 else 80
        background = null
        setColorFilter(TextView(context).currentTextColor)
        setOnClickListener { onClick() }
    }

    private fun save(entries: List<ToolbarEntry>) {
        prefs.edit().putString(PREF_TOOLBAR_ACTIONS, ToolbarActions.serialize(entries)).apply()
        list.post { render() }
    }
}
