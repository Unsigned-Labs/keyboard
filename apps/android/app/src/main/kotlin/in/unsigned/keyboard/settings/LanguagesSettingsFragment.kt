package `in`.unsigned.keyboard.settings

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.packs.PackRepository

/** Languages screen matching design-reference.html Screen 2 ("Languages"). */
class LanguagesSettingsFragment : Fragment(), RefreshableSettings {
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
        val activity = activity as? SettingsActivity

        PackRepository.ensureLoaded(context)
        val available = PackRepository.typingMethods()
        val usingFallback = available.singleOrNull()?.fallback == true
        val saved = prefs.getStringSet(LanguageSettings.PREF_ENABLED, null)
        val enabledList = LanguageSettings.enabled(available, saved)
        val enabledIds = enabledList.mapTo(mutableSetOf()) { it.id }
        val current = LanguageSettings.current(
            enabledList,
            prefs.getString(LanguageSettings.PREF_CURRENT, null) ?: PackRepository.defaultInputMethod(),
        )
        val groups = LanguageDisplay.groupMethods(available, resources.configuration.locales[0])
        val shownIds = available.mapTo(mutableSetOf()) { it.id }

        content.removeAllViews()
        content.addView(
            createBackHeader(
                context,
                palette,
                getString(R.string.ui_nav_languages),
                getString(R.string.ui_languages_subtitle),
            ) { requireActivity().onBackPressedDispatcher.onBackPressed() },
        )

        groups.forEachIndexed { groupIdx, group ->
            val onCount = group.styles.count { it.method.id in enabledIds }
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedDrawable(palette.surface, context.dpF(16f), palette.border, context.dp(1))
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(context.dp(16), context.dp(24), context.dp(16), 0) }
                if (groupIdx == 0) tag = LanguageSettings.PREF_CURRENT
            }

            // Card header: English / Hindi हिन्दी   N of M on globe key
            card.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(16), context.dp(16), context.dp(16), context.dp(10))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.BOTTOM
                    addView(TextView(context).apply {
                        text = group.displayName
                        setTextColor(palette.ink)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                        setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                    })
                    if (group.nativeName.isNotEmpty()) {
                        addView(TextView(context).apply {
                            text = group.nativeName
                            setTextColor(palette.inkMuted)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply { marginStart = context.dp(10) }
                        })
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(context).apply {
                    text = getString(R.string.ui_globe_count, onCount, group.styles.size)
                    setTextColor(palette.inkMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                })
            })

            for (style in group.styles) {
                val isCurrent = current?.id == style.method.id
                val isGlobe = style.method.id in enabledIds
                card.addView(View(context).apply {
                    setBackgroundColor(palette.border)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1))
                })
                card.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    minimumHeight = context.dp(64)
                    if (style.method.id == current?.id) tag = LanguageSettings.PREF_ENABLED

                    // Left: radio tap target to activate style immediately
                    // The style column sets the row's height; the divider and globe column fill it.
                    // Were all three MATCH_PARENT, a page shorter than the screen (fillViewport)
                    // would hand the row the whole viewport.
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = context.dp(64)
                        setPadding(context.dp(16), context.dp(12), context.dp(12), context.dp(12))
                        background = rippleDrawable(palette.ripple)
                        isClickable = !usingFallback
                        isFocusable = !usingFallback
                        addView(MonochromeRadioDot(context, palette).apply {
                            selectedDot = isCurrent
                            layoutParams = LinearLayout.LayoutParams(context.dp(22), context.dp(22)).apply {
                                marginEnd = context.dp(14)
                            }
                        })
                        val nameView = TextView(context).apply {
                            text = style.styleName
                            setTextColor(palette.ink)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        }
                        addView(LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(nameView)
                            for (line in listOfNotNull(style.method.description, style.example)) {
                                addView(TextView(context).apply {
                                    text = line
                                    setTextColor(palette.inkMuted)
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                                    layoutParams = LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ).apply { topMargin = context.dp(3) }
                                })
                            }
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        actAsCheckable("android.widget.RadioButton", { style.styleName }, { isCurrent }, labelView = nameView)
                        setOnClickListener {
                            if (usingFallback) return@setOnClickListener
                            val editor = prefs.edit().putString(LanguageSettings.PREF_CURRENT, style.method.id)
                            if (!isGlobe) {
                                val nextSelected = enabledIds + style.method.id
                                LanguageSettings.updateEnabled(saved, shownIds, nextSelected)?.let {
                                    editor.putStringSet(LanguageSettings.PREF_ENABLED, it)
                                }
                            }
                            editor.apply()
                            render()
                        }
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                    // Vertical divider
                    addView(View(context).apply {
                        setBackgroundColor(palette.border)
                        layoutParams = LinearLayout.LayoutParams(context.dp(1), ViewGroup.LayoutParams.MATCH_PARENT)
                    })

                    // Right: 72dp Globe key checkbox
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding(context.dp(4), context.dp(8), context.dp(4), context.dp(8))
                        background = rippleDrawable(palette.ripple)
                        isClickable = !usingFallback
                        isFocusable = !usingFallback
                        addView(createCheckboxBadge(context, palette, isGlobe))
                        val globeLabel = TextView(context).apply {
                            text = getString(R.string.ui_globe_key)
                            setTextColor(palette.inkMuted)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                            gravity = Gravity.CENTER
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ).apply { topMargin = context.dp(4) }
                        }
                        addView(globeLabel)
                        actAsCheckable(
                            "android.widget.CheckBox",
                            { getString(R.string.ui_globe_key_aria, style.styleName) },
                            { isGlobe },
                            labelView = globeLabel,
                        )
                        setOnClickListener {
                            if (usingFallback) return@setOnClickListener
                            val next = if (isGlobe) enabledIds - style.method.id else enabledIds + style.method.id
                            val updated = LanguageSettings.updateEnabled(saved, shownIds, next)
                            if (updated == null) {
                                Toast.makeText(context, R.string.ui_globe_last_style, Toast.LENGTH_SHORT).show()
                                return@setOnClickListener
                            }
                            val editor = prefs.edit().putStringSet(LanguageSettings.PREF_ENABLED, updated)
                            if (isCurrent && !next.contains(style.method.id)) {
                                val fallbackCurrent = available.firstOrNull { it.id in next }
                                if (fallbackCurrent != null) {
                                    editor.putString(LanguageSettings.PREF_CURRENT, fallbackCurrent.id)
                                }
                            }
                            editor.apply()
                            render()
                        }
                    }, LinearLayout.LayoutParams(context.dp(72), ViewGroup.LayoutParams.MATCH_PARENT))
                })
            }

            content.addView(card)
        }

        // More section
        val imeManager = context.getSystemService(InputMethodManager::class.java)
        val isImeOn = imeManager.enabledInputMethodList.any { it.packageName == context.packageName }
        content.addSettingsSection(
            palette,
            title = getString(R.string.ui_languages_more),
            footer = resources.getQuantityString(R.plurals.ui_languages_footer, enabledIds.size, enabledIds.size),
        ) {
            navRow(
                label = getString(R.string.onboarding_add_languages_button),
                desc = getString(R.string.onboarding_home_card_desc),
                tagKey = "add_language",
            ) { activity?.showOnboarding() }
            navRow(
                label = getString(R.string.ui_nav_packs),
                desc = getString(R.string.ui_nav_packs_desc),
            ) { activity?.showLanguageResources() }
            navRow(
                label = getString(R.string.ui_android_setup),
                desc = getString(R.string.ui_android_setup_desc),
                value = getString(if (isImeOn) R.string.ui_state_on else R.string.ui_state_off),
                tagKey = "enable_keyboard",
            ) {
                if (isImeOn) imeManager.showInputMethodPicker()
                else startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        }
    }
}
