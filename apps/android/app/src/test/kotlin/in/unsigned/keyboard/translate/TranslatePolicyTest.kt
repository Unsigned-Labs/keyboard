package `in`.unsigned.keyboard.translate

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TranslatePolicyTest {
    private val text = InputType.TYPE_CLASS_TEXT

    private fun model(id: String, sources: List<String>, targets: List<String>, previews: Set<LanguagePair> = emptySet()) =
        TranslationModel(id, "1.0.0", id, sources, targets, "MIT", "", File("$id.zip"), emptyMap(), "0".repeat(64), previews)

    private val enAs = LanguagePair("en", "as")

    private val indic = TranslateOffer.of(listOf(model("indic", listOf("en", "hi", "bn", "as"), listOf("en", "hi", "bn", "as"), setOf(enAs))))
    private val oneWay = TranslateOffer.of(listOf(model("hi-en", listOf("hi"), listOf("en"))))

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

    @Test fun directions_the_manifest_marks_as_preview_are_labelled() {
        assertEquals("English → Assamese (preview)", indic.label(enAs))
        assertEquals("Assamese (preview)", indic.targetName("en", "as"))
        // Only that direction: Assamese into English and other targets carry no label.
        assertEquals("Assamese → English", indic.label(LanguagePair("as", "en")))
        assertEquals("English → Bengali", indic.label(LanguagePair("en", "bn")))
        assertEquals("Assamese", indic.targetName("hi", "as"))
        // Without the manifest field nothing is a preview.
        assertEquals("English → Assamese", TranslateOffer.of(listOf(model("en-as", listOf("en"), listOf("as")))).label(enAs))
    }

    @Test fun the_model_that_serves_a_direction_decides_whether_it_is_a_preview() {
        val marked = model("marked", listOf("en"), listOf("as"), setOf(enAs))
        val plain = model("plain", listOf("en"), listOf("as"))
        assertTrue(TranslateOffer.of(listOf(marked, plain)).isPreview(enAs))
        assertFalse(TranslateOffer.of(listOf(plain, marked)).isPreview(enAs))
    }

    @Test fun preview_directions_survive_the_installed_index() {
        val json = model("indic", listOf("en"), listOf("hi", "as"), setOf(enAs)).toJson()
            .put("regions", org.json.JSONObject().apply { TranslationModel.ENGINE_FILES.forEach { put(it, org.json.JSONArray(listOf(0, 1))) } })
        assertEquals(setOf(enAs), TranslationModel.parse(json, File("indic.zip")).previewDirections)
        json.remove("preview_directions")
        assertEquals(emptySet<LanguagePair>(), TranslationModel.parse(json, File("indic.zip")).previewDirections)
    }

    @Test fun offered_languages_are_the_installed_manifests_in_name_order() {
        assertEquals(listOf("as", "bn", "en", "hi"), indic.sources)
        assertEquals(listOf("bn", "en", "hi"), indic.targets("as"))
        assertEquals(listOf("hi"), oneWay.sources)
        assertEquals(emptyList<String>(), oneWay.targets("en"))
        assertTrue(oneWay.offers(LanguagePair("hi", "en")))
        assertFalse(oneWay.offers(LanguagePair("en", "hi")))
        val both = TranslateOffer.of(listOf(model("hi-en", listOf("hi"), listOf("en")), model("ta-en", listOf("ta"), listOf("en"))))
        assertEquals(listOf("hi", "ta"), both.sources)
    }

    @Test fun without_an_installed_model_there_is_no_pair() {
        assertTrue(TranslateOffer.of(emptyList()).isEmpty())
        assertNull(TranslateOffer.NONE.initial("en>hi", "hi"))
        assertNull(TranslateOffer.NONE.choose(LanguagePair("en", "hi")))
    }

    @Test fun first_pair_is_from_the_typing_styles_language_when_a_model_translates_from_it() {
        assertEquals(LanguagePair("as", "bn"), indic.initial(null, "as"))
        assertEquals(LanguagePair("hi", "as"), indic.initial(null, "hi-IN"))
        assertEquals(LanguagePair("hi", "en"), oneWay.initial(null, "hi"))
    }

    @Test fun a_preview_direction_is_the_first_pair_only_when_it_is_the_only_one() {
        assertEquals(LanguagePair("en", "bn"), indic.initial(null, "en"))
        assertEquals(enAs, TranslateOffer.of(listOf(model("en-as", listOf("en"), listOf("as", "bn")))).initial(null, "en"))
        assertEquals(enAs, TranslateOffer.of(listOf(model("en-as", listOf("en"), listOf("as"), setOf(enAs)))).initial(null, "en"))
    }

    @Test fun otherwise_the_first_pair_is_first_by_name() {
        assertEquals(LanguagePair("as", "bn"), indic.initial(null, "ta"))
        assertEquals(LanguagePair("as", "bn"), indic.initial(null, null))
        assertEquals(LanguagePair("hi", "en"), oneWay.initial(null, "en"))
    }

    @Test fun a_remembered_pair_wins_while_a_model_offers_it() {
        assertEquals(LanguagePair("hi", "en"), indic.initial("hi>en", "as"))
        assertEquals(LanguagePair("as", "bn"), indic.initial("hi>hi", "as"))
        assertEquals(LanguagePair("as", "bn"), indic.initial("ta>en", "as"))
        assertEquals(LanguagePair("as", "bn"), indic.initial("garbage", "as"))
        assertEquals(LanguagePair("hi", "en"), oneWay.initial("en>hi", "en"))
        assertEquals("en>bn", LanguagePair("en", "bn").serialize())
        assertEquals(LanguagePair("en", "bn"), LanguagePair.parse("en>bn"))
    }

    @Test fun choosing_stays_within_the_offered_directions() {
        assertEquals(LanguagePair("en", "hi"), indic.choose(LanguagePair("en", "hi")))
        assertEquals(LanguagePair("en", "bn"), indic.choose(LanguagePair("en", "ta")))
        assertEquals(LanguagePair("hi", "en"), oneWay.choose(LanguagePair("en", "hi")))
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
