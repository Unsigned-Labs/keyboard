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
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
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

    private val density get() = context.resources.displayMetrics.density
    private val scaledDensity get() = minOf(context.resources.displayMetrics.scaledDensity, density * 1.25f)
    private fun dp(value: Float) = value * density
    private fun sp(value: Float) = value * scaledDensity

    private val symbolsLayout: KeyboardLayout
        get() = PackRepository.roleLayout(LayoutRole.SYMBOLS) ?: layout
    private var layout: KeyboardLayout = run {
        PackRepository.ensureLoaded(context)
        checkNotNull(PackRepository.roleLayout(LayoutRole.SYMBOLS)) { "Missing symbols pack" }
    }
    private var layerState: LayerState = LayerState.Letters()
    private var shiftState: ShiftState = ShiftState.OFF
    private val pageId get() = layerState.pageId
    private val showingSymbols get() = layerState.isSymbols
    private val isShifted get() = shiftState.isSingleShift
    private val capsLock get() = shiftState.isCapsLock
    private var inputMethodLabel = "🌐"
    private var inputMethods: List<InputMethodInfo> = emptyList()
    private var currentInputMethodId: String? = null
    private var cachedStyleName: String? = null
    private var cachedStyleFitted: String? = null
    private var cachedChipText: String? = null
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
    private var fittedTextSizes = FloatArray(0)
    private var keyHints = arrayOfNulls<String>(0)

    // Reusable scratch geometry/paint objects for zero-allocation onDraw().
    private val tmpShadowRect = RectF()
    private val tmpKeyRect = RectF()
    private val tmpBorderRect = RectF()
    private val tmpChipIconRect = RectF()
    private val tmpImageSrc = Rect()
    private val tmpImageDst = RectF()
    private val dimPaint = Paint()
    private val shiftIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var touchState: TouchState = TouchState.Idle
    private val pressedKey: ComputedKey? get() = touchState.pressedKey
    private val activeStroke: GestureStroke? get() = (touchState as? TouchState.KeyPressed)?.stroke
    private val popup = KeyPopup(this)
    private val preview = KeyPopup(this)
    private var keyPreview = true
    private var gestureDelete = true
    private var swipeTyping = false
    private var swipeTrail = true
    private var swipeSensitivity = 1f
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val accessibilityManager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    private var touchExplorationEnabled = accessibilityManager?.isTouchExplorationEnabled == true
    private val touchExplorationListener = AccessibilityManager.TouchExplorationStateChangeListener { enabled ->
        touchExplorationEnabled = enabled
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
        touchState = TouchState.Idle
        listener?.onGesture(org.json.JSONObject().put("keys", keys).put("points", points).put("limit", 8)
            .put("sensitivity", swipeSensitivity).put("case", casing).put("block_offensive", true).toString())
        val nextShift = shiftState.onTextCommitted()
        if (nextShift != shiftState) { shiftState = nextShift; updateLayout() }
    }
    private var spaceCursor = true
    private val cursorStep = 12 * context.resources.displayMetrics.density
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
        // Never call Bitmap.recycle() synchronously while HWUI display lists may still reference it.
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

    private var colorScheme: KeyboardColorScheme = run {
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        PackRepository.colorScheme(dark) ?: KeyboardColorScheme.fallback(dark)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val repeatDelete = object : Runnable {
        override fun run() {
            val state = touchState as? TouchState.KeyPressed ?: return
            if (state.pressedKey.key.action == KeyAction.DELETE) {
                keyFeedback()
                val repeats = state.deleteRepeats + 1
                touchState = state.copy(deleteRepeats = repeats)
                if (repeats > WORD_REPEAT_AFTER) {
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
            val state = touchState as? TouchState.KeyPressed ?: return
            if (state.pressedKey.key.action != KeyAction.ARROW) return
            listener?.onArrowKey(state.pressedKey.key.target.orEmpty())
            handler.postDelayed(this, 60)
        }
    }
    private val longPress = Runnable {
        val state = touchState as? TouchState.KeyPressed ?: return@Runnable
        val key = state.pressedKey
        if (key.key.action == null && key.key.longPress.isNotEmpty()) {
            keyFeedback()
            preview.dismiss()
            popup.show(key.bounds, alternates(key), 0)
            touchState = TouchState.LongPressPopup(key, state.activePointerId)
        } else if (performKeyLongClick(key)) {
            touchState = state.copy(longPressConsumed = true, stroke = null)
        }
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
        layerState = LayerState.Letters()
        shiftState = ShiftState.OFF
        if (heightChanged) requestLayout()
        updateLayout()
    }

    /** Shift chosen by the editor's caps mode; a shift the user set stays until it is used. */
    fun setAutoShift(on: Boolean) {
        val next = shiftState.onAutoShift(on)
        if (next == shiftState) return
        shiftState = next
        updateLayout()
    }

    fun setInputMethods(all: List<InputMethodInfo>, currentId: String?) {
        val previousId = currentInputMethodId
        inputMethods = all
        currentInputMethodId = currentId
        cachedStyleName = all.firstOrNull { it.id == currentId }?.name
        refreshStyleNameCache()
        accessibility.invalidateRoot()
        if (previousId != null && currentId != null && previousId != currentId) {
            cachedStyleName?.let { announceForAccessibility(it) }
        }
        invalidate()
    }

    fun setEnterLabel(label: String?) {
        if (enterLabel == label) return
        enterLabel = label
        rebuildKeyRenderCache()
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
        val toggled = active != incognito
        if (active) clearVirtualFocus(candidatesOnly = true)
        val previousHeight = stripHeight
        incognito = active
        incognitoRequired = required
        if (toggled && isAttachedToWindow) {
            announceForAccessibility(if (active) context.getString(R.string.keyboard_incognito) else ANNOUNCEMENT_INCOGNITO_OFF)
        }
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
        textOnActionPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        hintPaint.textSize = sp(10.5f)
        candidatePaint.apply {
            color = colorScheme.textPrimary
            textSize = sp(16f)
            textAlign = Paint.Align.CENTER
        }
        candidateBoldPaint.apply {
            color = colorScheme.textPrimary
            textSize = sp(16f)
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        separatorPaint.color = colorScheme.keyboardSeparator
        shadowPaint.apply {
            color = colorScheme.shadow
            style = Paint.Style.FILL
        }
        shiftIndicatorPaint.apply {
            color = colorScheme.keyAction
            style = Paint.Style.FILL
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
        computedKeys = engine.computeLayout(activeLayout.page(pageId), rowCount, shiftState.isShifted).map {
            it.copy(bounds = RectF(it.bounds).apply {
                if (splitMode) {
                    val span = `in`.unsigned.keyboard.layout.KeyboardGeometry.splitSpan(left, right, width.toFloat(), width * .14f)
                    left = span.left
                    right = span.right
                }
                offset(0f, top)
            })
        }
        rebuildKeyRenderCache()
        refreshStyleNameCache()
        updateCandidateCells()
        accessibility.invalidateRoot()
        invalidate()
    }

    /** Pre-computes per-key fitted text sizes and hint labels so [onDraw] does zero measureText loops. */
    private fun rebuildKeyRenderCache() {
        val count = computedKeys.size
        val sizes = FloatArray(count)
        val hints = arrayOfNulls<String>(count)
        val normalSize = sp(20f)
        val functionalSize = sp(16f)
        val minSize = sp(10f)
        val step = dp(1f)
        for (i in 0 until count) {
            val key = computedKeys[i]
            val hint = key.key.longPress.firstOrNull()?.takeIf {
                key.key.action == null && !(activeLayout.input == LayoutInput.LATIN && it.first().isLetter())
            }
            hints[i] = hint
            val label = displayLabel(key)
            if (label.isEmpty()) {
                sizes[i] = normalSize
                continue
            }
            val paint = when (key.key.style) {
                KeyVisualStyle.ACTION -> textOnActionPaint
                KeyVisualStyle.FUNCTIONAL -> textSecondaryPaint
                else -> textPrimaryPaint
            }
            var size = when {
                hint != null -> (key.bounds.height() * 0.56f).coerceAtMost(sp(17.5f))
                key.key.style == KeyVisualStyle.FUNCTIONAL -> functionalSize
                else -> normalSize
            }
            val maxWidth = key.bounds.width() * 0.82f
            paint.textSize = size
            while (paint.measureText(label) > maxWidth && size > minSize) {
                size -= step
                paint.textSize = size
            }
            sizes[i] = size
        }
        fittedTextSizes = sizes
        keyHints = hints
    }

    private fun refreshStyleNameCache() {
        val name = cachedStyleName
        val spaceKey = computedKeys.firstOrNull { it.key.action == KeyAction.SPACE }
        if (name == null || spaceKey == null) {
            cachedStyleFitted = name
            return
        }
        hintPaint.textSize = sp(11.5f)
        val maxWidth = spaceKey.bounds.width() * 0.88f
        cachedStyleFitted = if (hintPaint.measureText(name) <= maxWidth) name else {
            val ellipsisW = hintPaint.measureText("…")
            name.take(hintPaint.breakText(name, true, (maxWidth - ellipsisW).coerceAtLeast(0f), null)) + "…"
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
        backgroundImage?.let { image ->
            tmpImageSrc.set(0, 0, image.width, image.height)
            tmpImageDst.set(0f, stripHeight, width.toFloat(), height.toFloat())
            canvas.drawBitmap(image, tmpImageSrc, tmpImageDst, null)
            if (brightness < 1f) {
                dimPaint.color = android.graphics.Color.argb(((1f - brightness) * 255).toInt().coerceIn(0, 255), 0, 0, 0)
                canvas.drawRect(tmpImageDst, dimPaint)
            }
        }
        drawCandidates(canvas)
        val radius = dp(6f)
        val shadowOffset = dp(1.5f)
        val pressed = pressedKey
        for (i in computedKeys.indices) {
            val key = computedKeys[i]
            val isPressed = key == pressed
            if (!isPressed) {
                tmpShadowRect.set(key.bounds)
                tmpShadowRect.offset(0f, shadowOffset)
                canvas.drawRoundRect(tmpShadowRect, radius, radius, shadowPaint)
            }
            drawKey(canvas, i, key, isPressed, radius)
        }
        if (swipeTrail) activeStroke?.takeIf { it.active }?.let { drawTrail(canvas, it) }
    }

    /** Draws a tapered, fading swipe trail from tail to head. */
    private fun drawTrail(canvas: Canvas, gesture: GestureStroke) {
        val points = gesture.points
        val count = points.size
        if (count < 2) return
        val baseColor = colorScheme.keyAction and 0x00FFFFFF
        val minWidth = dp(1.5f)
        val maxWidth = dp(5.5f)
        val denom = (count - 1).toFloat()
        for (i in 1 until count) {
            val t = i / denom
            val alpha = (35 + 185 * t * t).toInt().coerceIn(0, 255)
            trailPaint.color = (alpha shl 24) or baseColor
            trailPaint.strokeWidth = minWidth + (maxWidth - minWidth) * t
            canvas.drawLine(points[i - 1].x, points[i - 1].y, points[i].x, points[i].y, trailPaint)
        }
    }

    private fun drawKey(canvas: Canvas, index: Int, key: ComputedKey, pressed: Boolean, radius: Float) {
        val style = key.key.style
        tmpKeyRect.set(key.bounds)
        if (pressed) tmpKeyRect.offset(0f, dp(0.75f))
        val isShiftActive = key.key.action == KeyAction.SHIFT && shiftState.isShifted
        val background = when {
            pressed -> pressedPaint(style)
            isShiftActive -> keyActionPaint
            style == KeyVisualStyle.NORMAL || style == KeyVisualStyle.SPACEBAR -> keyNormalPaint
            style == KeyVisualStyle.FUNCTIONAL -> keyFunctionalPaint
            else -> keyActionPaint
        }
        canvas.drawRoundRect(tmpKeyRect, radius, radius, background)
        val effectiveBorder = if (borderWidth > 0f) dp(borderWidth) else if (style == KeyVisualStyle.NORMAL || style == KeyVisualStyle.SPACEBAR) dp(0.5f) else 0f
        if (effectiveBorder > 0f) {
            borderPaint.color = if (borderWidth > 0f) colorScheme.border else ((colorScheme.keyboardSeparator and 0x00FFFFFF) or 0x44000000)
            borderPaint.strokeWidth = effectiveBorder
            tmpBorderRect.set(tmpKeyRect)
            tmpBorderRect.inset(effectiveBorder / 2f, effectiveBorder / 2f)
            canvas.drawRoundRect(tmpBorderRect, radius, radius, borderPaint)
        }

        val label = displayLabel(key)
        if (key.key.action == KeyAction.EMOJI) return drawIcon(canvas, tmpKeyRect, R.drawable.ic_kb_emoji, false, true)
        if (key.key.action == KeyAction.ARROW) return drawIcon(canvas, tmpKeyRect, arrowIcon(key.key.target), false, true)
        if (key.key.action == KeyAction.SPACE && label.isEmpty()) return drawStyleName(canvas, tmpKeyRect)
        if (label.isEmpty()) return
        val paint = when {
            style == KeyVisualStyle.ACTION || isShiftActive || pressed -> textOnActionPaint
            style == KeyVisualStyle.FUNCTIONAL -> textSecondaryPaint
            else -> textPrimaryPaint
        }
        val hint = if (index < keyHints.size) keyHints[index] else null
        paint.textSize = if (index < fittedTextSizes.size) fittedTextSizes[index] else sp(20f)
        val labelCenter = if (hint == null) tmpKeyRect.centerY() else tmpKeyRect.top + tmpKeyRect.height() * 0.62f
        val y = labelCenter - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(label, tmpKeyRect.centerX(), y, paint)

        if (key.key.action == KeyAction.SHIFT && capsLock) {
            val barW = tmpKeyRect.width() * 0.28f
            val barH = dp(2f)
            val barY = tmpKeyRect.bottom - dp(5f)
            shiftIndicatorPaint.color = colorScheme.textOnAction
            canvas.drawRoundRect(tmpKeyRect.centerX() - barW / 2f, barY - barH, tmpKeyRect.centerX() + barW / 2f, barY, barH / 2f, barH / 2f, shiftIndicatorPaint)
        }

        if (hint != null) drawKeyHint(canvas, tmpKeyRect, hint)
    }

    private fun drawKeyHint(canvas: Canvas, rect: RectF, hint: String) {
        hintPaint.textSize = (rect.height() * 0.24f).coerceAtMost(sp(10.5f))
        val halfWidth = hintPaint.measureText(hint) / 2f
        canvas.drawText(hint, rect.right - dp(4f) - halfWidth, rect.top + dp(2f) - hintPaint.ascent(), hintPaint)
    }

    private fun drawStyleName(canvas: Canvas, rect: RectF) {
        val text = cachedStyleFitted ?: return
        hintPaint.textSize = sp(11.5f)
        val y = rect.centerY() - (hintPaint.descent() + hintPaint.ascent()) / 2f
        canvas.drawText(text, rect.centerX(), y, hintPaint)
    }

    private val currentStyleName get() = cachedStyleName

    /** The strip and key geometry are computed before drawing or hit-testing either. */
    private fun updateCandidateCells() {
        candidateCells = emptyList()
        toolbarCells = emptyList()
        toggleCell = null
        chipCell = null
        cachedChipText = null
        if (inlineShown || width == 0 || stripSuppressed) return
        val showCandidates = !incognito && showStrip && candidates.isNotEmpty()
        val toolbar = toolbarItems.isNotEmpty()
        val chipMargin = dp(4f)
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
            val chipLeft = (toolbarCells.lastOrNull()?.first?.right ?: x) + chipMargin
            if (!showCandidates && clipChip != null && !incognito && width - chipLeft > toolbarCellWidth * 2) {
                val cell = RectF(chipLeft, stripHeight * 0.15f, width - chipMargin, stripHeight * 0.85f)
                chipCell = cell
                cachedChipText = fitChipText(clipChip!!, cell)
            }
            return
        }
        if (!showCandidates && clipChip != null && !incognito) {
            val cell = RectF(chipMargin, stripHeight * 0.15f, width - chipMargin, stripHeight * 0.85f)
            chipCell = cell
            cachedChipText = fitChipText(clipChip!!, cell)
            return
        }
        if (!showCandidates) return
        val start = x
        val candidatePad = dp(24f)
        candidateCells = buildList {
            for ((index, text) in candidates.withIndex()) {
                val paint = if (index == 0) candidateBoldPaint else candidatePaint
                val w = maxOf(paint.measureText(text) + candidatePad, (width - start) / 4f)
                if (x + w > width && isNotEmpty()) continue
                add(RectF(x, 0f, minOf(x + w, width.toFloat()), stripHeight) to index)
                x += w
            }
        }
    }

    private fun fitChipText(text: String, cell: RectF): String {
        chipPaint.textSize = cell.height() * 0.5f
        val oneLine = text.replace('\n', ' ')
        val iconRight = cell.left + cell.height() * 1.2f
        val room = (cell.right - iconRight - dp(8f)).coerceAtLeast(0f)
        return if (chipPaint.measureText(oneLine) <= room) oneLine else {
            val ellipsisW = chipPaint.measureText("…")
            oneLine.take(chipPaint.breakText(oneLine, true, (room - ellipsisW).coerceAtLeast(0f), null)) + "…"
        }
    }

    private fun drawCandidates(canvas: Canvas) {
        if (inlineShown || stripSuppressed) return
        toggleCell?.let { drawIcon(canvas, it, if (toolbarExpanded) R.drawable.ic_kb_collapse else R.drawable.ic_kb_expand, false, true) }
        for ((cell, i) in toolbarCells) {
            val item = toolbarItems[i]
            drawIcon(canvas, cell, item.icon, item.active, item.enabled)
        }
        chipCell?.let { cell -> cachedChipText?.let { drawChip(canvas, cell, it) } }
        if (incognito) {
            val left = (toolbarCells.lastOrNull()?.first?.right ?: 0f)
            val y = stripHeight / 2f - (candidatePaint.descent() + candidatePaint.ascent()) / 2f
            canvas.drawText(context.getString(R.string.keyboard_incognito), (left + width) / 2f, y, candidatePaint)
            return
        }
        val h = stripHeight
        val hwBarH = dp(2f)
        val hwInset = dp(2f)
        val sepW = dp(1f)
        for ((cell, i) in candidateCells) {
            val paint = if (i == 0) candidateBoldPaint else candidatePaint
            val y = cell.centerY() - (paint.descent() + paint.ascent()) / 2f
            val save = canvas.save()
            canvas.clipRect(cell)
            canvas.drawText(candidates[i], cell.centerX(), y, paint)
            if (i == hardwareCandidate) canvas.drawRect(cell.left + hwInset, cell.bottom - hwBarH, cell.right - hwInset, cell.bottom, paint)
            canvas.restoreToCount(save)
            if (i > 0) canvas.drawRect(cell.left, h * 0.25f, cell.left + sepW, h * 0.75f, separatorPaint)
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

    private fun drawChip(canvas: Canvas, cell: RectF, shown: String) {
        keyPressedPaint.color = colorScheme.keyNormal
        canvas.drawRoundRect(cell, cell.height() / 2f, cell.height() / 2f, keyPressedPaint)
        tmpChipIconRect.set(cell.left, cell.top, cell.left + cell.height() * 1.2f, cell.bottom)
        drawIcon(canvas, tmpChipIconRect, R.drawable.ic_kb_clipboard, false, true)
        chipPaint.color = colorScheme.textPrimary
        chipPaint.textSize = cell.height() * 0.5f
        chipPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(shown, tmpChipIconRect.right, cell.centerY() - (chipPaint.descent() + chipPaint.ascent()) / 2f, chipPaint)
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
        val nextShift = shiftState.onTextCommitted()
        if (nextShift != shiftState) {
            shiftState = nextShift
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

    private fun startKeyPress(x: Float, y: Float, pointerId: Int, eventTime: Long) {
        val key = computedKeys.find { it.bounds.contains(x, y) } ?: return
        val stroke = if (swipeTyping && !showingSymbols && activeLayout.role == LayoutRole.LETTERS &&
            activeLayout.input == LayoutInput.LATIN && letter(key) && !touchExplorationEnabled) {
            GestureStroke(x, y, eventTime, key.bounds.width(), swipeSensitivity, longPressDelay)
        } else null
        touchState = TouchState.KeyPressed(
            pressedKey = key,
            activePointerId = pointerId,
            downX = x,
            stroke = stroke,
        )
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

    private fun finishPointerUp(x: Float, y: Float, eventTime: Long) {
        handler.removeCallbacks(repeatDelete)
        handler.removeCallbacks(repeatArrow)
        handler.removeCallbacks(longPress)
        preview.dismiss()
        val state = touchState
        touchState = TouchState.Idle
        when (state) {
            TouchState.Idle -> {}
            is TouchState.CursorSliding -> {
                listener?.onCursorMoveEnd()
            }
            is TouchState.DeleteSwiping -> {
                listener?.onDeleteSwipeEnd(true)
            }
            is TouchState.LongPressPopup -> {
                val choice = popup.items.getOrNull(popup.selected)
                popup.dismiss()
                choice?.let(::typeAlternate)
            }
            is TouchState.KeyPressed -> {
                val gesture = state.stroke
                if (gesture?.cancelled == true) {
                    invalidate()
                    return
                }
                if (gesture != null && !state.longPressConsumed && gesture.add(x, y, eventTime)) {
                    if (x in 0f..width.toFloat() && y in stripHeight..height.toFloat()) finishGesture(gesture)
                    invalidate()
                    return
                }
                if (gesture?.cancelled == true) {
                    invalidate()
                    return
                }
                val key = state.pressedKey
                if (key.key.action == KeyAction.DELETE) {
                    if (gestureDelete && state.deleteRepeats == 0) activateKey(key)
                } else if (!state.longPressConsumed && !activatesOnDown(key) && key.bounds.contains(x, y)) {
                    activateKey(biasedKey(key, x, state.downX))
                }
            }
        }
        invalidate()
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
                startKeyPress(event.x, event.y, event.getPointerId(0), event.eventTime)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val newX = event.getX(idx)
                val newY = event.getY(idx)
                if (newY < stripHeight) return true
                val newPointerId = event.getPointerId(idx)
                when (val state = touchState) {
                    TouchState.Idle -> startKeyPress(newX, newY, newPointerId, event.eventTime)
                    is TouchState.KeyPressed -> {
                        if (state.stroke?.active == true) return true
                        // Fast two-finger rollover: commit the first key cleanly before pressing the second.
                        handler.removeCallbacks(repeatDelete)
                        handler.removeCallbacks(repeatArrow)
                        handler.removeCallbacks(longPress)
                        preview.dismiss()
                        val prevKey = state.pressedKey
                        touchState = TouchState.Idle
                        if (prevKey.key.action == KeyAction.DELETE) {
                            if (gestureDelete && state.deleteRepeats == 0) activateKey(prevKey)
                        } else if (!state.longPressConsumed && !activatesOnDown(prevKey)) {
                            activateKey(biasedKey(prevKey, state.downX, state.downX))
                        }
                        startKeyPress(newX, newY, newPointerId, event.eventTime)
                    }
                    // Do not disrupt active popup, cursor slide, or delete swipe with an accidental palm/second finger.
                    is TouchState.LongPressPopup, is TouchState.DeleteSwiping, is TouchState.CursorSliding -> {}
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val state = touchState
                if (state === TouchState.Idle) return true
                val idx = event.findPointerIndex(state.activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                when (state) {
                    TouchState.Idle -> {}
                    is TouchState.LongPressPopup -> {
                        popup.select(x, y, state.pressedKey.bounds.bottom + state.pressedKey.bounds.height())
                    }
                    is TouchState.DeleteSwiping -> trackDeleteSwipe(x)
                    is TouchState.CursorSliding -> trackCursorSlide(x)
                    is TouchState.KeyPressed -> {
                        val gesture = state.stroke
                        if (gesture != null && !state.longPressConsumed && !popup.isShowing) {
                            for (i in 0 until event.historySize) {
                                gesture.add(event.getHistoricalX(idx, i), event.getHistoricalY(idx, i), event.getHistoricalEventTime(i))
                            }
                            if (gesture.add(x, y, event.eventTime)) {
                                handler.removeCallbacks(longPress)
                                preview.dismiss()
                                invalidate()
                                return true
                            }
                        }
                        if (state.pressedKey.key.action == KeyAction.DELETE && gestureDelete && state.deleteRepeats == 0) {
                            trackDeleteSwipe(x)
                        } else if (state.pressedKey.key.action == KeyAction.SPACE && spaceCursor && !state.longPressConsumed) {
                            trackCursorSlide(x)
                        }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                if (event.getPointerId(idx) == touchState.activePointerId) {
                    finishPointerUp(event.getX(idx), event.getY(idx), event.eventTime)
                }
            }
            MotionEvent.ACTION_UP -> {
                val idx = event.actionIndex
                if (event.getPointerId(idx) == touchState.activePointerId) {
                    finishPointerUp(event.getX(idx), event.getY(idx), event.eventTime)
                } else {
                    cancelPress()
                    invalidate()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelPress()
                invalidate()
            }
        }
        return true
    }

    private fun handleModifier(key: ComputedKey) {
        when (key.key.action) {
            KeyAction.SHIFT -> {
                shiftState = shiftState.onShiftTap()
                if (isAttachedToWindow) {
                    val announcement = when (shiftState) {
                        ShiftState.CAPS_LOCKED -> context.getString(R.string.key_caps_lock_on)
                        ShiftState.MANUAL_SHIFTED, ShiftState.AUTO_SHIFTED -> context.getString(R.string.key_shift_on)
                        ShiftState.OFF -> ANNOUNCEMENT_SHIFT_OFF
                    }
                    announceForAccessibility(announcement)
                }
            }
            KeyAction.PAGE -> {
                clearVirtualFocus()
                layerState = layerState.withPage(key.key.target)
            }
            KeyAction.SYMBOLS -> {
                clearVirtualFocus()
                layerState = layerState.toggleSymbols()
                if (isAttachedToWindow) {
                    announceForAccessibility(context.getString(if (showingSymbols) R.string.key_symbols else R.string.key_letters))
                }
            }
            else -> {}
        }
        updateLayout()
    }

    /** Only taps just inside a left/right letter edge can be reassigned. Holds and drag gestures cannot. */
    private fun biasedKey(primary: ComputedKey, x: Float, downX: Float): ComputedKey {
        fun letter(key: ComputedKey) = key.key.takeIf { it.action == null }
            ?.outputFor(shiftState.isShifted)?.singleOrNull()?.takeIf { it in 'a'..'z' || it in 'A'..'Z' }
        val base = letter(primary) ?: return primary
        val rect = primary.bounds
        val left = x < rect.centerX()
        val distance = if (left) x - rect.left else rect.right - x
        if (distance > rect.width() * 0.12f || abs(downX - x) > rect.width() * 0.12f) return primary
        val maxGap = dp(3f)
        val next = computedKeys.firstOrNull {
            it !== primary && it.bounds.top == rect.top && it.bounds.bottom == rect.bottom &&
                (if (left) rect.left - it.bounds.right else it.bounds.left - rect.right) in 0f..maxGap
        } ?: return primary
        val alt = letter(next) ?: return primary
        return if (listener?.preferAdjacentLetter(base, alt) == true) next else primary
    }

    private fun activateKey(key: ComputedKey) {
        val l = listener ?: return
        when (key.key.action) {
            null -> {
                val text = key.key.outputFor(shiftState.isShifted) ?: return
                l.onText(text, key.key.afterConsonant)
                val nextShift = shiftState.onTextCommitted()
                if (nextShift != shiftState) {
                    shiftState = nextShift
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
        val (key, pointerId, downX, previousWords) = when (val state = touchState) {
            is TouchState.KeyPressed -> Quad(state.pressedKey, state.activePointerId, state.downX, -1)
            is TouchState.DeleteSwiping -> Quad(state.pressedKey, state.activePointerId, state.downX, state.words)
            else -> return
        }
        val distance = downX - x
        if (previousWords < 0 && distance < swipeThreshold) return
        if (previousWords < 0) handler.removeCallbacks(repeatDelete)
        val words = if (distance < swipeThreshold) 0 else ((distance - swipeThreshold) / swipeWordStep).toInt() + 1
        if (words != previousWords) {
            touchState = TouchState.DeleteSwiping(key, pointerId, downX, words)
            keyFeedback()
            listener?.onDeleteSwipe(words)
        }
    }

    private fun trackCursorSlide(x: Float) {
        val (key, pointerId, downX, previousSteps) = when (val state = touchState) {
            is TouchState.KeyPressed -> Quad(state.pressedKey, state.activePointerId, state.downX, null as Int?)
            is TouchState.CursorSliding -> Quad(state.pressedKey, state.activePointerId, state.downX, state.steps)
            else -> return
        }
        val distance = x - downX
        if (previousSteps == null) {
            if (abs(distance) < swipeThreshold) return
            handler.removeCallbacks(longPress)
        }
        val travel = (abs(distance) - swipeThreshold).coerceAtLeast(0f)
        val steps = (sign(distance) * travel / cursorStep).toInt()
        val delta = steps - (previousSteps ?: 0)
        touchState = TouchState.CursorSliding(key, pointerId, downX, steps)
        if (delta != 0) {
            keyFeedback()
            listener?.onCursorMove(delta)
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun cancelPress() {
        when (touchState) {
            is TouchState.CursorSliding -> listener?.onCursorMoveEnd()
            is TouchState.DeleteSwiping -> listener?.onDeleteSwipeEnd(false)
            else -> {}
        }
        handler.removeCallbacks(repeatDelete)
        handler.removeCallbacks(repeatArrow)
        handler.removeCallbacks(longPress)
        popup.dismiss()
        preview.dismiss()
        touchState = TouchState.Idle
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        touchExplorationEnabled = accessibilityManager?.isTouchExplorationEnabled == true
        accessibilityManager?.addTouchExplorationStateChangeListener(touchExplorationListener)
    }

    override fun onDetachedFromWindow() {
        accessibilityManager?.removeTouchExplorationStateChangeListener(touchExplorationListener)
        cancelPress()
        super.onDetachedFromWindow()
    }

    private fun showInputMethodPicker() {
        if (!isAttachedToWindow || windowToken == null) return
        val textColor = colorScheme.textPrimary
        val padOuter = dp(12f).toInt()
        val padItem = dp(8f).toInt()
        val popupView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroller = ScrollView(context).apply {
            setPadding(padOuter, padOuter, padOuter, padOuter)
            background = GradientDrawable().apply {
                setColor(colorScheme.keyNormal)
                cornerRadius = dp(10f)
            }
            addView(popupView)
        }
        // Not focusable: a focused popup takes the editor's IME target and Android hides the keyboard under it.
        val popup = PopupWindow(scroller, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, false)
        popup.isOutsideTouchable = true
        popup.elevation = dp(6f)

        fun item(text: String, onClick: () -> Unit) = TextView(context).apply {
            this.text = text
            textSize = 16f
            textDirection = TEXT_DIRECTION_LOCALE
            setPadding(padItem, padItem, padItem, padItem)
            setTextColor(textColor)
            setOnClickListener { onClick(); runCatching { popup.dismiss() } }
        }

        for (im in inputMethods) {
            val mark = if (im.id == currentInputMethodId) "✓  " else "     "
            popupView.addView(item(mark + im.name) { listener?.onInputMethodSelected(im.id) })
        }
        popupView.addView(View(context).apply {
            val divH = dp(1f).toInt().coerceAtLeast(1)
            val divM = dp(6f).toInt()
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, divH).apply { setMargins(0, divM, 0, divM) }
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
        val available = rootView.height
        scroller.measure(
            MeasureSpec.makeMeasureSpec(rootView.width, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        if (available > 0 && scroller.measuredHeight > available) popup.height = available
        runCatching { popup.showAtLocation(this, Gravity.CENTER, 0, 0) }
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
        private const val ANNOUNCEMENT_SHIFT_OFF = "Shift off"
        private const val ANNOUNCEMENT_INCOGNITO_OFF = "Incognito mode off"
    }
}
