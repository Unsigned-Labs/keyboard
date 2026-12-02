package `in`.unsigned.keyboard

/** Android key-map output, not scan codes or a second transliterator. */
internal data class HardwareStroke(val key: Int, val unicode: Int, val modifiers: Int,
    val down: Boolean, val device: Int, val downTime: Long, val keyboard: Boolean)

internal sealed class HardwareAction {
    data object Pass : HardwareAction()
    data object Consumed : HardwareAction()
    data object Space : HardwareAction()
    data object Delete : HardwareAction()
    data object ChooseCandidate : HardwareAction()
    data class NextCandidate(val delta: Int) : HardwareAction()
    data object Language : HardwareAction()
    data object Emoji : HardwareAction()
    data class Text(val text: String) : HardwareAction()
}

/** Own only key-ups whose matching down we consumed (even if focus changed meanwhile). */
internal class HardwareKeyboard {
    private data class Press(val device: Int, val key: Int, val time: Long)
    private val held = mutableSetOf<Press>()
    private var dead = false

    fun resetSession() { dead = false }

    fun route(event: HardwareStroke, enabled: Boolean, candidateCount: Int, composing: Boolean): HardwareAction {
        val press = Press(event.device, event.key, event.downTime)
        if (!event.down) return if (held.remove(press)) HardwareAction.Consumed else HardwareAction.Pass
        if (!enabled || !event.keyboard) return HardwareAction.Pass
        // KeyCharacterMap.COMBINING_ACCENT. Let the editor's standard dead-key handler own both keys.
        if (event.unicode < 0) { dead = true; return HardwareAction.Pass }
        if (event.unicode > 0 && dead) { dead = false; return HardwareAction.Pass }
        // Include directional modifier bits: callers need not have normalized the aggregate bits.
        if (event.modifiers and (android.view.KeyEvent.META_CTRL_MASK or android.view.KeyEvent.META_ALT_MASK or
                android.view.KeyEvent.META_META_MASK or android.view.KeyEvent.META_SYM_ON or android.view.KeyEvent.META_FUNCTION_ON) != 0) return HardwareAction.Pass
        val action = when (event.key) {
            android.view.KeyEvent.KEYCODE_DEL -> if (event.modifiers == 0) HardwareAction.Delete else HardwareAction.Pass
            android.view.KeyEvent.KEYCODE_SPACE -> when {
                event.modifiers and android.view.KeyEvent.META_SHIFT_MASK != 0 -> HardwareAction.Language
                event.modifiers == 0 -> HardwareAction.Space
                else -> HardwareAction.Pass
            }
            android.view.KeyEvent.KEYCODE_LANGUAGE_SWITCH -> HardwareAction.Language
            android.view.KeyEvent.KEYCODE_PICTSYMBOLS -> HardwareAction.Emoji
            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> if (composing && candidateCount > 0 && event.modifiers == 0) HardwareAction.NextCandidate(1) else HardwareAction.Pass
            android.view.KeyEvent.KEYCODE_DPAD_UP -> if (composing && candidateCount > 0 && event.modifiers == 0) HardwareAction.NextCandidate(-1) else HardwareAction.Pass
            android.view.KeyEvent.KEYCODE_ENTER -> if (composing && candidateCount > 0 && event.modifiers == 0) HardwareAction.ChooseCandidate else HardwareAction.Pass
            else -> if (event.unicode < 32 || event.unicode == 127 || event.unicode in 0xd800..0xdfff || event.unicode > 0x10ffff)
                HardwareAction.Pass else HardwareAction.Text(String(Character.toChars(event.unicode)))
        }
        if (action == HardwareAction.Pass) return action
        if (held.size >= 128 && press !in held) return HardwareAction.Pass
        held.add(press)
        return action
    }
}
