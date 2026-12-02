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
            incog -> "Incognito is on: nothing is learned."
            learn -> "Learning happens on the phone only."
            else -> "Learning is off."
        }
        val netLine = if (net) {
            "Registry access is on, used only when you ask."
        } else {
            "Offline. The keyboard never uses the network."
        }

        content.removeAllViews()
        content.addView(
            createBackHeader(
                context,
                palette,
                getString(R.string.ui_nav_privacy),
                "What the keyboard remembers, and when it goes online.",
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
                    text = "Your typing stays on this phone"
                    setTextColor(palette.invertedInk)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                })
            })

            val bullets = listOf(
                "No account. Nothing you type is sent anywhere.",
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
                        setLineSpacing(0f, 1.25f)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                })
            }
        })

        // TYPING
        content.addSettingsSection(palette, title = "Typing") {
            toggleRow(
                label = "Incognito typing",
                desc = "No suggestions, nothing learned or saved. Password fields are always private.",
                checked = incog,
                tagKey = PREF_INCOGNITO,
            ) { next ->
                prefs.edit().putBoolean(PREF_INCOGNITO, next).apply()
                render()
            }
            toggleRow(
                label = "Learn from my typing",
                desc = "Remember your words and word pairs. Never in incognito or private fields.",
                checked = learn,
                dimmed = incog,
                tagKey = PREF_LEARNING,
            ) { next ->
                prefs.edit().putBoolean(PREF_LEARNING, next).apply()
                render()
            }
        }

        // CLIPBOARD
        content.addSettingsSection(palette, title = "Clipboard") {
            toggleRow(
                label = "Clipboard history",
                desc = "Keep copied text for 1 hour. Skips anything marked sensitive or copied in private fields.",
                checked = clip,
                tagKey = "clipboard_history",
            ) { next -> prefs.edit().putBoolean("clipboard_history", next).apply() }
            toggleRow(
                label = "Suggest what I just copied",
                desc = "Show text copied in the last minute above the keys",
                checked = recent,
                tagKey = "clipboard_recent_chip",
            ) { next -> prefs.edit().putBoolean("clipboard_recent_chip", next).apply() }
            actionRow(
                label = "Erase clipboard history",
                desc = "Deletes every clip, pinned ones too",
                tagKey = "clipboard_erase",
            ) {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.settings_clipboard_erase)
                    .setMessage("Deletes every clip, pinned ones too.")
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        runCatching { context.clipboardStore().erase() }
                        Toast.makeText(context, "Clipboard history erased", Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
        }

        // NETWORK
        content.addSettingsSection(palette, title = "Network") {
            toggleRow(
                label = "Pack registry access",
                desc = "Only used when you browse, download or check for updates. Update checks send pack IDs and versions only.",
                checked = net,
                tagKey = "registry_access",
            ) { next ->
                prefs.edit().putBoolean("registry_access", next).apply()
                render()
            }
            noteRow(
                if (net) "Connected to registry.keyboard.unsigned.in. It never checks on its own."
                else "Offline. Turning this off cancels any request; installed packs keep working.",
            )
        }
    }
}
