package `in`.unsigned.keyboard.panels

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordStylePolicyTest {
    @Test fun mimeTypeMatchingAcceptsPngAndImageWildcardsOnly() {
        assertTrue(WordStylePolicy.supportsImageMimeType(arrayOf("image/png")))
        assertTrue(WordStylePolicy.supportsImageMimeType(arrayOf("IMAGE/PNG")))
        assertTrue(WordStylePolicy.supportsImageMimeType(arrayOf("image/jpeg", "image/*")))
        assertTrue(WordStylePolicy.supportsImageMimeType(arrayOf("*/*")))
        assertFalse(WordStylePolicy.supportsImageMimeType(null))
        assertFalse(WordStylePolicy.supportsImageMimeType(emptyArray()))
        assertFalse(WordStylePolicy.supportsImageMimeType(arrayOf("text/plain", "image/gif")))
    }

    @Test fun blockedReasonChecksSessionPasswordAndMimeSupport() {
        val textField = InputType.TYPE_CLASS_TEXT
        val passwordField = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val numPassword = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD

        assertNotNull(WordStylePolicy.blockedReason(textField, arrayOf("image/png"), hasSession = false))
        assertNotNull(WordStylePolicy.blockedReason(passwordField, arrayOf("image/png"), hasSession = true))
        assertNotNull(WordStylePolicy.blockedReason(numPassword, arrayOf("image/png"), hasSession = true))
        assertNotNull(WordStylePolicy.blockedReason(textField, emptyArray(), hasSession = true))
        assertNull(WordStylePolicy.blockedReason(textField, arrayOf("image/png"), hasSession = true))
    }

    @Test fun normalizeTextCollapsesWhitespaceAndBoundsLength() {
        assertEquals("নমস্কাৰ অসম", WordStylePolicy.normalizeText("  নমস্কাৰ   অসম \n"))
        assertEquals("", WordStylePolicy.normalizeText("   \t\n "))
        val longText = "a".repeat(WORDSTYLE_MAX_CHARS + 25)
        assertEquals(WORDSTYLE_MAX_CHARS, WordStylePolicy.normalizeText(longText).length)
    }

    @Test fun textSizeScalesDownForLongerTextAndPresetsAreWellFormed() {
        assertTrue(WordStylePolicy.textSizePx(4) > WordStylePolicy.textSizePx(20))
        assertTrue(WordStylePolicy.textSizePx(20) > WordStylePolicy.textSizePx(60))
        val ids = WordStylePreset.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(WordStylePreset.entries.all { it.label.isNotBlank() })
        assertTrue(WordStylePreset.entries.any { it.useThemeColors })
    }
}
