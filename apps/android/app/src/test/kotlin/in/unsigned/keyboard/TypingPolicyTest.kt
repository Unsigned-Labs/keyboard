package `in`.unsigned.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.*
import org.junit.Test

class TypingPolicyTest {
    @Test fun manualIncognitoDoesNotNeedEditorFlags() {
        assertTrue(isIncognito(true, false))
        assertFalse(isIncognito(false, false))
    }

    @Test fun passwordsAndNoLearningForceIncognito() {
        val passwords = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        )
        passwords.forEach { assertTrue(editorRequiresIncognito(it, 0)) }
        assertTrue(editorRequiresIncognito(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        assertFalse(editorRequiresIncognito(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, 0))
    }

    @Test fun respectsEditorNoSuggestionsWithoutCallingItIncognito() {
        val inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertFalse(editorRequiresIncognito(inputType, 0))
        assertFalse(editorAllowsSuggestions(inputType))
        assertTrue(editorAllowsSuggestions(InputType.TYPE_CLASS_TEXT))
    }

    @Test fun capsModeFollowsTheEditorButNeverCredentialsOrAddresses() {
        val text = InputType.TYPE_CLASS_TEXT
        assertEquals(0, editorCapsMode(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertEquals(3, editorCapsMode(text or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertEquals(2, editorCapsMode(text or InputType.TYPE_TEXT_FLAG_CAP_WORDS))
        assertEquals(1, editorCapsMode(text or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS))
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        )) assertEquals(0, editorCapsMode(text or variation or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertEquals(0, editorCapsMode(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertTrue(styleUsesAutoCaps(latinLayout = true, transliterates = false))
        assertFalse(styleUsesAutoCaps(latinLayout = true, transliterates = true))
        assertFalse(styleUsesAutoCaps(latinLayout = false, transliterates = false))
        assertTrue(endsWord(" ") && endsWord(".") && !endsWord("a") && !endsWord("'"))
    }

    @Test fun apostropheIsInternalOnlyWhenTransliterationSupportsIt() {
        assertTrue(acceptsTransliteration("'", "abc'", hasComposition = true))
        assertFalse(acceptsTransliteration("'", "abc'", hasComposition = false))
        assertFalse(acceptsTransliteration("'", "abc", hasComposition = true))
        assertTrue(acceptsTransliteration("a'b", "abc'", hasComposition = false))
        assertFalse(acceptsTransliteration("'ab", "abc'", hasComposition = false))
    }
}
