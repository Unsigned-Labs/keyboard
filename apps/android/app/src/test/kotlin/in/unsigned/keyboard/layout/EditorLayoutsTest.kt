package `in`.unsigned.keyboard.layout

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorLayoutsTest {
    private fun bottom(variation: Int): List<Key> =
        checkNotNull(EditorLayouts.forInputType(InputType.TYPE_CLASS_TEXT or variation))
            .pages.first().rows.last().keys

    @Test fun domainShortcutAndAlternativesAreAvailableInEmailAndUrl() {
        for ((variation, shortcut) in listOf(
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS to "@",
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS to "@",
            InputType.TYPE_TEXT_VARIATION_URI to "/"
        )) {
            val keys = bottom(variation)
            val domain = keys.singleOrNull { it.output == ".com" }
            assertEquals("Missing .com key for variation $variation", ".com", domain?.outputFor(false))
            assertEquals(".com", domain?.outputFor(true))
            assertEquals(listOf(".org", ".net", ".edu", ".gov"), domain?.longPress)
            assertTrue(keys.any { it.output == shortcut })
            assertTrue(keys.any { it.output == "." })
            assertTrue(keys.any { it.action == KeyAction.SPACE })
        }
    }

    @Test fun normalAndPasswordFieldsDoNotGetDomainShortcut() {
        assertNull(EditorLayouts.forInputType(InputType.TYPE_CLASS_TEXT))
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            val keys = bottom(variation)
            assertFalse(keys.any { it.output == ".com" })
            assertTrue(keys.any { it.output == "," })
        }
    }
}
