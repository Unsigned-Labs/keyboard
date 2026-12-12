package `in`.unsigned.keyboard.settings

import androidx.annotation.StringRes
import `in`.unsigned.keyboard.R

/** What each pack kind (`kind` in pack.json, resource-format's `ResourceKind`) is called in the app. */
internal object PackKinds {
    val LABELS: Map<String, Int> = mapOf(
        "input_method" to R.string.pack_kind_input_method,
        "keyboard_layout" to R.string.pack_kind_keyboard_layout,
        "transliteration" to R.string.pack_kind_transliteration,
        "dictionary" to R.string.pack_kind_dictionary,
        "emoji" to R.string.pack_kind_emoji,
        "emoji_annotations" to R.string.pack_kind_emoji_annotations,
        "kaomoji" to R.string.pack_kind_kaomoji,
        "cldr_data" to R.string.pack_kind_cldr_data,
        "theme" to R.string.pack_kind_theme,
        "speech_to_text" to R.string.pack_kind_speech_to_text,
        "translation" to R.string.pack_kind_translation,
    )

    @StringRes
    fun label(kind: String): Int = LABELS[kind] ?: R.string.pack_kind_other
}
