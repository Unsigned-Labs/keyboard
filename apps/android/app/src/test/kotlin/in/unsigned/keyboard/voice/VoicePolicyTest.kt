package `in`.unsigned.keyboard.voice

import android.text.InputType
import org.junit.Assert.*
import org.junit.Test

class VoicePolicyTest {
    private val text = InputType.TYPE_CLASS_TEXT

    @Test fun recording_is_refused_in_password_non_text_and_incognito_fields() {
        assertNull(voiceBlockedReason(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE, incognito = false))
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            assertEquals("Voice input is off in password fields", voiceBlockedReason(text or variation, incognito = false))
        }
        assertEquals("Voice input is off in password fields",
            voiceBlockedReason(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, incognito = false))
        assertNotNull(voiceBlockedReason(InputType.TYPE_NULL, incognito = false))
        assertNotNull(voiceBlockedReason(InputType.TYPE_CLASS_PHONE, incognito = false))
        assertEquals("Voice input is off in incognito", voiceBlockedReason(text, incognito = true))
    }

    @Test fun language_is_explicit_then_typing_language_then_first_model_language() {
        val model = listOf("en", "hi", "bn", "as")
        assertEquals("bn", voiceLanguage(model, "bn", "hi"))
        assertEquals("hi", voiceLanguage(model, VOICE_LANGUAGE_AUTO, "hi-IN"))
        assertEquals("as", voiceLanguage(model, null, "as"))
        assertEquals("en", voiceLanguage(model, "fr", "ta"), )
        assertEquals("en", voiceLanguage(listOf("en"), "hi", "hi"))
        assertNull(voiceLanguage(emptyList(), "hi", "hi"))
    }

    @Test fun silence_stops_only_after_speech_and_no_speech_times_out() {
        val quiet = 0.002f
        val loud = 0.2f
        val detector = SilenceDetector(silenceMs = 2000)
        repeat(10) { assertEquals(SilenceDetector.Decision.CONTINUE, detector.frame(quiet)) }
        assertFalse(detector.heardSpeech)
        repeat(5) { assertEquals(SilenceDetector.Decision.CONTINUE, detector.frame(loud)) }
        repeat(19) { assertEquals(SilenceDetector.Decision.CONTINUE, detector.frame(quiet)) }
        assertEquals(SilenceDetector.Decision.SILENCE, detector.frame(quiet))
        val nothing = SilenceDetector(silenceMs = 2000, noSpeechMs = 3000)
        repeat(29) { assertEquals(SilenceDetector.Decision.CONTINUE, nothing.frame(quiet)) }
        assertEquals(SilenceDetector.Decision.NO_SPEECH, nothing.frame(quiet))
    }

    @Test fun auto_stop_off_still_ends_at_the_thirty_second_window() {
        val detector = SilenceDetector(silenceMs = 0)
        detector.frame(0.3f)
        repeat(298) { assertEquals(SilenceDetector.Decision.CONTINUE, detector.frame(0.001f)) }
        assertEquals(SilenceDetector.Decision.LIMIT, detector.frame(0.001f))
    }

    @Test fun rms_is_normalized_over_the_requested_frame_only() {
        val samples = ShortArray(8) { if (it < 4) 0 else Short.MAX_VALUE }
        assertEquals(0f, rms(samples, 0, 4), 0f)
        assertEquals(1f, rms(samples, 4, 4), 0.001f)
    }

    @Test fun transcripts_are_trimmed_and_separated_from_preceding_text() {
        assertEquals(" hello world", voiceInsertion("  hello   world ", "Say"))
        assertEquals("hello", voiceInsertion(" hello", "Say "))
        assertEquals("नमस्ते", voiceInsertion("नमस्ते", ""))
        assertEquals("hello", voiceInsertion("hello", null))
        assertNull(voiceInsertion("   ", "x"))
    }

    @Test fun a_transcript_target_differs_after_an_editor_or_session_change() {
        val start = VoiceTarget(3, "dev.example", 7, text)
        assertEquals(start, VoiceTarget(3, "dev.example", 7, text))
        assertNotEquals(start, VoiceTarget(4, "dev.example", 7, text))
        assertNotEquals(start, VoiceTarget(3, "dev.example", 8, text))
        assertNotEquals(start, VoiceTarget(3, "dev.other", 7, text))
    }
}
