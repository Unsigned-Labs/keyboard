package `in`.unsigned.keyboard.layout

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.R

/** Measures the real child viewport, so drawing, touch and accessibility share coordinates. */
@SuppressLint("ClickableViewAccessibility")
class KeyboardModeFrame(context: Context, content: View) : FrameLayout(context) {
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val controls = LinearLayout(context)
    private var frame = KeyboardFrame(0, 0, 1, 1)
    val mode get() = KeyboardMode.saved(prefs.getString("keyboard_mode", null))
    private val density get() = resources.displayMetrics.density

    init {
        fun control(label: Int, visible: String, action: () -> Unit): TextView = TextView(context).apply {
            text = visible
            contentDescription = context.getString(label)
            gravity = android.view.Gravity.CENTER
            textSize = 18f
            val colors = checkNotNull(`in`.unsigned.keyboard.packs.PackRepository.colorScheme(`in`.unsigned.keyboard.theme.AppTheme.isDark(context)))
            setTextColor(colors.textPrimary)
            setBackgroundColor(colors.keyboardBackground)
            isFocusable = true
            setOnClickListener { action() }
            controls.addView(this, LinearLayout.LayoutParams(0, (48 * density).toInt(), 1f))
        }
        control(R.string.mode_move_left, "←") { move(-10, 0) }
        control(R.string.mode_move_up, "↑") { move(0, -10) }
        val drag = control(R.string.mode_move, "✥") {}
        control(R.string.mode_move_down, "↓") { move(0, 10) }
        control(R.string.mode_move_right, "→") { move(10, 0) }
        control(R.string.mode_smaller, "−") { resize(-5) }
        control(R.string.mode_larger, "+") { resize(5) }
        var startX = 0f; var startY = 0f; var savedX = 50; var savedY = 100
        drag.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX; startY = event.rawY
                    savedX = prefs.getInt("floating_x", 50); savedY = prefs.getInt("floating_y", 100)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = width - frame.width; val dy = height - frame.height
                    savePosition(savedX + if (dx > 0) ((event.rawX - startX) * 100 / dx).toInt() else 0,
                        savedY + if (dy > 0) ((event.rawY - startY) * 100 / dy).toInt() else 0)
                    true
                }
                MotionEvent.ACTION_UP -> { drag.performClick(); true }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        body.addView(controls)
        body.addView(content, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(body)
    }

    private fun savePosition(x: Int, y: Int) {
        prefs.edit().putInt("floating_x", x.coerceIn(0, 100)).putInt("floating_y", y.coerceIn(0, 100)).apply()
        requestLayout()
    }
    private fun move(dx: Int, dy: Int) = savePosition(prefs.getInt("floating_x", 50) + dx, prefs.getInt("floating_y", 100) + dy)
    private fun resize(delta: Int) {
        prefs.edit().putInt("floating_width", (prefs.getInt("floating_width", 70) + delta).coerceIn(50, 100)).apply()
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        controls.visibility = if (mode == KeyboardMode.FLOATING) View.VISIBLE else View.GONE
        val area = (resources.displayMetrics.heightPixels * .65f).toInt()
        val initial = KeyboardGeometry.frame(w, area, mode, area, prefs.getInt("floating_width", 70))
        body.measure(MeasureSpec.makeMeasureSpec(initial.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(area, MeasureSpec.AT_MOST))
        val h = if (mode == KeyboardMode.FLOATING) area else body.measuredHeight
        frame = KeyboardGeometry.frame(w, h, mode, body.measuredHeight, prefs.getInt("floating_width", 70), prefs.getInt("floating_x", 50), prefs.getInt("floating_y", 100))
        body.measure(MeasureSpec.makeMeasureSpec(frame.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(frame.height, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        body.layout(frame.left, frame.top, frame.left + frame.width, frame.top + frame.height)
    }

    fun touchBounds(): android.graphics.Rect {
        val location = IntArray(2); body.getLocationInWindow(location)
        return android.graphics.Rect(location[0], location[1], location[0] + body.width, location[1] + body.height)
    }
}
