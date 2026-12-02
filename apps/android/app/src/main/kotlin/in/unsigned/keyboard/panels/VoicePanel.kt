package `in`.unsigned.keyboard.panels

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.voice.VoiceInput

/** Replaces the keys while voice typing: what is happening, a level bar, Stop and Cancel. */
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
    private val level = View(context).apply { background = ui.rounded(ui.colors.textPrimary, 3) }
    private val meter = FrameLayout(context).apply {
        background = ui.rounded(ui.colors.keyNormal, 3)
        addView(level, FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT))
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
        addView(meter, LayoutParams(ui.dp(200f), ui.dp(6f)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, ui.dp(12f), 0, ui.dp(16f)) })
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
                val width = (ui.dp(200f) * (state.level * 8f).coerceIn(0.02f, 1f)).toInt()
                level.layoutParams = level.layoutParams.apply { this.width = width }
                meter.visibility = VISIBLE
                if (changed) setButtons(listOf(context.getString(android.R.string.cancel) to { listener.onVoiceCancel() }, context.getString(R.string.voice_stop) to { listener.onVoiceStop() }))
            }
            VoiceInput.State.Transcribing -> {
                title.setText(R.string.voice_transcribing)
                detail.text = context.getString(R.string.voice_on_device, description)
                meter.visibility = INVISIBLE
                if (changed) setButtons(listOf(context.getString(android.R.string.cancel) to { listener.onVoiceCancel() }))
            }
            is VoiceInput.State.Failed -> {
                title.setText(R.string.toolbar_voice)
                detail.text = state.message
                meter.visibility = INVISIBLE
                val actions = mutableListOf<Pair<String, () -> Unit>>(context.getString(R.string.panel_letters) to { listener.onPanelClose() })
                when (state.action) {
                    VoiceInput.Action.PERMISSION -> actions += context.getString(R.string.voice_allow_microphone) to { listener.onVoiceAction(state.action) }
                    VoiceInput.Action.SETTINGS -> actions += context.getString(R.string.toolbar_voice) to { listener.onVoiceAction(state.action) }
                    VoiceInput.Action.NONE -> {}
                }
                setButtons(actions)
            }
            VoiceInput.State.Idle -> {}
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
}
