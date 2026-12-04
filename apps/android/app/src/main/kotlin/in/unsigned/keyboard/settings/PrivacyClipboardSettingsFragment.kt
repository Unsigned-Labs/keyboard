package `in`.unsigned.keyboard.settings

import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.PREF_INCOGNITO
import `in`.unsigned.keyboard.PREF_LEARNING
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.panels.clipboardStore

/** Privacy & clipboard screen matching design-reference.html Screen 6 ("Privacy & clipboard"). */
class PrivacyClipboardSettingsFragment : Fragment(), RefreshableSettings {
    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(requireContext())
    private var scrollView: ScrollView? = null
    private var rootContent: LinearLayout? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        val palette = SettingsPalette.of(context)
        val (scroll, content) = createSettingsScrollPage(context, palette)
        scrollView = scroll
        rootContent = content
        render()
        return scroll
    }

    override fun onResume() {
        super.onResume()
        render()
        scrollView?.let { scroll ->
            rootContent?.let { content -> scrollToSearchTag(scroll, content, arguments?.getString("search_key")) }
        }
    }

    override fun refresh() {
        if (isAdded) render()
    }

    private fun render() {
        val context = context ?: return
        val content = rootContent ?: return
        val palette = SettingsPalette.of(context)

        val incog = prefs.getBoolean(PREF_INCOGNITO, false)
        val learn = prefs.getBoolean(PREF_LEARNING, true)
        val clip = prefs.getBoolean("clipboard_history", true)
        val recent = prefs.getBoolean("clipboard_recent_chip", true)
        val net = prefs.getBoolean("registry_access", false)

        val learnLine = when {
            incog -> getString(R.string.privacy_learn_incognito)
            learn -> getString(R.string.privacy_learn_on_device)
            else -> getString(R.string.privacy_learn_off)
        }
        val netLine = if (net) {
            getString(R.string.privacy_net_on)
        } else {
            getString(R.string.privacy_net_off)
        }

        content.removeAllViews()
        content.addView(
            createBackHeader(
                context,
                palette,
                getString(R.string.ui_nav_privacy),
                getString(R.string.privacy_subtitle),
            ) { requireActivity().onBackPressedDispatcher.onBackPressed() },
        )

        // Inverted Privacy Promise Card
        content.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18), context.dp(18), context.dp(18), context.dp(18))
            background = roundedDrawable(palette.invertedBg, context.dpF(20f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(20), context.dp(16), 0) }

            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(createIconView(context, R.drawable.ic_ui_shield_check, 28, palette.invertedInk).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = context.dp(12)
                })
                addView(TextView(context).apply {
                    text = getString(R.string.privacy_promise_title)
                    setTextColor(palette.invertedInk)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    typeface = SettingsTypography.bold(context)
                })
            })

            val bullets = listOf(
                getString(R.string.privacy_promise_no_account),
                learnLine,
                netLine,
            )
            bullets.forEachIndexed { idx, line ->
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = context.dp(if (idx == 0) 12 else 8) }
                    addView(TextView(context).apply {
                        text = "✓"
                        setTextColor(palette.invertedInk)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply { marginEnd = context.dp(10) }
                    })
                    addView(TextView(context).apply {
                        text = line
                        setTextColor(palette.invertedInk)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        typeface = SettingsTypography.body(context)
                        setLineSpacing(0f, 1.25f)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                })
            }
        })

        // TYPING
        content.addSettingsSection(palette, title = getString(R.string.ui_nav_typing)) {
            toggleRow(
                label = getString(R.string.settings_incognito),
                desc = getString(R.string.privacy_incognito_desc),
                checked = incog,
                tagKey = PREF_INCOGNITO,
            ) { next ->
                prefs.edit().putBoolean(PREF_INCOGNITO, next).apply()
                render()
            }
            toggleRow(
                label = getString(R.string.privacy_learning_title),
                desc = getString(R.string.privacy_learning_desc),
                checked = learn,
                dimmed = incog,
                tagKey = PREF_LEARNING,
            ) { next ->
                prefs.edit().putBoolean(PREF_LEARNING, next).apply()
                render()
            }
        }

        // CLIPBOARD
        content.addSettingsSection(palette, title = getString(R.string.privacy_section_clipboard)) {
            toggleRow(
                label = getString(R.string.privacy_clipboard_history),
                desc = getString(R.string.privacy_clipboard_history_desc),
                checked = clip,
                tagKey = "clipboard_history",
            ) { next -> prefs.edit().putBoolean("clipboard_history", next).apply() }
            toggleRow(
                label = getString(R.string.privacy_clipboard_recent),
                desc = getString(R.string.privacy_clipboard_recent_desc),
                checked = recent,
                tagKey = "clipboard_recent_chip",
            ) { next -> prefs.edit().putBoolean("clipboard_recent_chip", next).apply() }
            actionRow(
                label = getString(R.string.settings_clipboard_erase),
                desc = getString(R.string.privacy_clipboard_erase_desc),
                tagKey = "clipboard_erase",
            ) {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.settings_clipboard_erase)
                    .setMessage(R.string.privacy_clipboard_erase_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        runCatching { context.clipboardStore().erase() }
                        Toast.makeText(context, R.string.privacy_clipboard_erased, Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
        }

        // NETWORK
        content.addSettingsSection(palette, title = getString(R.string.privacy_section_network)) {
            toggleRow(
                label = getString(R.string.privacy_registry_access),
                desc = getString(R.string.privacy_registry_access_desc),
                checked = net,
                tagKey = "registry_access",
            ) { next ->
                prefs.edit().putBoolean("registry_access", next).apply()
                render()
            }
            noteRow(
                getString(if (net) R.string.privacy_registry_note_on else R.string.privacy_registry_note_off),
            )
        }
    }
}
