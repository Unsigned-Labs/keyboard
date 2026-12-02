package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import `in`.unsigned.keyboard.theme.KeyboardColorScheme

/** Shared look of the panels that replace the keys: the keyboard's own colours, flat buttons. */
internal class PanelUi(val context: Context, val colors: KeyboardColorScheme) {
    private val density = context.resources.displayMetrics.density
    fun dp(value: Float) = (value * density).toInt()

    fun icon(icon: Int, description: String, onClick: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        contentDescription = description
        imageTintList = ColorStateList.valueOf(colors.textPrimary)
        background = pressable(0)
        setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onClick()
        }
    }

    fun text(label: String, sizeSp: Float = 15f, onClick: (() -> Unit)? = null) = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(colors.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
        if (onClick != null) {
            background = pressable(0)
            isClickable = true
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }
    }

    /** A rounded key-coloured background that darkens while pressed. */
    fun pressable(radiusDp: Int, normal: Int = 0x00000000, pressed: Int = colors.keyFunctionalPressed) =
        android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(pressed, radiusDp))
            addState(intArrayOf(android.R.attr.state_selected), rounded(colors.keyFunctional, radiusDp))
            addState(intArrayOf(), rounded(normal, radiusDp))
        }

    fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp.toFloat()).toFloat()
    }

    /**
     * Shows [content] above [anchor] inside [host], over a scrim that closes it on any outside tap.
     * Kept in the keyboard window (not a PopupWindow) so touch and accessibility reach it like the panel.
     */
    fun overlay(host: android.widget.FrameLayout, anchor: View, content: View): () -> Unit {
        val scrim = View(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val dismiss = {
            host.removeView(scrim)
            host.removeView(content)
        }
        scrim.setOnClickListener { dismiss() }
        host.addView(scrim, android.widget.FrameLayout.LayoutParams(-1, -1))
        content.measure(View.MeasureSpec.makeMeasureSpec(host.width, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        val hostAt = IntArray(2).also(host::getLocationInWindow)
        val anchorAt = IntArray(2).also(anchor::getLocationInWindow)
        val left = (anchorAt[0] - hostAt[0]).coerceAtMost(host.width - content.measuredWidth).coerceAtLeast(0)
        val above = anchorAt[1] - hostAt[1] - content.measuredHeight
        val top = if (above >= 0) above else anchorAt[1] - hostAt[1] + anchor.height
        host.addView(content, android.widget.FrameLayout.LayoutParams(-2, -2).apply {
            leftMargin = left
            topMargin = top
        })
        return dismiss
    }

    /** Backspace that repeats while held, like the keyboard's own. */
    @SuppressLint("ClickableViewAccessibility")
    fun repeating(view: View, action: () -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        val repeat = object : Runnable {
            override fun run() {
                action()
                handler.postDelayed(this, 60)
            }
        }
        view.setOnClickListener(null)
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    action()
                    handler.postDelayed(repeat, 400)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    handler.removeCallbacks(repeat)
                }
            }
            true
        }
        // Accessibility services click instead of touching.
        view.setAccessibilityDelegate(object : View.AccessibilityDelegate() {
            override fun performAccessibilityAction(host: View, actionId: Int, args: android.os.Bundle?): Boolean {
                if (actionId == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) {
                    action()
                    return true
                }
                return super.performAccessibilityAction(host, actionId, args)
            }

            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isClickable = true
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            }
        })
    }
}
