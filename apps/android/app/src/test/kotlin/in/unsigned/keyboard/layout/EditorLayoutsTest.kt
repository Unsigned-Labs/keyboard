package `in`.unsigned.keyboard.layout

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which layout pack an editor gets; the layouts themselves are pinned in core/tests/parity.rs. */
class EditorLayoutsTest {
    private fun role(type: Int) = EditorLayouts.roleForInputType(type)

    @Test fun emailAndUrlFieldsGetTheirDomainKeyboards() {
        assertEquals(LayoutRole.EMAIL, role(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertEquals(LayoutRole.EMAIL, role(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS))
        assertEquals(LayoutRole.URL, role(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI))
    }

    @Test fun passwordFieldsGetThePasswordKeyboardAndPlainTextGetsNone() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            assertEquals(LayoutRole.PASSWORD, role(InputType.TYPE_CLASS_TEXT or variation))
        }
        assertNull(role(InputType.TYPE_CLASS_TEXT))
    }

    @Test fun numberFieldsGetThePadForTheirFlags() {
        val number = InputType.TYPE_CLASS_NUMBER
        assertEquals(LayoutRole.NUMERIC, role(number))
        assertEquals(LayoutRole.NUMERIC_SIGNED, role(number or InputType.TYPE_NUMBER_FLAG_SIGNED))
        assertEquals(LayoutRole.DECIMAL, role(number or InputType.TYPE_NUMBER_FLAG_DECIMAL))
        assertEquals(LayoutRole.DECIMAL_SIGNED, role(number or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL))
        assertEquals(LayoutRole.NUMERIC, role(number or InputType.TYPE_NUMBER_VARIATION_PASSWORD or InputType.TYPE_NUMBER_FLAG_DECIMAL))
        assertEquals(LayoutRole.TEL, role(InputType.TYPE_CLASS_PHONE))
    }
}
