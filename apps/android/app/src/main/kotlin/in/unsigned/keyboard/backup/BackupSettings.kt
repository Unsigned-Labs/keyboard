package `in`.unsigned.keyboard.backup

import org.json.JSONArray
import org.json.JSONObject

/** Explicit portable allow-list; unknown/internal history and transient editor state never exported. */
internal object BackupSettings {
    private val booleans = setOf("emoji_key", "emoji_suggestions", "arrow_row", "clipboard_history", "clipboard_recent_chip",
        "auto_capitalization", "double_space_period", "autospace_punctuation", "number_row", "digit_hints", "gesture_delete",
        "space_cursor", "key_preview", "vibration", "sound", "suggestions", "smart_key_hit_bias", "block_offensive_words",
        "on_device_learning", "next_word_prediction", "autocorrect", "backspace_undoes_paste", "incognito_mode", "swipe_typing", "swipe_trail", "show_soft_keyboard_hardware")
    private val ranges = mapOf("height_portrait" to 70..150, "height_landscape" to 70..150, "floating_width" to 50..100,
        "floating_x" to 0..100, "floating_y" to 0..100, "long_press_delay_steps" to 2..20,
        "vibration_strength" to 0..100, "sound_volume" to 0..100, "swipe_sensitivity" to 50..150)
    private val strings = setOf("input_method", "secondary_prediction_language", "keyboard_theme", "toolbar_actions", "blocked_words", "language_memory")
    val keys = booleans + ranges.keys + strings + setOf("theme", "keyboard_mode", "enabled_input_methods")

    fun encode(values: Map<String, *>): ByteArray {
        val json = JSONObject()
        values.filterKeys { it in keys }.forEach { (key, value) ->
            json.put(key, if (value is Set<*>) JSONArray(value.toList().sortedBy { it.toString() }) else value)
        }
        return json.toString().toByteArray().also { decode(it) }
    }
    fun decode(bytes: ByteArray): Map<String, Any> {
        val json = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
        return json.keys().asSequence().associateWith { key ->
            val value = json.get(key)
            require(key in keys) { "Unknown setting: $key" }
            when {
                key in booleans -> require(value is Boolean) { "Expected boolean: $key" }
                key in ranges -> require(value is Int && value in ranges.getValue(key)) { "Invalid integer setting: $key" }
                key == "theme" -> require(value is String && value in setOf("SYSTEM", "DEFAULT_LIGHT", "DEFAULT_DARK"))
                key == "keyboard_mode" -> require(value is String && value in setOf("FULL", "LEFT", "RIGHT", "SPLIT", "FLOATING"))
                key == "enabled_input_methods" -> {
                    require(value is JSONArray && value.length() <= 128)
                    for (i in 0 until value.length()) require(value.get(i) is String && value.getString(i).length <= 128)
                }
                else -> require(value is String && value.length <= when (key) {
                    "blocked_words" -> 8000
                    "language_memory" -> 32768
                    else -> 8192
                })
            }
            if (value is JSONArray) (0 until value.length()).map { value.getString(it) }.toSet() else value
        }
    }
}
