package `in`.unsigned.keyboard.settings

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.theme.AppTheme
import kotlin.math.roundToInt

internal interface RefreshableSettings {
    fun refresh()
}

/**
 * Typography tokens matching design-reference.html (Inter for UI, JetBrains Mono for metrics/code/badges).
 * Loads res/font/inter_* and res/font/jetbrains_mono_regular if bundled, falling back cleanly to
 * system sans-serif / sans-serif-medium / monospace when offline font binaries are not bundled.
 */
internal object SettingsTypography {
    @Volatile private var cachedBody: Typeface? = null
    @Volatile private var cachedMedium: Typeface? = null
    @Volatile private var cachedBold: Typeface? = null
    @Volatile private var cachedMono: Typeface? = null

    private fun loadFontOrFallback(context: Context, resName: String, fallback: () -> Typeface): Typeface {
        val resId = context.resources.getIdentifier(resName, "font", context.packageName)
        if (resId != 0) {
            runCatching { ResourcesCompat.getFont(context, resId) }.getOrNull()?.let { return it }
        }
        return fallback()
    }

    fun body(context: Context): Typeface =
        cachedBody ?: loadFontOrFallback(context, "inter_regular") { Typeface.SANS_SERIF }.also { cachedBody = it }

    fun medium(context: Context): Typeface =
        cachedMedium ?: loadFontOrFallback(context, "inter_medium") {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }.also { cachedMedium = it }

    fun bold(context: Context): Typeface =
        cachedBold ?: loadFontOrFallback(context, "inter_bold") {
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }.also { cachedBold = it }

    fun mono(context: Context): Typeface =
        cachedMono ?: loadFontOrFallback(context, "jetbrains_mono_regular") {
            Typeface.MONOSPACE
        }.also { cachedMono = it }
}

/** Monochrome palette matching design-reference.html in dark mode and its clean mirror in light mode. */
internal data class SettingsPalette(
    val dark: Boolean,
    val canvas: Int,
    val surface: Int,
    val surfaceSubtle: Int,
    val iconTile: Int,
    val border: Int,
    val borderStrong: Int,
    val borderBadge: Int,
    val ink: Int,
    val inkMuted: Int,
    val switchOffStroke: Int,
    val invertedBg: Int,
    val invertedInk: Int,
    val invertedMuted: Int,
    val ripple: Int,
    val invertedRipple: Int,
) {
    companion object {
        fun of(context: Context): SettingsPalette =
            if (AppTheme.isDark(context)) DARK else LIGHT

        val DARK = SettingsPalette(
            dark = true,
            canvas = Color.parseColor("#000000"),
            surface = Color.parseColor("#0F0F0F"),
            surfaceSubtle = Color.parseColor("#1A1A1A"),
            iconTile = Color.parseColor("#1F1F1F"),
            border = Color.parseColor("#262626"),
            borderStrong = Color.parseColor("#333333"),
            borderBadge = Color.parseColor("#4D4D4D"),
            ink = Color.parseColor("#FFFFFF"),
            inkMuted = Color.parseColor("#A6A6A6"),
            switchOffStroke = Color.parseColor("#8C8C8C"),
            invertedBg = Color.parseColor("#FFFFFF"),
            invertedInk = Color.parseColor("#000000"),
            invertedMuted = Color.parseColor("#404040"),
            ripple = Color.parseColor("#26FFFFFF"),
            invertedRipple = Color.parseColor("#22000000"),
        )

        val LIGHT = SettingsPalette(
            dark = false,
            canvas = Color.parseColor("#FFFFFF"),
            surface = Color.parseColor("#F5F5F5"),
            surfaceSubtle = Color.parseColor("#EBEBEB"),
            iconTile = Color.parseColor("#E5E5E5"),
            border = Color.parseColor("#E0E0E0"),
            borderStrong = Color.parseColor("#CCCCCC"),
            borderBadge = Color.parseColor("#B0B0B0"),
            ink = Color.parseColor("#000000"),
            inkMuted = Color.parseColor("#595959"),
            switchOffStroke = Color.parseColor("#737373"),
            invertedBg = Color.parseColor("#000000"),
            invertedInk = Color.parseColor("#FFFFFF"),
            invertedMuted = Color.parseColor("#C4C4C4"),
            ripple = Color.parseColor("#1A000000"),
            invertedRipple = Color.parseColor("#26FFFFFF"),
        )
    }
}

internal fun Context.dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()
internal fun Context.dp(value: Int): Int = dp(value.toFloat())
internal fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density

internal fun roundedDrawable(
    fill: Int,
    radiusPx: Float,
    strokeColor: Int = Color.TRANSPARENT,
    strokeWidthPx: Int = 0,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = radiusPx
    setColor(fill)
    if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
}

internal fun rippleDrawable(
    rippleColor: Int,
    content: GradientDrawable? = null,
    radiusPx: Float = 0f,
): RippleDrawable {
    val mask = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(Color.WHITE)
    }
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
}

/** 52x32dp high-contrast monochrome pill switch matching design-reference.html. */
internal class MonochromeSwitchView(
    context: Context,
    private val palette: SettingsPalette,
) : View(context) {
    var checked: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(context.dp(52), context.dp(32))
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        // Inside a row that reads as the switch, this drawing is no control of its own.
        if (importantForAccessibility == IMPORTANT_FOR_ACCESSIBILITY_NO) return
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = checked
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val stroke = context.dpF(2f)
        val halfStroke = stroke / 2f
        val radius = h / 2f
        rect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)

        trackPaint.color = if (checked) palette.invertedBg else palette.canvas
        strokePaint.color = if (checked) palette.invertedBg else palette.switchOffStroke
        strokePaint.strokeWidth = stroke

        canvas.drawRoundRect(rect, radius, radius, trackPaint)
        canvas.drawRoundRect(rect, radius, radius, strokePaint)

        val cy = h / 2f
        if (checked) {
            val r = context.dpF(11f)
            val cx = w - context.dpF(3f) - r
            knobPaint.color = palette.invertedInk
            canvas.drawCircle(cx, cy, r, knobPaint)
        } else {
            val r = context.dpF(8f)
            val cx = context.dpF(5f) + r
            knobPaint.color = palette.switchOffStroke
            canvas.drawCircle(cx, cy, r, knobPaint)
        }
    }
}

/** Circular 22dp monochrome radio dot. */
internal class MonochromeRadioDot(
    context: Context,
    private val palette: SettingsPalette,
) : View(context) {
    var selectedDot: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = context.dp(22)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val stroke = context.dpF(2f)
        strokePaint.strokeWidth = stroke
        strokePaint.color = if (selectedDot) palette.ink else palette.switchOffStroke
        canvas.drawCircle(cx, cy, cx - stroke / 2f, strokePaint)
        if (selectedDot) {
            fillPaint.color = palette.ink
            canvas.drawCircle(cx, cy, context.dpF(5f), fillPaint)
        }
    }
}

/** Square 22dp rounded-6 monochrome checkbox. */
internal fun createCheckboxBadge(context: Context, palette: SettingsPalette, checked: Boolean): FrameLayout =
    FrameLayout(context).apply {
        val size = context.dp(22)
        layoutParams = LinearLayout.LayoutParams(size, size)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        background = roundedDrawable(
            fill = if (checked) palette.invertedBg else Color.TRANSPARENT,
            radiusPx = context.dpF(6f),
            strokeColor = if (checked) palette.invertedBg else palette.switchOffStroke,
            strokeWidthPx = context.dp(2),
        )
        if (checked) {
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_ui_check)
                setColorFilter(palette.invertedInk)
                layoutParams = FrameLayout.LayoutParams(context.dp(14), context.dp(14), Gravity.CENTER)
            })
        }
    }

/**
 * Makes a row built from several views read as one [className] control (CheckBox, RadioButton,
 * Switch) named by its visible [label], with its checked state. [labelView], the visible label,
 * is hidden from accessibility so the name isn't read twice.
 */
internal fun View.actAsCheckable(
    className: String,
    label: () -> CharSequence,
    checked: () -> Boolean,
    labelView: View? = null,
    enabled: (() -> Boolean)? = null,
) {
    labelView?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = className
            info.text = label()
            info.isCheckable = true
            info.isChecked = checked()
            if (enabled != null) info.isEnabled = enabled()
        }
    }
}

internal fun createIconView(
    context: Context,
    @DrawableRes iconRes: Int,
    sizeDp: Int,
    tint: Int,
): ImageView = ImageView(context).apply {
    setImageResource(iconRes)
    setColorFilter(tint)
    scaleType = ImageView.ScaleType.FIT_CENTER
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    layoutParams = LinearLayout.LayoutParams(context.dp(sizeDp), context.dp(sizeDp))
}

internal fun applySystemBarPadding(view: View, extraBottomDp: Int = 48) {
    val baseTop = view.paddingTop
    val baseBottom = view.context.dp(extraBottomDp)
    ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
        v.setPadding(v.paddingLeft, baseTop + bars.top, v.paddingRight, baseBottom + bars.bottom)
        insets
    }
    ViewCompat.requestApplyInsets(view)
}

internal fun createBackHeader(
    context: Context,
    palette: SettingsPalette,
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    addView(FrameLayout(context).apply {
        setPadding(context.dp(8), context.dp(8), context.dp(8), 0)
        addView(ImageButton(context).apply {
            setImageResource(R.drawable.ic_ui_back)
            setColorFilter(palette.ink)
            contentDescription = context.getString(R.string.ui_back_to_settings)
            background = rippleDrawable(palette.ripple, radiusPx = context.dpF(22f))
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = FrameLayout.LayoutParams(context.dp(44), context.dp(44))
            setOnClickListener { onBack() }
        })
    })
    addView(TextView(context).apply {
        text = title
        setTextColor(palette.ink)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
        typeface = SettingsTypography.bold(context)
        letterSpacing = -0.02f
        setLineSpacing(0f, 1.1f)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(context.dp(20), context.dp(4), context.dp(20), 0) }
    })
    if (!subtitle.isNullOrBlank()) {
        addView(TextView(context).apply {
            text = subtitle
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = SettingsTypography.body(context)
            setLineSpacing(0f, 1.35f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(20), context.dp(8), context.dp(20), 0) }
        })
    }
}

internal fun createSettingsScrollPage(
    context: Context,
    palette: SettingsPalette,
): Pair<ScrollView, LinearLayout> {
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(palette.canvas)
    }
    applySystemBarPadding(content, extraBottomDp = 48)
    val scroll = ScrollView(context).apply {
        setBackgroundColor(palette.canvas)
        isFillViewport = true
        clipToPadding = false
        addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    return scroll to content
}

internal fun scrollToSearchTag(scroll: ScrollView, content: View, key: String?) {
    if (key.isNullOrBlank()) return
    scroll.post {
        val target = content.findViewWithTag<View>(key) ?: return@post
        val rect = Rect()
        target.getDrawingRect(rect)
        (content as? ViewGroup)?.offsetDescendantRectToMyCoords(target, rect)
        scroll.smoothScrollTo(0, (rect.top - scroll.context.dp(96)).coerceAtLeast(0))
        target.requestFocus()
    }
}

/** Wraps a PreferenceFragmentCompat sub-page in the exact monochrome header + canvas. */
internal fun Fragment.wrapPreferenceScreenWithHeader(
    preferenceListView: View,
    title: String,
    subtitle: String? = null,
): View {
    val context = requireContext()
    val palette = SettingsPalette.of(context)
    preferenceListView.setBackgroundColor(palette.canvas)
    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(palette.canvas)
        val header = createBackHeader(context, palette, title, subtitle) {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }
        ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(this)
        addView(header)
        addView(
            preferenceListView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(12)
            },
        )
    }
}

/** DSL builder for grouped monochrome sections matching design-reference.html. */
internal class SectionBuilder(
    private val context: Context,
    private val palette: SettingsPalette,
) {
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedDrawable(
            fill = palette.surface,
            radiusPx = context.dpF(16f),
            strokeColor = palette.border,
            strokeWidthPx = context.dp(1),
        )
        clipToOutline = true
    }
    private var rowCount = 0

    private fun addRowView(row: View, dimmed: Boolean = false, tagKey: String? = null) {
        if (rowCount > 0) {
            card.addView(View(context).apply {
                setBackgroundColor(palette.border)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1))
            })
        }
        if (tagKey != null) row.tag = tagKey
        if (dimmed) {
            row.alpha = 0.4f
            setEnabledRecursive(row, false)
        }
        card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rowCount++
    }

    fun toggleRow(
        label: String,
        desc: String? = null,
        checked: Boolean,
        dimmed: Boolean = false,
        tagKey: String? = null,
        onToggle: (Boolean) -> Unit,
    ) {
        val switchView = MonochromeSwitchView(context, palette).apply { this.checked = checked }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(56)
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            background = rippleDrawable(palette.ripple)
            isClickable = true
            isFocusable = true
            val column = textColumn(label, desc)
            addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(16)
            })
            addView(switchView)
            actAsCheckable("android.widget.Switch", { label }, { switchView.checked }, labelView = column.getChildAt(0))
            setOnClickListener {
                val next = !switchView.checked
                switchView.checked = next
                onToggle(next)
            }
        }
        addRowView(row, dimmed, tagKey)
    }

    fun navRow(
        label: String,
        desc: String? = null,
        value: String? = null,
        dimmed: Boolean = false,
        tagKey: String? = null,
        onClick: () -> Unit,
    ) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(56)
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            background = rippleDrawable(palette.ripple)
            isClickable = true
            isFocusable = true
            addView(textColumn(label, desc), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(12)
            })
            if (!value.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = value
                    setTextColor(palette.inkMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    gravity = Gravity.END
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = context.dp(8) }
                })
            }
            addView(createIconView(context, R.drawable.ic_ui_chevron_right, 18, palette.inkMuted))
            setOnClickListener { onClick() }
        }
        addRowView(row, dimmed, tagKey)
    }

    fun sliderRow(
        label: String,
        min: Int,
        max: Int,
        step: Int = 1,
        value: Int,
        format: (Int) -> String = { it.toString() },
        dimmed: Boolean = false,
        tagKey: String? = null,
        onChange: (Int) -> Unit,
    ) {
        val steps = ((max - min) / step).coerceAtLeast(1)
        val clamped = value.coerceIn(min, max)
        val readout = TextView(context).apply {
            text = format(clamped)
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = SettingsTypography.mono(context)
        }
        val seek = SeekBar(context).apply {
            this.max = steps
            progress = ((clamped - min) / step).coerceIn(0, steps)
            progressTintList = ColorStateList.valueOf(palette.ink)
            thumbTintList = ColorStateList.valueOf(palette.ink)
            progressBackgroundTintList = ColorStateList.valueOf(palette.borderStrong)
            contentDescription = label
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val actual = (min + progress * step).coerceIn(min, max)
                    readout.text = format(actual)
                    if (fromUser) onChange(actual)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = label
                    setTextColor(palette.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = SettingsTypography.medium(context)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(12)
                })
                addView(readout)
            })
            addView(seek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(8)
            })
        }
        addRowView(row, dimmed, tagKey)
    }

    fun segmentedRow(
        label: String? = null,
        options: List<Pair<String, String>>,
        selectedValue: String,
        tagKey: String? = null,
        onSelect: (String) -> Unit,
    ) {
        val group = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
            background = roundedDrawable(
                fill = palette.canvas,
                radiusPx = context.dpF(14f),
                strokeColor = palette.borderStrong,
                strokeWidthPx = context.dp(1),
            )
            options.forEachIndexed { idx, (optValue, optLabel) ->
                val active = optValue == selectedValue
                addView(TextView(context).apply {
                    text = optLabel
                    gravity = Gravity.CENTER
                    minHeight = context.dp(40)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = SettingsTypography.bold(context)
                    setTextColor(if (active) palette.invertedInk else palette.ink)
                    background = rippleDrawable(
                        if (active) palette.invertedRipple else palette.ripple,
                        roundedDrawable(if (active) palette.invertedBg else Color.TRANSPARENT, context.dpF(10f)),
                        context.dpF(10f),
                    )
                    isClickable = true
                    isFocusable = true
                    isSelected = active
                    setOnClickListener { if (!active) onSelect(optValue) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = context.dp(4)
                })
            }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            if (!label.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = label
                    setTextColor(palette.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = SettingsTypography.medium(context)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = context.dp(10) }
                })
            }
            addView(group, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        addRowView(row, false, tagKey)
    }

    fun actionRow(
        label: String,
        desc: String? = null,
        dimmed: Boolean = false,
        tagKey: String? = null,
        onClick: () -> Unit,
    ) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = context.dp(56)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            background = rippleDrawable(palette.ripple)
            isClickable = true
            isFocusable = true
            addView(TextView(context).apply {
                text = label
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = SettingsTypography.bold(context)
                paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
            })
            if (!desc.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = desc
                    setTextColor(palette.inkMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setLineSpacing(0f, 1.3f)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = context.dp(3) }
                })
            }
            setOnClickListener { onClick() }
        }
        addRowView(row, dimmed, tagKey)
    }

    fun kvRow(label: String, value: String, tagKey: String? = null) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(52)
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
            addView(TextView(context).apply {
                text = label
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(12)
            })
            addView(TextView(context).apply {
                text = value
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = SettingsTypography.mono(context)
                setPadding(context.dp(8), context.dp(5), context.dp(8), context.dp(5))
                background = roundedDrawable(
                    fill = Color.TRANSPARENT,
                    radiusPx = context.dpF(6f),
                    strokeColor = palette.borderBadge,
                    strokeWidthPx = context.dp(1),
                )
            })
        }
        addRowView(row, false, tagKey)
    }

    fun noteRow(text: String, tagKey: String? = null) {
        val row = TextView(context).apply {
            this.text = text
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(0f, 1.35f)
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
        }
        addRowView(row, false, tagKey)
    }

    fun inputRow(
        label: String,
        value: String,
        hint: String? = null,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        maxLength: Int? = null,
        monospace: Boolean = false,
        leadingSwatch: View? = null,
        tagKey: String? = null,
        onTextChanged: ((String) -> Unit)? = null,
    ): EditText {
        val field = EditText(context).apply {
            setSingleLine()
            setText(value)
            if (!hint.isNullOrBlank()) this.hint = hint
            contentDescription = label
            this.inputType = inputType
            if (maxLength != null) filters = arrayOf(InputFilter.LengthFilter(maxLength))
            setTextColor(palette.ink)
            setHintTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (monospace) 14f else 15f)
            typeface = if (monospace) SettingsTypography.mono(context) else SettingsTypography.body(context)
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            background = roundedDrawable(
                fill = palette.canvas,
                radiusPx = context.dpF(10f),
                strokeColor = palette.borderStrong,
                strokeWidthPx = context.dp(1),
            )
            if (onTextChanged != null) {
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) { onTextChanged(s?.toString().orEmpty()) }
                })
            }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
            addView(TextView(context).apply {
                text = label
                setTextColor(palette.inkMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = if (monospace) SettingsTypography.mono(context) else SettingsTypography.medium(context)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = context.dp(6) }
            })
            if (leadingSwatch != null) {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(leadingSwatch, LinearLayout.LayoutParams(context.dp(32), context.dp(32)).apply {
                        marginEnd = context.dp(10)
                    })
                    addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                })
            } else {
                addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        addRowView(row, false, tagKey)
        return field
    }

    fun customRow(view: View, dimmed: Boolean = false, tagKey: String? = null) {
        addRowView(view, dimmed, tagKey)
    }

    private fun textColumn(label: String, desc: String?): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply {
            text = label
            setTextColor(palette.ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = SettingsTypography.medium(context)
            setLineSpacing(0f, 1.15f)
        })
        if (!desc.isNullOrBlank()) {
            addView(TextView(context).apply {
                text = desc
                setTextColor(palette.inkMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = SettingsTypography.body(context)
                setLineSpacing(0f, 1.3f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(3) }
            })
        }
    }

    internal fun build(): LinearLayout = card
}

private fun setEnabledRecursive(view: View, enabled: Boolean) {
    view.isEnabled = enabled
    view.isClickable = enabled
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) setEnabledRecursive(view.getChildAt(i), enabled)
    }
}

internal fun LinearLayout.addSettingsSection(
    palette: SettingsPalette,
    title: String? = null,
    footer: String? = null,
    topMarginDp: Int = 28,
    buildRows: SectionBuilder.() -> Unit,
) {
    val ctx = context
    val section = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { setMargins(ctx.dp(16), ctx.dp(topMarginDp), ctx.dp(16), 0) }
    }
    if (!title.isNullOrBlank()) {
        section.addView(TextView(ctx).apply {
            text = title.uppercase()
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = SettingsTypography.bold(ctx)
            letterSpacing = 0.06f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(ctx.dp(4), 0, ctx.dp(4), ctx.dp(8)) }
        })
    }
    val builder = SectionBuilder(ctx, palette).apply(buildRows)
    section.addView(builder.build(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    if (!footer.isNullOrBlank()) {
        section.addView(TextView(ctx).apply {
            text = footer
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = SettingsTypography.body(ctx)
            setLineSpacing(0f, 1.35f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(ctx.dp(4), ctx.dp(8), ctx.dp(4), 0) }
        })
    }
    addView(section)
}

internal fun createPrimaryButton(
    context: Context,
    palette: SettingsPalette,
    label: String,
    onClick: () -> Unit,
): TextView = TextView(context).apply {
    text = label
    gravity = Gravity.CENTER
    minHeight = context.dp(48)
    setPadding(context.dp(20), context.dp(12), context.dp(20), context.dp(12))
    setTextColor(palette.invertedInk)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    typeface = SettingsTypography.bold(context)
    background = rippleDrawable(
        palette.invertedRipple,
        roundedDrawable(palette.invertedBg, context.dpF(14f)),
        context.dpF(14f),
    )
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }
}

internal fun createSecondaryButton(
    context: Context,
    palette: SettingsPalette,
    label: String,
    onClick: () -> Unit,
): TextView = TextView(context).apply {
    text = label
    gravity = Gravity.CENTER
    minHeight = context.dp(44)
    setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
    setTextColor(palette.ink)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    typeface = SettingsTypography.medium(context)
    background = rippleDrawable(
        palette.ripple,
        roundedDrawable(palette.surface, context.dpF(14f), palette.borderStrong, context.dp(1)),
        context.dpF(14f),
    )
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }
}
