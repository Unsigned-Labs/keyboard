package `in`.unsigned.keyboard

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class HardwareKeyboardTest {
    private fun key(code: Int = KeyEvent.KEYCODE_A, unicode: Int = 'a'.code, modifiers: Int = 0,
                    down: Boolean = true, device: Int = 7, time: Long = 10, keyboard: Boolean = true) =
        HardwareStroke(code, unicode, modifiers, down, device, time, keyboard)

    @Test fun modifiersAndEditorShortcutsAreNeverSwallowed() {
        for (meta in listOf(KeyEvent.META_CTRL_ON, KeyEvent.META_ALT_ON, KeyEvent.META_META_ON,
                            KeyEvent.META_CTRL_LEFT_ON, KeyEvent.META_ALT_RIGHT_ON)) {
            val keys = HardwareKeyboard()
            assertEquals(HardwareAction.Pass, keys.route(key(modifiers = meta), true, 3, true))
            assertEquals(HardwareAction.Pass, keys.route(key(modifiers = meta, down = false), true, 3, true))
        }
    }

    @Test fun literalEditorsAndUnrelatedDevicesAreNotTranslated() {
        assertEquals(HardwareAction.Pass, HardwareKeyboard().route(key(), false, 0, false))
        assertEquals(HardwareAction.Pass, HardwareKeyboard().route(key(keyboard = false), true, 0, false))
    }

    @Test fun repeatProducesTextForEveryDownButOnlyOwnsOneUp() {
        val keys = HardwareKeyboard()
        repeat(3) { assertEquals(HardwareAction.Text("a"), keys.route(key(), true, 0, false)) }
        assertEquals(HardwareAction.Consumed, keys.route(key(down = false), false, 0, false))
    }

    @Test fun deadAccentAndItsFollowingCharacterStayWithEditor() {
        val keys = HardwareKeyboard()
        assertEquals(HardwareAction.Pass, keys.route(key(unicode = Int.MIN_VALUE or 0xb4), true, 0, false))
        assertEquals(HardwareAction.Pass, keys.route(key(unicode = 'e'.code), true, 0, false))
        assertEquals(HardwareAction.Text("a"), keys.route(key(), true, 0, false))
    }

    @Test fun keyUpsAreMatchedByDeviceAndOriginalDownTime() {
        val keys = HardwareKeyboard()
        keys.route(key(), true, 0, false)
        assertEquals(HardwareAction.Pass, keys.route(key(device = 8, down = false), true, 0, false))
        assertEquals(HardwareAction.Pass, keys.route(key(time = 11, down = false), true, 0, false))
        assertEquals(HardwareAction.Consumed, keys.route(key(down = false), true, 0, false))
    }

    @Test fun onlyValidUnicodeTextEntersSharedTypingPath() {
        for (unicode in listOf(0, 9, 10, 0xd800, 0x110000)) {
            assertEquals(HardwareAction.Pass, HardwareKeyboard().route(key(unicode = unicode), true, 0, false))
        }
        for (text in listOf("é", "ভ", "ব", "न", "😀")) {
            assertEquals(HardwareAction.Text(text), HardwareKeyboard().route(key(unicode = text.codePointAt(0)), true, 0, false))
        }
    }

    @Test fun candidateNavigationIsExplicitAndOrdinaryArrowsStillReachEditor() {
        val keys = HardwareKeyboard()
        assertEquals(HardwareAction.NextCandidate(1), keys.route(key(code = KeyEvent.KEYCODE_DPAD_DOWN, unicode = 0), true, 3, true))
        assertEquals(HardwareAction.ChooseCandidate, keys.route(key(code = KeyEvent.KEYCODE_ENTER, unicode = 10), true, 3, true))
        assertEquals(HardwareAction.Pass, keys.route(key(code = KeyEvent.KEYCODE_DPAD_LEFT, unicode = 0), true, 3, true))
        assertEquals(HardwareAction.Pass, keys.route(key(code = KeyEvent.KEYCODE_DPAD_DOWN, unicode = 0), true, 0, false))
        assertEquals(HardwareAction.Pass, keys.route(key(code = KeyEvent.KEYCODE_TAB, unicode = 9), true, 3, true))
    }

    @Test fun editingActionsUseSharedTypingOnlyDuringAnActiveSession() {
        val keys = HardwareKeyboard()
        assertEquals(HardwareAction.Delete, keys.route(key(code = KeyEvent.KEYCODE_DEL, unicode = 0), true, 0, false))
        assertEquals(HardwareAction.Space, keys.route(key(code = KeyEvent.KEYCODE_SPACE, unicode = 32), true, 0, false))
        assertEquals(HardwareAction.Pass, keys.route(key(code = KeyEvent.KEYCODE_ENTER, unicode = 10), true, 0, false))
        assertEquals(HardwareAction.Language, keys.route(key(code = KeyEvent.KEYCODE_LANGUAGE_SWITCH, unicode = 0), true, 0, false))
        assertEquals(HardwareAction.Emoji, keys.route(key(code = KeyEvent.KEYCODE_PICTSYMBOLS, unicode = 0), true, 0, false))
    }

    @Test fun hardwareVisibilityPreferenceIsPortable() {
        val values = mapOf("show_soft_keyboard_hardware" to true)
        assertEquals(values, `in`.unsigned.keyboard.backup.BackupSettings.decode(
            `in`.unsigned.keyboard.backup.BackupSettings.encode(values)))
    }

    @Test fun shiftSpaceCyclesStylesWithoutTakingCtrlOrAltSpace() {
        val keys = HardwareKeyboard()
        assertEquals(HardwareAction.Language, keys.route(key(code = KeyEvent.KEYCODE_SPACE, unicode = 32, modifiers = KeyEvent.META_SHIFT_ON), true, 0, false))
        assertEquals(HardwareAction.Pass, keys.route(key(code = KeyEvent.KEYCODE_SPACE, unicode = 32, modifiers = KeyEvent.META_CTRL_ON), true, 0, false))
        assertEquals(HardwareAction.Pass, keys.route(key(code = KeyEvent.KEYCODE_SPACE, unicode = 32, modifiers = KeyEvent.META_ALT_ON), true, 0, false))
    }

    @Test fun removedOrDisabledSubtypeCannotResurrectAPack() {
        val methods = listOf(`in`.unsigned.keyboard.packs.InputMethodInfo(
            "org.example.input.live", "Example", "EX", "org.example.layout.live", null))
        assertEquals("org.example.input.live", subtypeMethod("org.example.input.live", methods))
        assertNull(subtypeMethod("org.example.input.removed", methods))
        assertNull(subtypeMethod(null, methods))
    }

    @Test fun textIsTranslatedWithoutLosingItsPairedKeyUp() {
        val keys = HardwareKeyboard()
        assertEquals(HardwareAction.Text("a"), keys.route(key(), true, 0, false))
        assertEquals(HardwareAction.Consumed, keys.route(key(down = false), true, 0, false))
        assertEquals(HardwareAction.Pass, keys.route(key(down = false), true, 0, false))
    }
}
