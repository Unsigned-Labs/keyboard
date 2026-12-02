package `in`.unsigned.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import `in`.unsigned.keyboard.layout.EditorLayouts
import `in`.unsigned.keyboard.layout.KeyAction
import org.junit.Assert.*
import org.junit.Test

class EditorBehaviorTest {
    // The core parity suite independently checks these pre-refactor projections against real packs.
    private fun layoutFor(type: Int): `in`.unsigned.keyboard.layout.KeyboardLayout? {
        val role = EditorLayouts.roleForInputType(type) ?: return null
        val id = "in.unsigned.layout." + (if (role.isPad) "pad." else "") + role.id.replace('_', '-')
        val fixtures = org.json.JSONObject(java.io.File("../../../core/tests/fixtures/android-layouts.json").readText())
        return `in`.unsigned.keyboard.layout.KeyboardLayout.fromLayoutJson(id, fixtures.getJSONObject(id))
    }
    @Test fun credentialAndAddressVariantsHaveFixedLatinLayouts() {
        val layouts = listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD to ",",
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD to ",",
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD to ",",
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS to "@",
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS to "@",
            InputType.TYPE_TEXT_VARIATION_URI to "/"
        )
        for ((variation, shortcut) in layouts) {
            val keys = layoutFor(InputType.TYPE_CLASS_TEXT or variation)!!.page(null).rows.flatMap { it.keys }
            assertTrue(keys.any { it.output == "q" })
            assertTrue(keys.any { it.output == shortcut })
            assertTrue(keys.none { it.afterConsonant != null })
        }
        assertNull(layoutFor(InputType.TYPE_CLASS_TEXT))
        assertNull(layoutFor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
    }

    @Test fun numberAndPhoneRowsMatchTheFieldFlags() {
        val digits = "1234567890"
        val number = InputType.TYPE_CLASS_NUMBER
        val cases = listOf(
            number to digits,
            (number or InputType.TYPE_NUMBER_VARIATION_PASSWORD) to digits,
            (number or InputType.TYPE_NUMBER_FLAG_DECIMAL) to "$digits.",
            (number or InputType.TYPE_NUMBER_FLAG_SIGNED) to "$digits-",
            InputType.TYPE_CLASS_PHONE to "$digits*#"
        )
        for ((type, expected) in cases) {
            val keys = layoutFor(type)!!.page(null).rows.flatMap { it.keys }
            assertEquals(expected.map(Char::toString).toSet(), keys.mapNotNull { it.output }.toSet())
            assertEquals(setOf(KeyAction.DELETE, KeyAction.ENTER), keys.mapNotNull { it.action }.toSet())
        }
    }

    @Test fun enterLabelAndActionComeFromTheSamePolicy() {
        assertEquals(EditorKeyAction(EditorInfo.IME_ACTION_SEARCH, R.string.key_search), editorKeyAction(EditorInfo.IME_ACTION_SEARCH))
        assertEquals(EditorKeyAction(EditorInfo.IME_ACTION_NEXT, R.string.key_next), editorKeyAction(EditorInfo.IME_ACTION_NEXT))
        assertEquals(EditorKeyAction(EditorInfo.IME_ACTION_DONE, R.string.key_done), editorKeyAction(EditorInfo.IME_ACTION_DONE))
        assertEquals(EditorKeyAction(42, R.string.key_enter, "Apply"), editorKeyAction(EditorInfo.IME_ACTION_GO, 42, "Apply"))
        assertNull(editorKeyAction(EditorInfo.IME_ACTION_NONE))
        assertNull(editorKeyAction(EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_ENTER_ACTION, 42, "Apply"))
    }
}
