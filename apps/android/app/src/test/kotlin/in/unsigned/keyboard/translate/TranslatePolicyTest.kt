package `in`.unsigned.keyboard.translate

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslatePolicyTest {
    private val text = InputType.TYPE_CLASS_TEXT

    @Test fun password_and_non_text_fields_block_translation() {
        assertEquals("Translation is off in password fields", translateBlockedReason(text or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertEquals("Translation is off in password fields", translateBlockedReason(text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertEquals("Translation is off in password fields", translateBlockedReason(text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertEquals("Translation is off in password fields", translateBlockedReason(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertEquals("Translation is for text fields", translateBlockedReason(InputType.TYPE_CLASS_PHONE))
        assertEquals("This field does not accept typed text", translateBlockedReason(InputType.TYPE_NULL))
    }

    @Test fun ordinary_text_fields_allow_translation() {
        assertNull(translateBlockedReason(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertNull(translateBlockedReason(text or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT))
    }

    @Test fun english_to_assamese_is_offered_as_a_labelled_preview() {
        assertEquals("English → Assamese (preview)", translateDirectionLabel("en", "as"))
        assertEquals("Assamese (preview)", translateTargetName("en", "as"))
        // Only that direction: Assamese into English and other targets carry no label.
        assertEquals("Assamese → English", translateDirectionLabel("as", "en"))
        assertEquals("English → Bangla", translateDirectionLabel("en", "bn"))
        assertEquals("Assamese", translateTargetName("hi", "as"))
    }

    @Test fun first_pair_follows_an_indian_typing_style_into_english() {
        assertEquals(LanguagePair("as", "en"), LanguagePair.initial(null, "as"))
        assertEquals(LanguagePair("bn", "en"), LanguagePair.initial(null, "bn-IN"))
    }

    @Test fun first_pair_is_english_to_hindi_for_other_styles() {
        assertEquals(LanguagePair("en", "hi"), LanguagePair.initial(null, "en"))
        assertEquals(LanguagePair("en", "hi"), LanguagePair.initial(null, "ta"))
        assertEquals(LanguagePair("en", "hi"), LanguagePair.initial(null, null))
    }

    @Test fun a_saved_valid_pair_wins_and_invalid_ones_are_ignored() {
        assertEquals(LanguagePair("hi", "en"), LanguagePair.initial("hi>en", "as"))
        assertEquals(LanguagePair("as", "en"), LanguagePair.initial("hi>hi", "as"))
        assertEquals(LanguagePair("as", "en"), LanguagePair.initial("ta>en", "as"))
        assertEquals(LanguagePair("as", "en"), LanguagePair.initial("garbage", "as"))
        assertEquals("en>bn", LanguagePair("en", "bn").serialize())
    }

    @Test fun choosing_the_other_sides_language_swaps_the_pair() {
        val pair = LanguagePair("en", "hi")
        assertEquals(LanguagePair("hi", "en"), pair.swapped())
        assertEquals(LanguagePair("hi", "en"), pair.withSource("hi"))
        assertEquals(LanguagePair("en", "as"), pair.withTarget("as"))
        assertEquals(LanguagePair("hi", "en"), pair.withTarget("en"))
        assertEquals(LanguagePair("bn", "hi"), pair.withSource("bn"))
    }

    @Test fun only_the_panels_own_previous_translation_is_replaced() {
        assertEquals(6, previousTranslationLength("Note: नमस्ते", "नमस्ते"))
        assertEquals(0, previousTranslationLength("anything", ""))
        // The user moved the cursor or edited the text: nothing is deleted.
        assertNull(previousTranslationLength("नमस्ते and more", "नमस्ते"))
        assertNull(previousTranslationLength(null, "नमस्ते"))
    }
}
