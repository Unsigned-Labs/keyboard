package `in`.unsigned.keyboard.settings

import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.PREF_INCOGNITO
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.packs.InputMethodInfo
import `in`.unsigned.keyboard.packs.PackRepository

/** Home screen matching design-reference.html Screen 1 ("Home"). */
class HomeSettingsFragment : Fragment(), RefreshableSettings {
    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(requireContext())
    private var scrollView: ScrollView? = null
    private var rootContent: LinearLayout? = null
    private var tryText: String = ""
    private var typingInLabel: TextView? = null
    private var quickTiles: LinearLayout? = null
    private val onPrefChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == LanguageSettings.PREF_CURRENT || key == LanguageSettings.PREF_ENABLED || key == null) {
            updateTypingIn()
        }
        if (key == null || QUICK_TOGGLES.any { it.first == key }) {
            val context = context
            val row = quickTiles
            if (context != null && row != null) fillQuickTiles(row, SettingsPalette.of(context))
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        tryText = savedInstanceState?.getString("try_text").orEmpty()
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

    override fun onStart() {
        super.onStart()
        prefs.registerOnSharedPreferenceChangeListener(onPrefChanged)
    }

    override fun onStop() {
        prefs.unregisterOnSharedPreferenceChangeListener(onPrefChanged)
        super.onStop()
    }

    override fun onDestroyView() {
        typingInLabel = null
        quickTiles = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("try_text", tryText)
        super.onSaveInstanceState(outState)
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
        val langSummary = resources.getQuantityString(
            R.plurals.ui_home_languages_summary,
            available.size,
            LanguageDisplay.homeLanguageNames(available, resources.configuration.locales[0]),
            available.size,
        )

        val imeManager = context.getSystemService(InputMethodManager::class.java)
        val isEnabled = imeManager.enabledInputMethodList.any { it.packageName == context.packageName }
        val defaultIme = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val isDefault = isEnabled && defaultIme.startsWith("${context.packageName}/")

        content.removeAllViews()

        // Top header: "Keyboard" + Search pill
        content.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(28), context.dp(20), 0)
            addView(TextView(context).apply {
                text = getString(R.string.ui_home_title)
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
                setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                letterSpacing = -0.02f
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.dp(48)
                setPadding(context.dp(14), 0, context.dp(14), 0)
                background = rippleDrawable(
                    palette.ripple,
                    roundedDrawable(palette.surfaceSubtle, context.dpF(24f)),
                    context.dpF(24f),
                )
                isClickable = true
                isFocusable = true
                contentDescription = getString(R.string.settings_search)
                addView(createIconView(context, R.drawable.ic_ui_search, 20, palette.inkMuted))
                addView(TextView(context).apply {
                    text = getString(R.string.ui_home_search_hint)
                    setTextColor(palette.inkMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = context.dp(10)
                    }
                })
                setOnClickListener { activity?.showSettingsSearch() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(48)).apply {
                topMargin = context.dp(16)
            })
        })

        // Inverted Hero Status + Try-it + Active Style card
        content.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18), context.dp(18), context.dp(18), context.dp(18))
            background = roundedDrawable(palette.invertedBg, context.dpF(20f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(20), context.dp(16), 0) }

            // Status row
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = !isDefault
                isFocusable = !isDefault
                addView(FrameLayout(context).apply {
                    background = roundedDrawable(palette.invertedInk, context.dpF(18f))
                    layoutParams = LinearLayout.LayoutParams(context.dp(36), context.dp(36)).apply {
                        marginEnd = context.dp(12)
                    }
                    addView(createIconView(
                        context,
                        if (isDefault) R.drawable.ic_ui_check else R.drawable.ic_ui_keys,
                        18,
                        palette.invertedBg,
                    ).apply {
                        layoutParams = FrameLayout.LayoutParams(context.dp(18), context.dp(18), Gravity.CENTER)
                    })
                })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(context).apply {
                        text = getString(
                            when {
                                isDefault -> R.string.ui_status_ready_title
                                isEnabled -> R.string.ui_status_enabled_title
                                else -> R.string.ui_status_disabled_title
                            },
                        )
                        setTextColor(palette.invertedInk)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                        setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                    })
                    addView(TextView(context).apply {
                        text = getString(
                            when {
                                isDefault -> R.string.ui_status_ready_desc
                                isEnabled -> R.string.ui_status_enabled_desc
                                else -> R.string.ui_status_disabled_desc
                            },
                        )
                        setTextColor(palette.invertedMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = context.dp(2) }
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (!isDefault) {
                    setOnClickListener {
                        if (isEnabled) imeManager.showInputMethodPicker()
                        else startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                    }
                }
            })

            if (!isDefault) {
                addView(TextView(context).apply {
                    text = getString(if (isEnabled) R.string.ui_status_choose_cta else R.string.ui_status_enable_cta)
                    setTextColor(palette.invertedBg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    minimumHeight = context.dp(44)
                    background = rippleDrawable(
                        palette.invertedRipple,
                        roundedDrawable(palette.invertedInk, context.dpF(12f)),
                        context.dpF(12f),
                    )
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        if (isEnabled) imeManager.showInputMethodPicker()
                        else startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(44)).apply {
                    topMargin = context.dp(12)
                })
            }

            // Try it label + live input
            addView(TextView(context).apply {
                text = getString(R.string.ui_try_it_label).uppercase()
                setTextColor(palette.invertedMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                letterSpacing = 0.06f
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(14) }
            })
            addView(EditText(context).apply {
                setText(tryText)
                setSelection(tryText.length)
                hint = getString(R.string.ui_try_it_hint)
                setTextColor(palette.invertedInk)
                setHintTextColor(palette.invertedMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                isSingleLine = true
                setPadding(context.dp(14), 0, context.dp(14), 0)
                background = roundedDrawable(
                    fill = palette.invertedBg,
                    radiusPx = context.dpF(12f),
                    strokeColor = palette.invertedInk,
                    strokeWidthPx = context.dp(1.5f),
                )
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        tryText = s?.toString().orEmpty()
                    }
                    override fun afterTextChanged(s: android.text.Editable?) {}
                })
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(48)).apply {
                topMargin = context.dp(6)
            })

            // Active typing style switcher pill
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.dp(44)
                setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
                background = rippleDrawable(
                    palette.ripple,
                    roundedDrawable(palette.invertedInk, context.dpF(12f)),
                    context.dpF(12f),
                )
                isClickable = true
                isFocusable = true
                addView(createIconView(context, R.drawable.ic_ui_globe, 18, palette.invertedBg))
                addView(TextView(context).apply {
                    typingInLabel = this
                    text = typingInText(palette, available)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = context.dp(10)
                        marginEnd = context.dp(8)
                    }
                })
                addView(TextView(context).apply {
                    text = getString(R.string.ui_change)
                    setTextColor(palette.invertedBg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                    paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
                })
                setOnClickListener { activity?.showLanguages() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(14)
            })
        })

        // 3-column Quick Toggle Tiles: Incognito, Swipe typing, Key sound
        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(16), context.dp(16), 0) }
        }
        quickTiles = quickRow
        fillQuickTiles(quickRow, palette)
        content.addView(quickRow)

        // Add Indian languages onboarding re-entry card
        content.addSettingsSection(palette, topMarginDp = 16) {
            customRow(homeNavRow(
                palette,
                R.drawable.ic_ui_globe,
                getString(R.string.onboarding_add_languages_button),
                getString(R.string.onboarding_home_card_desc),
            ) {
                activity?.showOnboarding()
            })
        }

        // 7-row Grouped Settings Nav Card
        content.addSettingsSection(palette, topMarginDp = 16) {
            customRow(homeNavRow(palette, R.drawable.ic_ui_globe, getString(R.string.ui_nav_languages), langSummary) {
                activity?.showLanguages()
            })
            customRow(homeNavRow(palette, R.drawable.ic_ui_look, getString(R.string.ui_nav_look), getString(R.string.ui_nav_look_desc)) {
                activity?.showLookLayout()
            })
            customRow(homeNavRow(palette, R.drawable.ic_ui_typing, getString(R.string.ui_nav_typing), getString(R.string.ui_nav_typing_desc)) {
                activity?.showTyping()
            })
            customRow(homeNavRow(palette, R.drawable.ic_ui_keys, getString(R.string.ui_nav_keys), getString(R.string.ui_nav_keys_desc)) {
                activity?.showKeysFeedback()
            })
            customRow(homeNavRow(palette, R.drawable.ic_ui_shield_check, getString(R.string.ui_nav_privacy), getString(R.string.ui_nav_privacy_desc)) {
                activity?.showPrivacyClipboard()
            })
            customRow(homeNavRow(palette, R.drawable.ic_ui_packs, getString(R.string.ui_nav_packs), getString(R.string.ui_nav_packs_desc)) {
                activity?.showLanguageResources()
            })
            customRow(homeNavRow(palette, R.drawable.ic_ui_backup, getString(R.string.ui_nav_backup), getString(R.string.ui_nav_backup_desc)) {
                activity?.showBackupRestore()
            })
        }
    }

    private fun fillQuickTiles(row: LinearLayout, palette: SettingsPalette) {
        row.removeAllViews()
        QUICK_TOGGLES.forEachIndexed { idx, (prefKey, labelRes, defaultVal) ->
            val on = prefs.getBoolean(prefKey, defaultVal)
            row.addView(quickTile(palette, getString(labelRes), on) {
                prefs.edit().putBoolean(prefKey, !on).apply()
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = row.context.dp(8)
            })
        }
    }

    private fun updateTypingIn() {
        val context = context ?: return
        val label = typingInLabel ?: return
        PackRepository.ensureLoaded(context)
        label.text = typingInText(SettingsPalette.of(context), PackRepository.typingMethods())
    }

    private fun typingInText(palette: SettingsPalette, available: List<InputMethodInfo>): CharSequence {
        val enabled = LanguageSettings.enabled(available, prefs.getStringSet(LanguageSettings.PREF_ENABLED, null))
        val current = LanguageSettings.current(
            enabled,
            prefs.getString(LanguageSettings.PREF_CURRENT, null) ?: PackRepository.defaultInputMethod(),
        )
        val styleLabel = current?.name.orEmpty()
        val prefix = getString(R.string.ui_typing_in_prefix) + " "
        return SpannableStringBuilder(prefix).apply {
            setSpan(ForegroundColorSpan(palette.inkMuted), 0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val start = length
            append(styleLabel)
            setSpan(ForegroundColorSpan(palette.invertedBg), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun quickTile(
        palette: SettingsPalette,
        label: String,
        on: Boolean,
        onClick: () -> Unit,
    ): LinearLayout {
        val context = requireContext()
        val fg = if (on) palette.invertedInk else palette.ink
        val bg = if (on) palette.invertedBg else palette.surface
        val stroke = if (on) palette.invertedBg else palette.borderStrong
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = context.dp(76)
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            background = rippleDrawable(
                if (on) palette.invertedRipple else palette.ripple,
                roundedDrawable(bg, context.dpF(16f), stroke, context.dp(1)),
                context.dpF(16f),
            )
            isClickable = true
            isFocusable = true
            val labelView = TextView(context).apply {
                text = label
                setTextColor(fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                setLineSpacing(0f, 1.15f)
            }
            addView(labelView)
            addView(View(context), LinearLayout.LayoutParams(0, context.dp(10), 1f))
            addView(TextView(context).apply {
                text = getString(if (on) R.string.ui_state_on else R.string.ui_state_off)
                setTextColor(fg)
                alpha = 0.75f
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            actAsCheckable("android.widget.Switch", { label }, { on }, labelView = labelView)
            setOnClickListener { onClick() }
        }
    }

    private fun homeNavRow(
        palette: SettingsPalette,
        @DrawableRes iconRes: Int,
        title: String,
        subtitle: String,
        onClick: () -> Unit,
    ): LinearLayout {
        val context = requireContext()
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(68)
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
            background = rippleDrawable(palette.ripple)
            isClickable = true
            isFocusable = true
            addView(FrameLayout(context).apply {
                background = roundedDrawable(palette.iconTile, context.dpF(12f))
                layoutParams = LinearLayout.LayoutParams(context.dp(40), context.dp(40)).apply {
                    marginEnd = context.dp(14)
                }
                addView(createIconView(context, iconRes, 20, palette.ink).apply {
                    layoutParams = FrameLayout.LayoutParams(context.dp(20), context.dp(20), Gravity.CENTER)
                })
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = title
                    setTextColor(palette.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                })
                addView(TextView(context).apply {
                    text = subtitle
                    setTextColor(palette.inkMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setLineSpacing(0f, 1.25f)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = context.dp(2) }
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8)
            })
            addView(createIconView(context, R.drawable.ic_ui_chevron_right, 18, palette.inkMuted))
            setOnClickListener { onClick() }
        }
    }

    private companion object {
        /** Home's quick switches: preference key, label and default. */
        val QUICK_TOGGLES = listOf(
            Triple(PREF_INCOGNITO, R.string.ui_quick_incognito, false),
            Triple("swipe_typing", R.string.ui_quick_swipe, true),
            Triple("sound", R.string.ui_quick_sound, true),
        )
    }
}
