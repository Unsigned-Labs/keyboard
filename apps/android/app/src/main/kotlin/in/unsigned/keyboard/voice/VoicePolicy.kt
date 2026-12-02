package `in`.unsigned.keyboard.voice

import android.text.InputType
import kotlin.math.sqrt

internal const val VOICE_SAMPLE_RATE = 16000
/** whisper.cpp decodes one window of at most 30 s; recording stops there. */
internal const val VOICE_MAX_SAMPLES = 30 * VOICE_SAMPLE_RATE
internal const val VOICE_FRAME_SAMPLES = VOICE_SAMPLE_RATE / 10
internal const val PREF_VOICE_LANGUAGE = "voice_language"
internal const val PREF_VOICE_SILENCE_MS = "voice_silence_ms"
internal const val VOICE_LANGUAGE_AUTO = "auto"
internal const val DEFAULT_SILENCE_MS = 2000

/** Why voice input is unavailable for an editor, or null when it may record. */
internal fun voiceBlockedReason(inputType: Int, incognito: Boolean): String? {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    val klass = inputType and InputType.TYPE_MASK_CLASS
    return when {
        klass == InputType.TYPE_NULL -> "This field does not accept typed text"
        klass == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        ) -> "Voice input is off in password fields"
        klass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD ->
            "Voice input is off in password fields"
        klass != InputType.TYPE_CLASS_TEXT -> "Voice input is for text fields"
        incognito -> "Voice input is off in incognito"
        else -> null
    }
}

/**
 * The Whisper language for a session: an explicit choice the model offers, else the typing
 * style's language when the model offers it, else the model's first language. Never guessed
 * from audio: whisper's language detection is unreliable on short clips.
 */
internal fun voiceLanguage(modelLanguages: List<String>, preference: String?, typingLanguage: String?): String? {
    if (modelLanguages.isEmpty()) return null
    if (preference != null && preference != VOICE_LANGUAGE_AUTO && preference in modelLanguages) return preference
    val typing = typingLanguage?.substringBefore('-')?.lowercase()
    return typing?.takeIf { it in modelLanguages } ?: modelLanguages.first()
}

/** Root mean square of 16-bit PCM, normalized to [0, 1]. */
internal fun rms(samples: ShortArray, from: Int, count: Int): Float {
    if (count <= 0) return 0f
    var sum = 0.0
    for (i in from until from + count) { val v = samples[i] / 32768.0; sum += v * v }
    return sqrt(sum / count).toFloat()
}

/**
 * Energy-based end-pointing over 100 ms frames: a frame above [SPEECH_RMS] (about -38 dBFS)
 * counts as speech. Stops after [silenceMs] of quiet following speech (0 disables), when no
 * speech starts within [noSpeechMs], or at the 30 s window. This is not a voice-activity
 * model: steady loud noise keeps recording until Stop or the 30 s limit.
 */
internal class SilenceDetector(private val silenceMs: Int, private val noSpeechMs: Int = 8000) {
    enum class Decision { CONTINUE, SILENCE, NO_SPEECH, LIMIT }

    private var elapsedMs = 0
    private var quietMs = 0
    var heardSpeech = false
        private set

    fun frame(level: Float, frameMs: Int = 100): Decision {
        elapsedMs += frameMs
        if (level > SPEECH_RMS) { heardSpeech = true; quietMs = 0 } else quietMs += frameMs
        return when {
            elapsedMs >= VOICE_MAX_SAMPLES / (VOICE_SAMPLE_RATE / 1000) -> Decision.LIMIT
            !heardSpeech && elapsedMs >= noSpeechMs -> Decision.NO_SPEECH
            heardSpeech && silenceMs > 0 && quietMs >= silenceMs -> Decision.SILENCE
            else -> Decision.CONTINUE
        }
    }

    companion object { const val SPEECH_RMS = 0.0125f }
}

/** Text to insert for a transcript: trimmed, with a separating space after preceding text. */
internal fun voiceInsertion(transcript: String, before: CharSequence?): String? {
    val text = transcript.trim().replace(Regex("\\s+"), " ")
    if (text.isEmpty()) return null
    val previous = before?.lastOrNull()
    return if (previous != null && !previous.isWhitespace()) " $text" else text
}

/**
 * Identifies the editor a recording belongs to. A transcript is inserted only while the same
 * input session (generation) and the same field are current; anything else discards it.
 */
internal data class VoiceTarget(val generation: Long, val packageName: String?, val fieldId: Int, val inputType: Int)
