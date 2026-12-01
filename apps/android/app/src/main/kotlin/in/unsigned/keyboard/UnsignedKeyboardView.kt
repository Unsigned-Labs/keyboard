package `in`.unsigned.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper
import `in`.unsigned.keyboard.layout.ComputedKey
import `in`.unsigned.keyboard.layout.KeyAction
import `in`.unsigned.keyboard.layout.KeyboardLayout
import `in`.unsigned.keyboard.layout.LayoutEngine
import `in`.unsigned.keyboard.layout.LayoutInput
import `in`.unsigned.keyboard.layout.LayoutRole
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.packs.InputMethodInfo
import `in`.unsigned.keyboard.theme.KeyVisualStyle
import `in`.unsigned.keyboard.theme.KeyboardColorScheme
import `in`.unsigned.keyboard.theme.KeyboardTheme
import kotlin.math.abs
import kotlin.math.sign

/** Draws whichever layout pack is active and reports what the user pressed. */
class UnsignedKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        /** A key that types text. [afterConsonant] is the alternative for direct layouts. */
        fun onText(text: String, afterConsonant: String?)
        fun onDelete()
        fun onDeleteWord()
        /** Backspace swipe: select [words] words back from where it started (0 = none). */
        fun onDeleteSwipe(words: Int)
        fun onDeleteSwipeEnd(delete: Boolean)
        /** Space-bar slide: move the cursor by [graphemes] (negative = left). */
        fun onCursorMove(graphemes: Int)
        fun onCursorMoveEnd()
        fun onSpace()
        fun onEnter()
        fun onNextInputMethod()
        fun onSystemInputMethod()
        fun onInputMethodSelected(id: String)
        fun onCandidateSelected(index: Int)
        fun preferAdjacentLetter(primary: Char, alternate: Char): Boolean
        fun onToggleIncognito()
        fun onToolbarAction(id: String)
        fun onEmojiKey()
        fun onArrowKey(direction: String)
        fun onClipChip()
        fun onGesture(request: String)
    }

    /** A toolbar button: [icon] is a drawable resource tinted with the key text colour. */
    data class ToolbarItem(val id: String, val label: String, val icon: Int, val active: Boolean = false, val enabled: Boolean = true)

    private var listener: Listener? = null

    private val symbolsLayout: KeyboardLayout
        get() = checkNotNull(PackRepository.roleLayout(LayoutRole.SYMBOLS)) { "Missing symbols pack" }
    private var layout: KeyboardLayout = run {
        PackRepository.ensureLoaded(context)
        symbolsLayout
    }
    private var pageId: String? = null
    private var showingSymbols = false
    private var isShifted = false
    private var autoShifted = false
    private var capsLock = false
    private var inputMethodLabel = "🌐"
    private var inputMethods: List<InputMethodInfo> = emptyList()
    private var currentInputMethodId: String? = null
    private var enterLabel: String? = null

    private var candidates: List<String> = emptyList()
    private var hardwareCandidate = -1

    fun setHardwareCandidate(index: Int) {
        hardwareCandidate = index
        invalidate()
    }
    private var candidateCells: List<Pair<RectF, Int>> = emptyList()
    private var showStrip = true
    private var incognito = false
    private var incognitoRequired = false
    private var inlineShown = false
    private var toolbarItems: List<ToolbarItem> = emptyList()
    private val toolbarIcons = mutableMapOf<Int, Drawable?>()
    private var toolbarExpanded = false
    private var toolbarCells: List<Pair<RectF, Int>> = emptyList()
    private var toggleCell: RectF? = null
    private val toolbarCellWidth = 48 * context.resources.displayMetrics.density
    private var stripSuppressed = false
    private var clipChip: String? = null
    private var chipCell: RectF? = null
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stripHeight get() = if (!stripSuppressed && (showStrip || incognito || inlineShown || toolbarItems.isNotEmpty())) 40 * context.resources.displayMetrics.density else 0f
    private val candidatePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val candidateBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val separatorPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var computedKeys = listOf<ComputedKey>()

    private var pressedKey: ComputedKey? = null
    private var longPressFired = false
    private val popup = KeyPopup(this)
    private val preview = KeyPopup(this)
    private var keyPreview = true
    private var gestureDelete = true
    private var swipeTyping = false
    private var swipeTrail = true
    private var swipeSensitivity = 1f
    private var stroke: GestureStroke? = null
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun setSwipeTyping(enabled: Boolean, trail: Boolean, sensitivity: Int) {
        cancelPress()
        swipeTyping = enabled
        swipeTrail = trail
        swipeSensitivity = sensitivity.coerceIn(50, 150) / 100f
    }

    fun cancelGesture() { cancelPress(); invalidate() }

    private fun letter(key: ComputedKey): Boolean = key.key.action == null &&
        gestureLetter(key.key.outputFor(isShifted || capsLock)) != null

    private fun finishGesture(gesture: GestureStroke) {
        val keys = org.json.JSONArray()
        computedKeys.filter(::letter).forEach { key ->
            keys.put(org.json.JSONObject().put("text", gestureLetter(key.key.outputFor(isShifted || capsLock))).put("x", key.bounds.left)
                .put("y", key.bounds.top).put("width", key.bounds.width()).put("height", key.bounds.height()))
        }
        val points = org.json.JSONArray()
        gesture.points.forEach { p -> points.put(org.json.JSONObject().put("x", p.x).put("y", p.y)
            .put("time_ms", p.time - gesture.points.first().time)) }
        val casing = when { capsLock -> "upper"; isShifted -> "title"; else -> "lower" }
        stroke = null
        listener?.onGesture(org.json.JSONObject().put("keys", keys).put("points", points).put("limit", 8)
            .put("sensitivity", swipeSensitivity).put("case", casing).put("block_offensive", true).toString())
        if (isShifted) { isShifted = false; autoShifted = false; updateLayout() }
    }
    private var spaceCursor = true
    private var cursorSteps: Int? = null
    private val cursorStep = 12 * context.resources.displayMetrics.density
    private var downX = 0f
    private var deleteRepeats = 0
    private var swipeWords = -1
    private val swipeThreshold = 16 * context.resources.displayMetrics.density
    private val swipeWordStep = 24 * context.resources.displayMetrics.density

    private val keyNormalPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyFunctionalPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyActionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPrimaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textSecondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textOnActionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var borderWidth = 0f
    private var backgroundImage: android.graphics.Bitmap? = null
    private var brightness = 1f

    fun setThemeData(theme: `in`.unsigned.keyboard.theme.ThemeData) {
        colorScheme = KeyboardColorScheme.fromTokens(theme.colors)
        borderWidth = theme.border
        brightness = theme.brightness
        backgroundImage?.recycle()
        backgroundImage = theme.image?.let { runCatching { `in`.unsigned.keyboard.theme.decodeThemeImage(it) }.getOrNull() }
        applyColorScheme()
        invalidate()
    }

    private var longPressDelay = DEFAULT_LONG_PRESS_DELAY.toLong()
    private var vibrationEnabled = true
    private var soundEnabled = true
    private var vibrationMs = 0
    private var soundVolume = 0
    private val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    val colors get() = colorScheme

    private var colorScheme: KeyboardColorScheme = checkNotNull(PackRepository.colorScheme(
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    )) { "Missing theme pack" }

    private val handler = Handler(Looper.getMainLooper())
    private val repeatDelete = object : Runnable {
        override fun run() {
            if (pressedKey?.key?.action == KeyAction.DELETE && swipeWords < 0) {
                keyFeedback()
                deleteRepeats++
                if (deleteRepeats > WORD_REPEAT_AFTER) {
                    listener?.onDeleteWord()
                    handler.postDelayed(this, 150)
                } else {
                    listener?.onDelete()
                    handler.postDelayed(this, 50)
                }
            }
        }
    }
    private val repeatArrow = object : Runnable {
        override fun run() {
            val key = pressedKey?.takeIf { it.key.action == KeyAction.ARROW } ?: return
            listener?.onArrowKey(key.key.target.orEmpty())
            handler.postDelayed(this, 60)
        }
    }
    private val longPress = Runnable {
        val key = pressedKey ?: return@Runnable
        longPressFired = if (key.key.action == null && key.key.longPress.isNotEmpty()) {
            keyFeedback()
            preview.dismiss()
            popup.show(key.bounds, alternates(key), 0)
            true
        } else performKeyLongClick(key)
    }

    private val accessibility = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int {
            if (toggleCell?.contains(x, y) == true) return TOGGLE_ID
            if (chipCell?.contains(x, y) == true) return CHIP_ID
            toolbarAt(x, y)?.let { return TOOLBAR_ID_START + it }
            candidateAt(x, y)?.let { return CANDIDATE_ID_START + it }
            return computedKeys.indexOfFirst { it.bounds.contains(x, y) }.takeIf { it >= 0 } ?: INVALID_ID
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            if (toggleCell != null) ids.add(TOGGLE_ID)
            if (chipCell != null) ids.add(CHIP_ID)
            for ((_, index) in toolbarCells) ids.add(TOOLBAR_ID_START + index)
            for ((_, index) in candidateCells) ids.add(CANDIDATE_ID_START + index)
            ids.addAll(computedKeys.indices)
        }

        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            if (id >= TOOLBAR_ID_START) {
                populateStripNode(id, node)
                return
            }
            val candidate = id - CANDIDATE_ID_START
            val key = computedKeys.getOrNull(id)
            val bounds = key?.bounds ?: candidateCells.firstOrNull { it.second == candidate }?.first
            if (bounds == null) {
                // The framework may still query a removed target.
                node.contentDescription = ""
                node.setBoundsInParent(Rect())
                node.isEnabled = false
                node.isFocusable = false
                return
            }
            node.contentDescription = if (key != null) accessibleLabel(key) else {
                context.getString(R.string.key_suggestion, candidates[candidate])
            }
            node.className = "android.widget.Button"
            node.setBoundsInParent(Rect().also(bounds::roundOut))
            node.isClickable = true
            node.addAction(AccessibilityActionCompat.ACTION_CLICK)
            key?.let(::longClickLabel)?.let { label ->
                node.isLongClickable = true
                node.addAction(AccessibilityActionCompat(AccessibilityNodeInfo.ACTION_LONG_CLICK, label))
            }
            if (key?.key?.action == null) key?.let(::alternates)?.forEachIndexed { i, text ->
                node.addAction(AccessibilityActionCompat(ALTERNATE_ACTION_START + i, context.getString(R.string.key_alternate, text)))
            }
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
            if (id >= TOOLBAR_ID_START) {
                return action == AccessibilityNodeInfo.ACTION_CLICK && activateStripCell(id)
            }
            if (action == AccessibilityNodeInfo.ACTION_CLICK && id >= CANDIDATE_ID_START) {
                val index = id - CANDIDATE_ID_START
                if (candidateCells.none { it.second == index }) return false
                selectCandidate(index)
                return true
            }
            val key = computedKeys.getOrNull(id) ?: return false
            alternates(key).getOrNull(action - ALTERNATE_ACTION_START)?.takeIf { key.key.action == null }?.let {
                keyFeedback()
                typeAlternate(it)
                return true
            }
            return when (action) {
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    keyFeedback()
                    playSoundEffect()
                    activateKey(key)
                    true
                }
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> performKeyLongClick(key)
                else -> false
            }
        }
    }

    init {
        applyColorScheme()
        ViewCompat.setAccessibilityDelegate(this, accessibility)
    }

    fun setOnKeyboardActionListener(listener: Listener) {
        this.listener = listener
    }

    /** Show a layout pack's first page. */
    fun setLayout(layout: KeyboardLayout, inputMethodLabel: String) {
        clearVirtualFocus()
        cancelPress()
        val heightChanged = layout.maxRows != this.layout.maxRows
        this.layout = layout
        this.inputMethodLabel = inputMethodLabel
        pageId = null
        showingSymbols = false
        isShifted = false
        autoShifted = false
        capsLock = false
        if (heightChanged) requestLayout()
        updateLayout()
    }

    /** Shift chosen by the editor's caps mode; a shift the user set stays until it is used. */
    fun setAutoShift(on: Boolean) {
        if (capsLock || (isShifted && !autoShifted) || isShifted == on) return
        isShifted = on
        autoShifted = on
        updateLayout()
    }

    fun setInputMethods(all: List<InputMethodInfo>, currentId: String?) {
        inputMethods = all
        currentInputMethodId = currentId
        accessibility.invalidateRoot()
        invalidate()
    }

    fun setEnterLabel(label: String?) {
        enterLabel = label
        accessibility.invalidateRoot()
        invalidate()
    }

    /** Suggestions for the word being typed. New suggestions close a toolbar opened over older ones. */
    fun setCandidates(list: List<String>) {
        if (list == candidates) return
        clearVirtualFocus(candidatesOnly = true)
        candidates = list
        toolbarExpanded = false
        updateCandidateCells()
        accessibility.invalidateRoot()
        invalidate()
    }

    fun setToolbar(items: List<ToolbarItem>) {
        if (items == toolbarItems) return
        clearVirtualFocus(candidatesOnly = true)
        val previousHeight = stripHeight
        toolbarItems = items
        if (stripHeight != previousHeight) requestLayout()
        updateLayout()
    }

    /** Hides the whole strip, e.g. while a search box above the keys takes its place. */
    fun setStripSuppressed(suppressed: Boolean) {
        if (suppressed == stripSuppressed) return
        clearVirtualFocus(candidatesOnly = true)
        stripSuppressed = suppressed
        requestLayout()
        updateLayout()
    }

    /** Recently copied text offered as a chip when there are no suggestions, or null. */
    fun setClipChip(text: String?) {
        if (text == clipChip) return
        clearVirtualFocus(candidatesOnly = true)
        clipChip = text
        updateLayout()
    }

    fun setSuggestionStripVisible(visible: Boolean) {
        if (visible == showStrip) return
        if (!visible) clearVirtualFocus(candidatesOnly = true)
        showStrip = visible
        requestLayout()
        updateLayout()
    }

    /** Autofill chips are platform views placed over the strip; the strip itself stays empty. */
    fun setInlineSuggestionsShown(shown: Boolean) {
        if (shown == inlineShown) return
        if (shown) clearVirtualFocus(candidatesOnly = true)
        val previousHeight = stripHeight
        inlineShown = shown
        if (stripHeight != previousHeight) requestLayout()
        updateLayout()
    }

    fun setPrivacyState(active: Boolean, required: Boolean) {
        if (active == incognito && required == incognitoRequired) return
        if (active) clearVirtualFocus(candidatesOnly = true)
        val previousHeight = stripHeight
        incognito = active
        incognitoRequired = required
        if (stripHeight != previousHeight) requestLayout()
        updateLayout()
    }

    fun setTheme(theme: KeyboardTheme) {
        colorScheme = theme.getColorScheme()
        applyColorScheme()
        invalidate()
    }

    fun setLongPressDelay(ms: Int) {
        longPressDelay = ms.toLong()
    }

    fun setGestureDelete(enabled: Boolean) {
        gestureDelete = enabled
    }

    fun setSpaceCursor(enabled: Boolean) {
        spaceCursor = enabled
    }

    fun setKeyPreview(enabled: Boolean) {
        keyPreview = enabled
        if (!enabled) preview.dismiss()
    }

    /** [vibrationMs] and [volumePercent] of 0 mean the system default. */
    fun setFeedbackPreferences(vibration: Boolean, sound: Boolean, vibrationMs: Int, volumePercent: Int) {
        vibrationEnabled = vibration
        soundEnabled = sound
        this.vibrationMs = vibrationMs
        soundVolume = volumePercent
    }

    private val activeLayout get() = if (showingSymbols) symbolsLayout else layout
    private val rowCount get() = maxOf(layout.maxRows, symbolsLayout.maxRows)

    private fun applyColorScheme() {
        keyNormalPaint.apply { color = colorScheme.keyNormal; style = Paint.Style.FILL }
        keyFunctionalPaint.apply { color = colorScheme.keyFunctional; style = Paint.Style.FILL }
        keyActionPaint.apply { color = colorScheme.keyAction; style = Paint.Style.FILL }
        for ((paint, color) in listOf(
            textPrimaryPaint to colorScheme.textPrimary,
            textSecondaryPaint to colorScheme.textSecondary,
            textOnActionPaint to colorScheme.textOnAction,
            hintPaint to colorScheme.textHint
        )) {
            paint.color = color
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        hintPaint.textSize = 28f
        candidatePaint.apply {
            color = colorScheme.textPrimary
            textSize = 46f
            textAlign = Paint.Align.CENTER
        }
        candidateBoldPaint.apply {
            color = colorScheme.textPrimary
            textSize = 46f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        separatorPaint.color = colorScheme.keyboardSeparator
        shadowPaint.apply {
            color = colorScheme.shadow
            style = Paint.Style.FILL
            setShadowLayer(4f, 0f, 2f, colorScheme.shadow)
        }
        backgroundPaint.color = colorScheme.keyboardBackground
        popup.setColors(colorScheme)
        preview.setColors(colorScheme)
    }

    private var heightPercent = 100
    private var splitMode = false

    fun setGeometry(percent: Int, split: Boolean) {
        cancelPress()
        heightPercent = percent
        splitMode = split
        requestLayout()
        updateLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val rowHeightDp = `in`.unsigned.keyboard.layout.KeyboardGeometry.rowHeight(heightPercent)
        val height = (rowCount * rowHeightDp * context.resources.displayMetrics.density + stripHeight).toInt()
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cancelPress()
        updateLayout()
    }

    private fun updateLayout() {
        if (width == 0 || height == 0) return
        val top = stripHeight
        val engine = LayoutEngine(width, (height - top).toInt().coerceAtLeast(0))
        computedKeys = engine.computeLayout(activeLayout.page(pageId), rowCount, isShifted || capsLock).map {
            it.copy(bounds = RectF(it.bounds).apply {
                if (splitMode) {
                    val span = `in`.unsigned.keyboard.layout.KeyboardGeometry.splitSpan(left, right, width.toFloat(), width * .14f)
                    left = span.left
                    right = span.right
                }
                offset(0f, top)
            })
        }
        updateCandidateCells()
        accessibility.invalidateRoot()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
        backgroundImage?.let { image ->
            val source = Rect(0, 0, image.width, image.height)
            canvas.drawBitmap(image, source, RectF(0f, stripHeight, width.toFloat(), height.toFloat()), null)
            canvas.drawRect(0f, stripHeight, width.toFloat(), height.toFloat(), Paint().apply { color = android.graphics.Color.argb(((1 - brightness) * 255).toInt(), 0, 0, 0) })
        }
        drawCandidates(canvas)
        for (key in computedKeys) {
            val shadow = RectF(key.bounds).apply { top += 4f; bottom += 4f }
            canvas.drawRoundRect(shadow, 12f, 12f, shadowPaint)
            drawKey(canvas, key, key == pressedKey)
        }
        stroke?.takeIf { it.active && swipeTrail }?.points?.let { points ->
            trailPaint.color = colorScheme.textPrimary
            trailPaint.strokeWidth = 3f * resources.displayMetrics.density
            for (i in 1 until points.size) canvas.drawLine(points[i-1].x, points[i-1].y, points[i].x, points[i].y, trailPaint)
        }
    }

    private fun drawKey(canvas: Canvas, key: ComputedKey, pressed: Boolean) {
        val style = key.key.style
        val background = if (pressed) pressedPaint(style) else when (style) {
            KeyVisualStyle.NORMAL, KeyVisualStyle.SPACEBAR -> keyNormalPaint
            KeyVisualStyle.FUNCTIONAL -> keyFunctionalPaint
            KeyVisualStyle.ACTION -> keyActionPaint
        }
        canvas.drawRoundRect(key.bounds, 12f, 12f, background)
        if (borderWidth > 0f) {
            borderPaint.color = colorScheme.border
            borderPaint.strokeWidth = borderWidth
            canvas.drawRoundRect(RectF(key.bounds).apply { inset(borderWidth / 2, borderWidth / 2) }, 12f, 12f, borderPaint)
        }

        val label = displayLabel(key)
        if (key.key.action == KeyAction.EMOJI) return drawIcon(canvas, key.bounds, R.drawable.ic_kb_emoji, false, true)
        if (key.key.action == KeyAction.ARROW) return drawIcon(canvas, key.bounds, arrowIcon(key.key.target), false, true)
        if (key.key.action == KeyAction.SPACE && label.isEmpty()) return drawStyleName(canvas, key)
        if (label.isEmpty()) return
        val paint = when {
            style == KeyVisualStyle.ACTION || pressed -> textOnActionPaint
            style == KeyVisualStyle.FUNCTIONAL -> textSecondaryPaint
            else -> textPrimaryPaint
        }
        val hint = key.key.longPress.firstOrNull()?.takeIf {
            key.key.action == null && !(activeLayout.input == LayoutInput.LATIN && it.first().isLetter())
        }
        paint.textSize = when {
            hint != null -> (key.bounds.height() * 0.69f).coerceAtMost(44f)
            style == KeyVisualStyle.FUNCTIONAL -> 44f
            else -> 56f
        }
        val maxWidth = key.bounds.width() * 0.8f
        while (paint.measureText(label) > maxWidth && paint.textSize > 20f) paint.textSize -= 2f

        val labelCenter = if (hint == null) key.bounds.centerY() else key.bounds.top + key.bounds.height() * 0.62f
        val y = labelCenter - (paint.descent() + paint.ascent()) / 2
        canvas.drawText(label, key.bounds.centerX(), y, paint)

        if (hint != null) drawKeyHint(canvas, key, hint)
    }

    private fun drawKeyHint(canvas: Canvas, key: ComputedKey, hint: String) {
        hintPaint.textSize = (key.bounds.height() * 0.3f).coerceAtMost(28f)
        val halfWidth = hintPaint.measureText(hint) / 2
        canvas.drawText(hint, key.bounds.right - 5f - halfWidth, key.bounds.top - hintPaint.ascent(), hintPaint)
        hintPaint.textSize = 28f
    }

    private fun drawStyleName(canvas: Canvas, key: ComputedKey) {
        val name = currentStyleName ?: return
        hintPaint.textSize = 32f
        val maxWidth = key.bounds.width() * 0.9f
        val text = if (hintPaint.measureText(name) <= maxWidth) name else {
            name.take(hintPaint.breakText(name, true, maxWidth - hintPaint.measureText("…"), null)) + "…"
        }
        val y = key.bounds.centerY() - (hintPaint.descent() + hintPaint.ascent()) / 2
        canvas.drawText(text, key.bounds.centerX(), y, hintPaint)
        hintPaint.textSize = 28f
    }

    private val currentStyleName get() = inputMethods.firstOrNull { it.id == currentInputMethodId }?.name

    /** The strip and key geometry are computed before drawing or hit-testing either. */
    private fun updateCandidateCells() {
        candidateCells = emptyList()
        toolbarCells = emptyList()
        toggleCell = null
        chipCell = null
        if (inlineShown || width == 0 || stripSuppressed) return
        val showCandidates = !incognito && showStrip && candidates.isNotEmpty()
        val toolbar = toolbarItems.isNotEmpty()
        var x = 0f
        if (showCandidates && toolbar) {
            toggleCell = RectF(0f, 0f, toolbarCellWidth, stripHeight)
            x = toolbarCellWidth
        }
        if (toolbar && (!showCandidates || toolbarExpanded)) {
            toolbarCells = toolbarItems.indices.mapNotNull { index ->
                val left = x + index * toolbarCellWidth
                if (left + toolbarCellWidth > width) null else RectF(left, 0f, left + toolbarCellWidth, stripHeight) to index
            }
            val chipLeft = (toolbarCells.lastOrNull()?.first?.right ?: x) + 8f
            if (!showCandidates && clipChip != null && !incognito && width - chipLeft > toolbarCellWidth * 2) {
                chipCell = RectF(chipLeft, stripHeight * 0.15f, width - 8f, stripHeight * 0.85f)
            }
            return
        }
        if (!showCandidates && clipChip != null && !incognito) {
            chipCell = RectF(8f, stripHeight * 0.15f, width - 8f, stripHeight * 0.85f)
            return
        }
        if (!showCandidates) return
        val start = x
        candidateCells = buildList {
            for ((index, text) in candidates.withIndex()) {
                val paint = if (index == 0) candidateBoldPaint else candidatePaint
                val w = maxOf(paint.measureText(text) + 64f, (width - start) / 4f)
                if (x + w > width && isNotEmpty()) continue
                add(RectF(x, 0f, minOf(x + w, width.toFloat()), stripHeight) to index)
                x += w
            }
        }
    }

    private fun drawCandidates(canvas: Canvas) {
        if (inlineShown || stripSuppressed) return
        toggleCell?.let { drawIcon(canvas, it, if (toolbarExpanded) R.drawable.ic_kb_collapse else R.drawable.ic_kb_expand, false, true) }
        for ((cell, i) in toolbarCells) {
            val item = toolbarItems[i]
            drawIcon(canvas, cell, item.icon, item.active, item.enabled)
        }
        chipCell?.let { cell -> clipChip?.let { drawChip(canvas, cell, it) } }
        if (incognito) {
            val left = (toolbarCells.lastOrNull()?.first?.right ?: 0f)
            val y = stripHeight / 2f - (candidatePaint.descent() + candidatePaint.ascent()) / 2f
            canvas.drawText(context.getString(R.string.keyboard_incognito), (left + width) / 2f, y, candidatePaint)
            return
        }
        val h = stripHeight
        for ((cell, i) in candidateCells) {
            val paint = if (i == 0) candidateBoldPaint else candidatePaint
            val y = cell.centerY() - (paint.descent() + paint.ascent()) / 2
            val save = canvas.save()
            canvas.clipRect(cell)
            canvas.drawText(candidates[i], cell.centerX(), y, paint)
            if (i == hardwareCandidate) canvas.drawRect(cell.left + 4, cell.bottom - 4, cell.right - 4, cell.bottom, paint)
            canvas.restoreToCount(save)
            if (i > 0) canvas.drawRect(cell.left, h * 0.25f, cell.left + 2f, h * 0.75f, separatorPaint)
        }
    }

    private fun drawIcon(canvas: Canvas, cell: RectF, icon: Int, active: Boolean, enabled: Boolean) {
        if (icon == 0) return
        val drawable = toolbarIcons.getOrPut(icon) { AppCompatResources.getDrawable(context, icon)?.mutate() } ?: return
        val size = (cell.height() * 0.6f).toInt()
        if (active) {
            keyPressedPaint.color = colorScheme.keyAction
            canvas.drawCircle(cell.centerX(), cell.centerY(), cell.height() * 0.45f, keyPressedPaint)
        }
        drawable.setTint(if (active) colorScheme.textOnAction else colorScheme.textPrimary)
        drawable.alpha = if (enabled) 255 else 97
        val left = (cell.centerX() - size / 2f).toInt()
        val top = (cell.centerY() - size / 2f).toInt()
        drawable.setBounds(left, top, left + size, top + size)
        drawable.draw(canvas)
    }

    private fun drawChip(canvas: Canvas, cell: RectF, text: String) {
        keyPressedPaint.color = colorScheme.keyNormal
        canvas.drawRoundRect(cell, cell.height() / 2, cell.height() / 2, keyPressedPaint)
        val iconCell = RectF(cell.left, cell.top, cell.left + cell.height() * 1.2f, cell.bottom)
        drawIcon(canvas, iconCell, R.drawable.ic_kb_clipboard, false, true)
        chipPaint.color = colorScheme.textPrimary
        chipPaint.textSize = cell.height() * 0.5f
        chipPaint.textAlign = Paint.Align.LEFT
        val oneLine = text.replace('\n', ' ')
        val room = cell.right - iconCell.right - 16f
        val shown = if (chipPaint.measureText(oneLine) <= room) oneLine else {
            oneLine.take(chipPaint.breakText(oneLine, true, room - chipPaint.measureText("…"), null)) + "…"
        }
        canvas.drawText(shown, iconCell.right, cell.centerY() - (chipPaint.descent() + chipPaint.ascent()) / 2, chipPaint)
    }

    private fun toolbarAt(x: Float, y: Float): Int? = toolbarCells.firstOrNull { it.first.contains(x, y) }?.second

    private fun activateStripCell(id: Int): Boolean {
        if (id == CHIP_ID) {
            if (chipCell == null) return false
            keyFeedback()
            listener?.onClipChip()
            return true
        }
        if (id == TOGGLE_ID) {
            if (toggleCell == null) return false
            keyFeedback()
            toolbarExpanded = !toolbarExpanded
            clearVirtualFocus(candidatesOnly = true)
            updateLayout()
            return true
        }
        val item = toolbarItems.getOrNull(id - TOOLBAR_ID_START)?.takeIf { toolbarCells.any { c -> c.second == id - TOOLBAR_ID_START } }
            ?: return false
        if (!item.enabled) return false
        keyFeedback()
        listener?.onToolbarAction(item.id)
        return true
    }

    private fun populateStripNode(id: Int, node: AccessibilityNodeInfoCompat) {
        if (id == CHIP_ID) {
            val cell = chipCell
            node.contentDescription = clipChip?.let { context.getString(R.string.clipboard_chip, it) } ?: ""
            node.className = "android.widget.Button"
            node.setBoundsInParent(Rect().also { r -> cell?.roundOut(r) })
            node.isEnabled = cell != null
            node.isClickable = cell != null
            if (cell != null) node.addAction(AccessibilityActionCompat.ACTION_CLICK)
            return
        }
        val bounds = if (id == TOGGLE_ID) toggleCell else toolbarCells.firstOrNull { it.second == id - TOOLBAR_ID_START }?.first
        val item = toolbarItems.getOrNull(id - TOOLBAR_ID_START)
        if (bounds == null || (id != TOGGLE_ID && item == null)) {
            node.contentDescription = ""
            node.setBoundsInParent(Rect())
            node.isEnabled = false
            return
        }
        node.contentDescription = if (id == TOGGLE_ID) {
            context.getString(if (toolbarExpanded) R.string.toolbar_show_suggestions else R.string.toolbar_show)
        } else item!!.label
        node.className = "android.widget.Button"
        node.setBoundsInParent(Rect().also(bounds::roundOut))
        node.isEnabled = id == TOGGLE_ID || item!!.enabled
        node.isCheckable = item?.id == "incognito"
        node.isChecked = item?.active == true
        node.isClickable = true
        node.addAction(AccessibilityActionCompat.ACTION_CLICK)
    }

    private fun pressedPaint(style: KeyVisualStyle): Paint {
        keyPressedPaint.color = when (style) {
            KeyVisualStyle.NORMAL, KeyVisualStyle.SPACEBAR -> colorScheme.keyNormalPressed
            KeyVisualStyle.FUNCTIONAL -> colorScheme.keyFunctionalPressed
            KeyVisualStyle.ACTION -> colorScheme.keyActionPressed
        }
        return keyPressedPaint
    }

    private fun displayLabel(key: ComputedKey): String = when (key.key.action) {
        KeyAction.SHIFT -> if (capsLock) "⇪" else "⇧"
        KeyAction.NEXT_INPUT_METHOD -> inputMethodLabel
        KeyAction.ENTER -> enterLabel ?: key.label
        else -> key.label
    }

    private fun accessibleLabel(key: ComputedKey): String = when (key.key.action) {
        KeyAction.SHIFT -> context.getString(when {
            capsLock -> R.string.key_caps_lock_on
            isShifted -> R.string.key_shift_on
            else -> R.string.key_shift
        })
        KeyAction.DELETE -> context.getString(R.string.key_delete)
        KeyAction.EMOJI -> context.getString(R.string.panel_emoji)
        KeyAction.ARROW -> context.getString(when (key.key.target) {
            "left" -> R.string.edit_left
            "right" -> R.string.edit_right
            "up" -> R.string.edit_up
            else -> R.string.edit_down
        })
        KeyAction.SPACE -> currentStyleName?.let { context.getString(R.string.key_space_style, it) }
            ?: context.getString(R.string.key_space)
        KeyAction.ENTER -> enterLabel ?: context.getString(R.string.key_enter)
        KeyAction.SYMBOLS -> context.getString(if (showingSymbols) R.string.key_letters else R.string.key_symbols)
        KeyAction.PAGE -> if (activeLayout.role == LayoutRole.SYMBOLS) {
            context.getString(if (key.key.target == activeLayout.pages.first().id)
                R.string.key_numbers_and_symbols else R.string.key_more_symbols)
        } else key.label.ifBlank { context.getString(R.string.key_more_symbols) }
        KeyAction.NEXT_INPUT_METHOD -> inputMethods.firstOrNull { it.id == currentInputMethodId }?.let {
            context.getString(R.string.key_switch_style, it.name)
        } ?: context.getString(R.string.key_options)
        null -> key.label.ifBlank { key.key.outputFor(isShifted || capsLock).orEmpty() }
    }

    private fun longClickLabel(key: ComputedKey): String? = when (key.key.action) {
        KeyAction.NEXT_INPUT_METHOD -> context.getString(R.string.key_options)
        KeyAction.SPACE -> context.getString(R.string.key_choose_style).takeIf { inputMethods.isNotEmpty() }
        null -> key.key.longPress.firstOrNull()?.let { context.getString(R.string.key_alternate, it) }
        else -> null
    }

    private fun clearVirtualFocus(candidatesOnly: Boolean = false) {
        val id = accessibility.accessibilityFocusedVirtualViewId
        if (id != ExploreByTouchHelper.INVALID_ID && (!candidatesOnly || id >= CANDIDATE_ID_START)) {
            accessibility.getAccessibilityNodeProvider(this)?.performAction(
                id, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null
            )
        }
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        accessibility.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    private fun candidateAt(x: Float, y: Float): Int? =
        candidateCells.firstOrNull { it.first.contains(x, y) }?.second

    private fun selectCandidate(index: Int) {
        keyFeedback()
        listener?.onCandidateSelected(index)
    }

    private fun performKeyLongClick(key: ComputedKey): Boolean {
        if (longClickLabel(key) == null) return false
        keyFeedback()
        if (key.key.action == KeyAction.NEXT_INPUT_METHOD || key.key.action == KeyAction.SPACE) showInputMethodPicker()
        else typeAlternate(alternates(key).first())
        return true
    }

    private fun alternates(key: ComputedKey): List<String> {
        val shifted = isShifted || capsLock
        return key.key.longPress.map { if (shifted) it.uppercase() else it }.distinct()
    }

    private fun typeAlternate(text: String) {
        listener?.onText(text, null)
        if (isShifted) {
            isShifted = false
            autoShifted = false
            updateLayout()
        }
    }

    private fun activatesOnDown(key: ComputedKey) = when (key.key.action) {
        KeyAction.DELETE, KeyAction.SHIFT, KeyAction.PAGE, KeyAction.SYMBOLS, KeyAction.ARROW -> true
        else -> false
    }

    private fun arrowIcon(target: String?) = when (target) {
        "left" -> R.drawable.ic_kb_arrow_left
        "right" -> R.drawable.ic_kb_arrow_right
        "up" -> R.drawable.ic_kb_arrow_up
        else -> R.drawable.ic_kb_arrow_down
    }

    // The clickable targets are the virtual buttons, not the canvas view itself.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPress()
                if (event.y < stripHeight) {
                    when {
                        toggleCell?.contains(event.x, event.y) == true -> activateStripCell(TOGGLE_ID)
                        chipCell?.contains(event.x, event.y) == true -> activateStripCell(CHIP_ID)
                        else -> toolbarAt(event.x, event.y)?.let { activateStripCell(TOOLBAR_ID_START + it) }
                            ?: candidateAt(event.x, event.y)?.let(::selectCandidate)
                    }
                    return true
                }
                val key = computedKeys.find { it.bounds.contains(event.x, event.y) } ?: return true
                pressedKey = key
                if (swipeTyping && !showingSymbols && activeLayout.role == LayoutRole.LETTERS &&
                    activeLayout.input == LayoutInput.LATIN && letter(key) &&
                    !(context.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled) {
                    stroke = GestureStroke(event.x, event.y, event.eventTime, key.bounds.width(), swipeSensitivity, longPressDelay)
                }
                longPressFired = false
                downX = event.x
                deleteRepeats = 0
                swipeWords = -1
                cursorSteps = null
                keyFeedback()
                playSoundEffect(key.key.action)
                if (keyPreview && key.key.action == null) preview.show(key.bounds, listOf(displayLabel(key)), -1, 1.3f)
                when (key.key.action) {
                    KeyAction.DELETE -> {
                        // With swipe-to-delete a tap deletes on release, so a swipe deletes nothing extra.
                        if (!gestureDelete) activateKey(key)
                        handler.postDelayed(repeatDelete, 400)
                    }
                    KeyAction.SHIFT, KeyAction.PAGE, KeyAction.SYMBOLS -> activateKey(key)
                    KeyAction.ARROW -> {
                        activateKey(key)
                        handler.postDelayed(repeatArrow, 400)
                    }
                    else -> handler.postDelayed(longPress, longPressDelay)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val key = pressedKey ?: return true
                val gesture = stroke
                if (gesture != null && !longPressFired && !popup.isShowing) {
                    for (i in 0 until event.historySize) gesture.add(event.getHistoricalX(i), event.getHistoricalY(i), event.getHistoricalEventTime(i))
                    if (gesture.add(event.x, event.y, event.eventTime)) {
                        handler.removeCallbacks(longPress)
                        preview.dismiss()
                        invalidate()
                        return true
                    }
                }
                if (popup.isShowing) popup.select(event.x, event.y, key.bounds.bottom + key.bounds.height())
                else if (key.key.action == KeyAction.DELETE && gestureDelete && deleteRepeats == 0) trackDeleteSwipe(event.x)
                else if (key.key.action == KeyAction.SPACE && spaceCursor && !longPressFired) trackCursorSlide(event.x)
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(repeatDelete)
                handler.removeCallbacks(repeatArrow)
                handler.removeCallbacks(longPress)
                val key = pressedKey
                pressedKey = null
                preview.dismiss()
                val gesture = stroke
                stroke = null
                if (gesture?.cancelled == true) { invalidate(); return true }
                if (gesture != null && !longPressFired && gesture.add(event.x, event.y, event.eventTime)) {
                    if (event.x in 0f..width.toFloat() && event.y in stripHeight..height.toFloat()) finishGesture(gesture)
                    invalidate()
                    return true
                }
                if (gesture?.cancelled == true) { invalidate(); return true }
                if (cursorSteps != null) {
                    cursorSteps = null
                    listener?.onCursorMoveEnd()
                    invalidate()
                    return true
                }
                if (key?.key?.action == KeyAction.DELETE) {
                    when {
                        swipeWords >= 0 -> listener?.onDeleteSwipeEnd(true)
                        gestureDelete && deleteRepeats == 0 -> activateKey(key)
                    }
                    swipeWords = -1
                    invalidate()
                    return true
                }
                if (popup.isShowing) {
                    val choice = popup.items.getOrNull(popup.selected)
                    popup.dismiss()
                    choice?.let(::typeAlternate)
                    invalidate()
                    return true
                }
                if (key != null && !longPressFired && !activatesOnDown(key) && key.bounds.contains(event.x, event.y)) {
                    activateKey(biasedKey(key, event.x))
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelPress()
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> { cancelPress(); invalidate() }
        }
        return true
    }

    private fun handleModifier(key: ComputedKey) {
        when (key.key.action) {
            KeyAction.SHIFT -> {
                when {
                    capsLock -> capsLock = false
                    autoShifted -> isShifted = false
                    isShifted -> { capsLock = true; isShifted = false }
                    else -> isShifted = true
                }
                autoShifted = false
            }
            KeyAction.PAGE -> {
                clearVirtualFocus()
                pageId = key.key.target
            }
            KeyAction.SYMBOLS -> {
                clearVirtualFocus()
                showingSymbols = !showingSymbols
                pageId = null
            }
            else -> {}
        }
        updateLayout()
    }

    /** Only taps just inside a left/right letter edge can be reassigned. Holds and drag gestures cannot. */
    private fun biasedKey(primary: ComputedKey, x: Float): ComputedKey {
        fun letter(key: ComputedKey) = key.key.takeIf { it.action == null }
            ?.outputFor(isShifted || capsLock)?.singleOrNull()?.takeIf { it in 'a'..'z' || it in 'A'..'Z' }
        val base = letter(primary) ?: return primary
        val rect = primary.bounds
        val left = x < rect.centerX()
        val distance = if (left) x - rect.left else rect.right - x
        if (distance > rect.width() * 0.12f || kotlin.math.abs(downX - x) > rect.width() * 0.12f) return primary
        val next = computedKeys.firstOrNull {
            it !== primary && it.bounds.top == rect.top && it.bounds.bottom == rect.bottom &&
                (if (left) rect.left - it.bounds.right else it.bounds.left - rect.right) in 0f..7f
        } ?: return primary
        val alt = letter(next) ?: return primary
        return if (listener?.preferAdjacentLetter(base, alt) == true) next else primary
    }

    private fun activateKey(key: ComputedKey) {
        val l = listener ?: return
        when (key.key.action) {
            null -> {
                val shifted = isShifted || capsLock
                val text = key.key.outputFor(shifted) ?: return
                l.onText(text, key.key.afterConsonant)
                if (isShifted) {
                    isShifted = false
                    autoShifted = false
                    updateLayout()
                }
            }
            KeyAction.SPACE -> l.onSpace()
            KeyAction.ENTER -> l.onEnter()
            KeyAction.NEXT_INPUT_METHOD -> if (inputMethods.isEmpty()) showInputMethodPicker() else l.onNextInputMethod()
            KeyAction.DELETE -> l.onDelete()
            KeyAction.EMOJI -> l.onEmojiKey()
            KeyAction.ARROW -> l.onArrowKey(key.key.target.orEmpty())
            KeyAction.SHIFT, KeyAction.PAGE, KeyAction.SYMBOLS -> handleModifier(key)
        }
    }

    private fun trackDeleteSwipe(x: Float) {
        val distance = downX - x
        if (swipeWords < 0 && distance < swipeThreshold) return
        if (swipeWords < 0) handler.removeCallbacks(repeatDelete)
        val words = if (distance < swipeThreshold) 0 else ((distance - swipeThreshold) / swipeWordStep).toInt() + 1
        if (words != swipeWords) {
            swipeWords = words
            keyFeedback()
            listener?.onDeleteSwipe(words)
        }
    }

    private fun trackCursorSlide(x: Float) {
        val distance = x - downX
        val previousSteps = cursorSteps
        if (previousSteps == null) {
            if (abs(distance) < swipeThreshold) return
            handler.removeCallbacks(longPress)
        }
        val travel = (abs(distance) - swipeThreshold).coerceAtLeast(0f)
        val steps = (sign(distance) * travel / cursorStep).toInt()
        val delta = steps - (previousSteps ?: 0)
        if (delta != 0) listener?.onCursorMove(delta)
        cursorSteps = steps
    }

    private fun cancelPress() {
        stroke = null
        if (cursorSteps != null) listener?.onCursorMoveEnd()
        cursorSteps = null
        if (swipeWords >= 0) listener?.onDeleteSwipeEnd(false)
        swipeWords = -1
        handler.removeCallbacks(repeatDelete)
        handler.removeCallbacks(repeatArrow)
        handler.removeCallbacks(longPress)
        popup.dismiss()
        preview.dismiss()
        pressedKey = null
    }

    override fun onDetachedFromWindow() {
        cancelPress()
        super.onDetachedFromWindow()
    }

    private fun showInputMethodPicker() {
        val textColor = colorScheme.textPrimary
        val popupView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            background = GradientDrawable().apply {
                setColor(colorScheme.keyNormal)
                cornerRadius = 16f
            }
        }
        val popup = PopupWindow(popupView, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, true)
        popup.elevation = 10f

        fun item(text: String, onClick: () -> Unit) = TextView(context).apply {
            this.text = text
            textSize = 18f
            setPadding(16, 16, 16, 16)
            setTextColor(textColor)
            setOnClickListener { onClick(); popup.dismiss() }
        }

        for (im in inputMethods) {
            val mark = if (im.id == currentInputMethodId) "✓  " else "     "
            popupView.addView(item(mark + im.name) { listener?.onInputMethodSelected(im.id) })
        }
        popupView.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2).apply { setMargins(0, 16, 0, 16) }
            setBackgroundColor(colorScheme.keyboardSeparator)
        })
        popupView.addView(item(context.getString(R.string.hardware_system_ime)) { listener?.onSystemInputMethod() })
        popupView.addView(item("⚙  Settings") {
            context.startActivity(Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
        val privacyLabel = when {
            incognitoRequired -> R.string.keyboard_incognito_required
            incognito -> R.string.keyboard_incognito_disable
            else -> R.string.keyboard_incognito_enable
        }
        popupView.addView(item(context.getString(privacyLabel)) { listener?.onToggleIncognito() }.apply {
            isEnabled = !incognitoRequired
        })
        popup.showAtLocation(this, Gravity.CENTER, 0, 0)
    }

    private fun keyFeedback() {
        if (!vibrationEnabled) return
        if (vibrationMs <= 0) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            return
        }
        val v = vibrator ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(vibrationMs.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(vibrationMs.toLong())
            }
        } catch (e: Exception) {
            // Some devices refuse vibration; typing must not fail because of it.
        }
    }

    private fun playSoundEffect(action: KeyAction? = null) {
        if (!soundEnabled) return
        val effect = when (action) {
            KeyAction.DELETE -> AudioManager.FX_KEYPRESS_DELETE
            KeyAction.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
            KeyAction.ENTER -> AudioManager.FX_KEYPRESS_RETURN
            else -> AudioManager.FX_KEYPRESS_STANDARD
        }
        try {
            if (soundVolume <= 0) audioManager?.playSoundEffect(effect)
            else audioManager?.playSoundEffect(effect, soundVolume / 100f)
        } catch (e: Exception) {
            // Same as vibration.
        }
    }
    companion object {
        const val DEFAULT_LONG_PRESS_DELAY = 300
        private const val WORD_REPEAT_AFTER = 20
        private const val CANDIDATE_ID_START = 100_000
        private const val TOOLBAR_ID_START = 200_000
        private const val TOGGLE_ID = 300_000
        private const val CHIP_ID = 300_001
        private const val ALTERNATE_ACTION_START = 0x00A0_0000
    }
}
