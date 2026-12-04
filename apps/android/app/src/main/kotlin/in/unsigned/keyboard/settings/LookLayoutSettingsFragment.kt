package `in`.unsigned.keyboard.settings

import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.PREF_ARROW_ROW
import `in`.unsigned.keyboard.PREF_EMOJI_KEY
import `in`.unsigned.keyboard.PREF_NUMBER_ROW
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.theme.AppTheme
import kotlin.math.roundToInt

/** Look & layout screen matching design-reference.html Screen 3 ("Look & layout"). */
class LookLayoutSettingsFragment : Fragment(), RefreshableSettings {
    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(requireContext())
    private var scrollView: ScrollView? = null
    private var rootContent: LinearLayout? = null
    private var previewContainer: FrameLayout? = null
    private var previewSummaryView: TextView? = null
    private var orientationTab: String = "Portrait"

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        orientationTab = savedInstanceState?.getString("orient") ?: "Portrait"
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

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("orient", orientationTab)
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
        val mode = prefs.getString("keyboard_mode", "FULL") ?: "FULL"
        val themeCode = AppTheme.selection(prefs.getString(AppTheme.PREF_KEY, null))
        val keyHeightPortrait = prefs.getInt("height_portrait", 100).coerceIn(70, 150)
        val keyHeightLandscape = prefs.getInt("height_landscape", 100).coerceIn(70, 150)
        val floatingWidth = prefs.getInt("floating_width", 70).coerceIn(50, 100)
        val numberRow = prefs.getBoolean(PREF_NUMBER_ROW, false)
        val arrows = prefs.getBoolean(PREF_ARROW_ROW, false)
        val emojiKey = prefs.getBoolean(PREF_EMOJI_KEY, true)
        val selectedThemeId = prefs.getString("keyboard_theme", null)
        val selectedThemeName = PackRepository.packs()
            .firstOrNull { it.kind == "theme" && it.active && it.id == selectedThemeId }
            ?.name ?: getString(R.string.look_theme_default)

        content.removeAllViews()
        content.addView(
            createBackHeader(
                context,
                palette,
                getString(R.string.ui_nav_look),
                getString(R.string.look_subtitle),
            ) { requireActivity().onBackPressedDispatcher.onBackPressed() },
        )

        // Live Keyboard Preview Card
        val previewCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(palette.surface, context.dpF(20f), palette.border, context.dp(1))
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(20), context.dp(16), 0) }
        }
        val summaryLabel = TextView(context).apply {
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = SettingsTypography.body(context)
        }
        previewSummaryView = summaryLabel
        previewCard.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            addView(TextView(context).apply {
                text = getString(R.string.look_preview_header)
                setTextColor(palette.inkMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = SettingsTypography.bold(context)
                letterSpacing = 0.06f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(summaryLabel)
        })
        val stageHost = FrameLayout(context).apply {
            setBackgroundColor(palette.surface)
            minimumHeight = context.dp(140)
        }
        previewContainer = stageHost
        previewCard.addView(stageHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(previewCard)
        updatePreview(palette)

        // LAYOUT 3-column mode grid (5 modes)
        val modesSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "keyboard_mode"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(28), context.dp(16), 0) }
        }
        modesSection.addView(TextView(context).apply {
            text = getString(R.string.look_section_layout)
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = SettingsTypography.bold(context)
            letterSpacing = 0.06f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(4), 0, context.dp(4), context.dp(8)) }
        })
        val modeItems = listOf(
            "FULL" to getString(R.string.look_mode_full),
            "LEFT" to getString(R.string.look_mode_left),
            "RIGHT" to getString(R.string.look_mode_right),
            "SPLIT" to getString(R.string.look_mode_split),
            "FLOATING" to getString(R.string.look_mode_floating),
        )
        for (rowModes in modeItems.chunked(3)) {
            val rowView = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = if (modesSection.childCount > 1) context.dp(8) else 0 }
            }
            for (i in 0 until 3) {
                val item = rowModes.getOrNull(i)
                val child: View = if (item != null) {
                    modeCard(palette, item.first, item.second, mode == item.first) {
                        prefs.edit().putString("keyboard_mode", item.first).apply()
                        render()
                    }
                } else {
                    View(context)
                }
                rowView.addView(child, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = context.dp(8)
                })
            }
            modesSection.addView(rowView)
        }
        content.addView(modesSection)

        // THEME section
        content.addSettingsSection(
            palette,
            title = getString(R.string.look_section_theme),
            footer = getString(R.string.look_theme_footer),
        ) {
            segmentedRow(
                options = listOf(
                    "SYSTEM" to getString(R.string.look_theme_system),
                    "DEFAULT_LIGHT" to getString(R.string.look_theme_light),
                    "DEFAULT_DARK" to getString(R.string.look_theme_dark),
                ),
                selectedValue = themeCode,
                tagKey = AppTheme.PREF_KEY,
            ) { next ->
                prefs.edit().putString(AppTheme.PREF_KEY, next).apply()
            }
            navRow(
                label = getString(R.string.look_keyboard_themes),
                desc = getString(R.string.look_keyboard_themes_desc),
                value = selectedThemeName,
                tagKey = "keyboard_themes",
            ) { activity?.showThemes() }
        }

        // SIZE section
        content.addSettingsSection(palette, title = getString(R.string.look_section_size)) {
            segmentedRow(
                options = listOf(
                    "Portrait" to getString(R.string.look_orientation_portrait),
                    "Landscape" to getString(R.string.look_orientation_landscape),
                ),
                selectedValue = orientationTab,
            ) { next ->
                orientationTab = next
                render()
            }
            if (orientationTab == "Portrait") {
                sliderRow(
                    label = getString(R.string.look_key_height),
                    min = 70,
                    max = 150,
                    step = 5,
                    value = keyHeightPortrait,
                    format = { getString(R.string.look_percent, it) },
                    tagKey = "height_portrait",
                ) { next ->
                    prefs.edit().putInt("height_portrait", next).apply()
                    updatePreview(palette)
                }
            } else {
                sliderRow(
                    label = getString(R.string.look_key_height),
                    min = 70,
                    max = 150,
                    step = 5,
                    value = keyHeightLandscape,
                    format = { getString(R.string.look_percent, it) },
                    tagKey = "height_landscape",
                ) { next ->
                    prefs.edit().putInt("height_landscape", next).apply()
                    updatePreview(palette)
                }
            }
            sliderRow(
                label = getString(R.string.look_floating_width),
                min = 50,
                max = 100,
                step = 5,
                value = floatingWidth,
                format = { getString(R.string.look_percent, it) },
                dimmed = mode != "FLOATING",
                tagKey = "floating_width",
            ) { next ->
                prefs.edit().putInt("floating_width", next).apply()
                updatePreview(palette)
            }
        }

        // EXTRA KEYS section
        content.addSettingsSection(palette, title = getString(R.string.look_section_extra_keys)) {
            toggleRow(
                label = getString(R.string.look_number_row),
                desc = getString(R.string.look_number_row_desc),
                checked = numberRow,
                tagKey = PREF_NUMBER_ROW,
            ) { next ->
                prefs.edit().putBoolean(PREF_NUMBER_ROW, next).apply()
                updatePreview(palette)
            }
            toggleRow(
                label = getString(R.string.look_arrow_keys),
                desc = getString(R.string.look_arrow_keys_desc),
                checked = arrows,
                tagKey = PREF_ARROW_ROW,
            ) { next ->
                prefs.edit().putBoolean(PREF_ARROW_ROW, next).apply()
                updatePreview(palette)
            }
            toggleRow(
                label = getString(R.string.look_emoji_key),
                desc = getString(R.string.look_emoji_key_desc),
                checked = emojiKey,
                tagKey = PREF_EMOJI_KEY,
            ) { next ->
                prefs.edit().putBoolean(PREF_EMOJI_KEY, next).apply()
                updatePreview(palette)
            }
        }

        // TOOLBAR section
        content.addSettingsSection(palette, title = getString(R.string.look_section_toolbar)) {
            navRow(
                label = getString(R.string.look_toolbar_buttons),
                desc = getString(R.string.look_toolbar_buttons_desc),
                tagKey = "toolbar_actions_page",
            ) { activity?.showToolbarActions() }
        }
    }

    private fun updatePreview(palette: SettingsPalette) {
        val context = context ?: return
        val host = previewContainer ?: return
        val mode = prefs.getString("keyboard_mode", "FULL") ?: "FULL"
        val themeCode = AppTheme.selection(prefs.getString(AppTheme.PREF_KEY, null))
        val isDarkBoard = AppTheme.isDark(context, themeCode)
        val keyHeightPct = if (orientationTab == "Portrait") {
            prefs.getInt("height_portrait", 100)
        } else {
            prefs.getInt("height_landscape", 100)
        }.coerceIn(70, 150)
        val floatingWidthPct = prefs.getInt("floating_width", 70).coerceIn(50, 100)
        val numberRow = prefs.getBoolean(PREF_NUMBER_ROW, false)
        val arrows = prefs.getBoolean(PREF_ARROW_ROW, false)
        val emojiKey = prefs.getBoolean(PREF_EMOJI_KEY, true)

        val modeLabel = when (mode) {
            "LEFT" -> getString(R.string.look_mode_left)
            "RIGHT" -> getString(R.string.look_mode_right)
            "SPLIT" -> getString(R.string.look_mode_split)
            "FLOATING" -> getString(R.string.look_mode_floating)
            else -> getString(R.string.look_mode_full)
        }
        val themeLabel = when (themeCode) {
            "DEFAULT_LIGHT" -> getString(R.string.look_theme_light)
            "DEFAULT_DARK" -> getString(R.string.look_theme_dark)
            else -> getString(if (isDarkBoard) R.string.look_theme_system_dark else R.string.look_theme_system_light)
        }
        previewSummaryView?.text = getString(R.string.look_preview_summary, modeLabel, themeLabel)

        val kb = if (isDarkBoard) Color.parseColor("#2B2B2B") else Color.parseColor("#FFFFFF")
        val kf = if (isDarkBoard) Color.parseColor("#FFFFFF") else Color.parseColor("#000000")
        val ks = if (isDarkBoard) Color.parseColor("#474747") else Color.parseColor("#D0D0D0")
        val bb = if (isDarkBoard) Color.parseColor("#151515") else Color.parseColor("#E6E6E6")
        val khPx = context.dp((28f * keyHeightPct / 100f).roundToInt().coerceIn(18, 44))

        val rowsSpec = mutableListOf<List<String>>()
        if (numberRow) rowsSpec += listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        rowsSpec += listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
        rowsSpec += listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
        rowsSpec += listOf("⇧", "z", "x", "c", "v", "b", "n", "m", "⌫")
        rowsSpec += if (emojiKey) listOf("?123", "☺", ",", "space", ".", "↵") else listOf("?123", ",", "space", ".", "↵")
        if (arrows) rowsSpec += listOf("←", "↑", "↓", "→")

        val isSplit = mode == "SPLIT"
        val board = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(6), context.dp(8), context.dp(6), context.dp(10))
            background = if (mode == "FLOATING") {
                roundedDrawable(bb, context.dpF(14f), palette.borderBadge, context.dp(1))
            } else {
                roundedDrawable(bb, 0f)
            }
        }
        val specials = setOf("⇧", "⌫", "?123", "↵", "☺")
        val wide = setOf("⇧", "⌫", "?123", "↵")

        rowsSpec.forEachIndexed { rowIndex, rowKeys ->
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { if (rowIndex > 0) topMargin = context.dp(4) }
            }
            fun keyView(label: String): TextView {
                val weight = when {
                    label == "space" -> if (isSplit) 2.5f else 5f
                    label in wide -> 1.5f
                    else -> 1f
                }
                return TextView(context).apply {
                    text = if (label == "space") "" else label
                    gravity = Gravity.CENTER
                    setTextColor(kf)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    background = roundedDrawable(if (label in specials) ks else kb, context.dpF(5f))
                    layoutParams = LinearLayout.LayoutParams(0, khPx, weight).apply {
                        marginStart = context.dp(2)
                        marginEnd = context.dp(2)
                    }
                }
            }
            val views = rowKeys.map<String, View>(::keyView).toMutableList()
            if (isSplit) {
                val gap = View(context).apply { layoutParams = LinearLayout.LayoutParams(0, khPx, 2f) }
                val spaceIdx = rowKeys.indexOf("space")
                if (spaceIdx >= 0) {
                    views.add(spaceIdx + 1, keyView("space"))
                    views.add(spaceIdx + 1, gap)
                } else {
                    val mid = (views.size + 1) / 2
                    views.add(mid, gap)
                }
            }
            views.forEach(line::addView)
            board.addView(line)
        }

        // Wrap in horizontal weight container so width percentages (80%, floatingWidthPct%) work at any screen width
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            val bottomPad = if (mode == "FLOATING") context.dp(16) else 0
            setPadding(0, 0, 0, bottomPad)
            when (mode) {
                "LEFT" -> {
                    addView(board, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.80f))
                    addView(View(context), LinearLayout.LayoutParams(0, 1, 0.20f))
                }
                "RIGHT" -> {
                    addView(View(context), LinearLayout.LayoutParams(0, 1, 0.20f))
                    addView(board, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.80f))
                }
                "FLOATING" -> {
                    val w = floatingWidthPct / 100f
                    val side = ((1f - w) / 2f).coerceAtLeast(0f)
                    if (side > 0f) addView(View(context), LinearLayout.LayoutParams(0, 1, side))
                    addView(board, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w))
                    if (side > 0f) addView(View(context), LinearLayout.LayoutParams(0, 1, side))
                }
                else -> addView(board, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        host.removeAllViews()
        host.addView(wrapper, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun modeCard(
        palette: SettingsPalette,
        modeCode: String,
        label: String,
        selected: Boolean,
        onClick: () -> Unit,
    ): LinearLayout {
        val context = requireContext()
        val schematic = FrameLayout(context).apply {
            background = roundedDrawable(Color.TRANSPARENT, context.dpF(6f), palette.switchOffStroke, context.dp(1.5f))
            layoutParams = LinearLayout.LayoutParams(context.dp(64), context.dp(40))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            fun bar(leftDp: Int, widthDp: Int, bottomDp: Int = 4) {
                addView(View(context).apply {
                    background = roundedDrawable(palette.ink, context.dpF(3f))
                    layoutParams = FrameLayout.LayoutParams(context.dp(widthDp), context.dp(16), Gravity.BOTTOM or Gravity.START).apply {
                        marginStart = context.dp(leftDp)
                        bottomMargin = context.dp(bottomDp)
                    }
                })
            }
            when (modeCode) {
                "LEFT" -> bar(4, 40)
                "RIGHT" -> bar(20, 40)
                "SPLIT" -> { bar(4, 22); bar(38, 22) }
                "FLOATING" -> bar(13, 38, bottomDp = 10)
                else -> bar(4, 56)
            }
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumHeight = context.dp(92)
            setPadding(context.dp(6), context.dp(12), context.dp(6), context.dp(12))
            background = rippleDrawable(
                palette.ripple,
                roundedDrawable(
                    fill = if (selected) palette.iconTile else palette.surface,
                    radiusPx = context.dpF(14f),
                    strokeColor = if (selected) palette.ink else palette.borderStrong,
                    strokeWidthPx = context.dp(if (selected) 2 else 1),
                ),
                context.dpF(14f),
            )
            isClickable = true
            isFocusable = true
            addView(schematic)
            addView(TextView(context).apply {
                text = label
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = SettingsTypography.bold(context)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(8) }
            })
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.RadioButton"
                    info.isCheckable = true
                    info.isChecked = selected
                }
            }
            setOnClickListener { onClick() }
        }
    }
}
