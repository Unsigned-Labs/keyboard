package `in`.unsigned.keyboard.registry

import org.json.JSONObject

/** A short typing sample: [input] typed gives [output]. Direct styles have only an [output]. */
internal data class TypingExample(val input: String?, val output: String) {
    /** `input → output`, or the output alone. */
    val text: String get() = input?.let { "$it → $output" } ?: output
}

/** What a typing style (`input_method`) is made of, as named in its manifest or catalog entry. */
internal data class InputMethodFacts(
    val layout: String,
    val transliteration: String? = null,
    /** The word list behind its suggestions. A style shows word suggestions iff this is set. */
    val dictionary: String? = null,
    val secondaryDictionaries: List<String> = emptyList(),
    val example: TypingExample? = null,
)

/**
 * The descriptive fields shared by pack manifests (`pack.json`) and registry catalog entries.
 * Every field is optional; parsing rejects malformed values instead of guessing.
 */
internal data class PackFacts(
    val description: String? = null,
    /** ISO 15924 script code of the text the pack produces (`Latn`, `Deva`). */
    val script: String? = null,
    val inputMethod: InputMethodFacts? = null,
    /** For a word list: the word list it adds words to. A word list with a base is an add-on. */
    val extends: String? = null,
) {
    companion object {
        const val MAX_DESCRIPTION_CHARS = 200
        const val MAX_EXAMPLE_CHARS = 64
        private val SCRIPT_RE = Regex("^[A-Z][a-z]{3}$")

        /** Reads the optional descriptive fields of a manifest or catalog entry. */
        fun parse(json: JSONObject, validId: (String) -> Boolean = { RegistryClient.validId(it) }): PackFacts {
            val description = json.optionalString("description")?.also {
                require(it.length in 1..MAX_DESCRIPTION_CHARS && '\n' !in it) { "Invalid description" }
            }
            val script = json.optionalString("script")?.also {
                require(SCRIPT_RE.matches(it)) { "Invalid script" }
            }
            val inputMethod = json.optJSONObject("input_method")?.let { im ->
                fun id(field: String): String? = im.optionalString(field)?.also {
                    require(validId(it)) { "Invalid input_method.$field" }
                }
                val layout = requireNotNull(id("layout")) { "input_method.layout is required" }
                val secondary = im.optJSONArray("secondary_dictionaries")?.let { array ->
                    require(array.length() <= 4) { "Too many secondary dictionaries" }
                    (0 until array.length()).map { i ->
                        array.getString(i).also { require(validId(it)) { "Invalid secondary dictionary" } }
                    }
                }.orEmpty()
                val example = im.optJSONObject("example")?.let { ex ->
                    fun text(field: String): String? = ex.optionalString(field)?.also {
                        require(it.length in 1..MAX_EXAMPLE_CHARS && '\n' !in it) { "Invalid example.$field" }
                    }
                    TypingExample(input = text("input"), output = requireNotNull(text("output")) { "example.output is required" })
                }
                InputMethodFacts(
                    layout = layout,
                    transliteration = id("transliteration"),
                    dictionary = id("dictionary"),
                    secondaryDictionaries = secondary,
                    example = example,
                )
            }
            val extends = json.optJSONObject("dictionary")?.optionalString("extends")?.also {
                require(validId(it)) { "Invalid dictionary.extends" }
            }
            return PackFacts(description, script, inputMethod, extends)
        }

        private fun JSONObject.optionalString(field: String): String? {
            if (!has(field) || isNull(field)) return null
            val value = get(field)
            require(value is String) { "$field must be a string" }
            return value
        }
    }
}
