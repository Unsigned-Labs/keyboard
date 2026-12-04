package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.voice.VoiceInput
import kotlin.math.sin

/** Replaces the keys while voice typing: what is happening, a live waveform level meter, Stop and Cancel. */
@SuppressLint("ViewConstructor")
internal class VoicePanel(context: Context, private val ui: PanelUi, private val listener: Listener) : LinearLayout(context) {
    interface Listener {
        fun onVoiceStop()
        fun onVoiceCancel()
        fun onVoiceAction(action: VoiceInput.Action)
        fun onPanelClose()
    }

    private val title = ui.text("", 20f).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
    private val detail = ui.text("", 13f)
    private val meter = VoiceLevelView(context, ui.colors.keyAction, ui.colors.keyNormal).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val buttons = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
    private var state: VoiceInput.State = VoiceInput.State.Idle
    private var label = ""

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(ui.colors.keyboardBackground)
        addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(detail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(meter, LayoutParams(ui.dp(196f), ui.dp(32f)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, ui.dp(10f), 0, ui.dp(14f)) })
        addView(buttons, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** [description]: model and language, shown under the status. */
    fun show(state: VoiceInput.State, description: String = label) {
        val changed = state::class != this.state::class || description != label
        this.state = state
        label = description
        when (state) {
            is VoiceInput.State.Listening -> {
                title.setText(if (state.heardSpeech) R.string.voice_listening else R.string.voice_speak_now)
                detail.text = context.getString(R.string.voice_on_device, description)
                meter.visibility = VISIBLE
                meter.setLevel(state.level, state.heardSpeech)
                if (changed) setButtons(listOf(context.getString(android.R.string.cancel) to { listener.onVoiceCancel() }, context.getString(R.string.voice_stop) to { listener.onVoiceStop() }))
            }
            VoiceInput.State.Transcribing -> {
                title.setText(R.string.voice_transcribing)
                detail.text = context.getString(R.string.voice_on_device, description)
                meter.setActive(false)
                meter.visibility = INVISIBLE
                if (changed) setButtons(listOf(context.getString(android.R.string.cancel) to { listener.onVoiceCancel() }))
            }
            is VoiceInput.State.Failed -> {
                title.setText(R.string.toolbar_voice)
                detail.text = state.message
                meter.setActive(false)
                meter.visibility = INVISIBLE
                val actions = mutableListOf<Pair<String, () -> Unit>>(context.getString(R.string.panel_letters) to { listener.onPanelClose() })
                when (state.action) {
                    VoiceInput.Action.PERMISSION -> actions += context.getString(R.string.voice_allow_microphone) to { listener.onVoiceAction(state.action) }
                    VoiceInput.Action.SETTINGS -> actions += context.getString(R.string.toolbar_voice) to { listener.onVoiceAction(state.action) }
                    VoiceInput.Action.NONE -> {}
                }
                setButtons(actions)
            }
            VoiceInput.State.Idle -> {
                meter.setActive(false)
            }
        }
        if (changed) announceForAccessibility(title.text.toString() + ". " + detail.text)
    }

    private fun setButtons(actions: List<Pair<String, () -> Unit>>) {
        buttons.removeAllViews()
        for ((text, action) in actions) {
            buttons.addView(ui.text(text, 16f) { action() }.apply {
                background = ui.pressable(10, ui.colors.keyFunctional)
                minWidth = ui.dp(112f)
            }, LayoutParams(LayoutParams.WRAP_CONTENT, ui.dp(48f)).apply { setMargins(ui.dp(8f), 0, ui.dp(8f), 0) })
        }
    }

    /**
     * Lightweight canvas-drawn multi-bar audio level indicator. Updates via [invalidate] only
     * (zero [requestLayout] passes per audio frame) with smooth interpolation.
     */
    @SuppressLint("ViewConstructor")
    private class VoiceLevelView(
        context: Context,
        activeColor: Int,
        idleColor: Int,
    ) : View(context) {
        private val barCount = 9
        private val weights = floatArrayOf(0.32f, 0.52f, 0.74f, 0.92f, 1.0f, 0.92f, 0.74f, 0.52f, 0.32f)
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val barRect = RectF()
        private val activeCol = activeColor
        private val idleCol = idleColor
        private var targetLevel = 0f
        private var smoothedLevel = 0f
        private var heardSpeech = false
        private var active = false

        fun setLevel(rmsLevel: Float, speech: Boolean) {
            targetLevel = (rmsLevel * 8f).coerceIn(0f, 1f)
            heardSpeech = speech
            active = true
            smoothedLevel = smoothedLevel * 0.55f + targetLevel * 0.45f
            invalidate()
        }

        fun setActive(running: Boolean) {
            active = running
            if (!running) {
                targetLevel = 0f
                smoothedLevel = 0f
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val slotW = w / barCount
            val barW = slotW * 0.42f
            val radius = barW / 2f
            val minBarH = barW
            val maxBarH = h * 0.92f
            val phase = (SystemClock.uptimeMillis() % 1800L) / 1800f * (Math.PI * 2.0)
            barPaint.color = if (heardSpeech || smoothedLevel > 0.08f) activeCol else idleCol
            for (i in 0 until barCount) {
                val wave = 0.5f + 0.5f * sin(phase + i * 0.65).toFloat()
                val amplitude = if (active) {
                    (0.14f + smoothedLevel * 0.86f) * weights[i] * (0.72f + 0.28f * wave)
                } else 0.1f
                val barH = (minBarH + (maxBarH - minBarH) * amplitude.coerceIn(0f, 1f)).coerceAtMost(maxBarH)
                val cx = slotW * (i + 0.5f)
                val cy = h / 2f
                barRect.set(cx - barW / 2f, cy - barH / 2f, cx + barW / 2f, cy + barH / 2f)
                canvas.drawRoundRect(barRect, radius, radius, barPaint)
            }
        }
    }
}
