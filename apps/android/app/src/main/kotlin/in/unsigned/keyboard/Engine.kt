package `in`.unsigned.keyboard

/** The Rust engine. Packs are validated there, so every platform accepts the same files. */
object Engine {
    init {
        System.loadLibrary("transliterator")
    }

    /** Validate a portable bundle without installing it. */
    external fun bundleReport(bytes: ByteArray): String

    external fun inspectImport(bytes: ByteArray): String
    external fun samePackContent(first: ByteArray, second: ByteArray): Boolean
    external fun compareVersions(incoming: String, installed: String): Int

    external fun beginStaging()
    external fun stagePack(bytes: ByteArray): String
    external fun validateStaging(changedIds: Array<String>)
    external fun finishStaging(commit: Boolean)

    external fun listPacks(): String

    external fun packJson(id: String): String?

    external fun missingDependencies(id: String): String

    external fun transliterate(transliterationId: String, input: String): String

    external fun inputAlphabet(transliterationId: String): String

    external fun backspaceLength(before: String, complete: Boolean): Int

    /** [mode]: 0 none, 1 characters, 2 words, 3 sentences. */
    external fun autoCapitalize(before: String, mode: Int): Boolean
    /** JSON {length, text} replacing the word that ends [before], or null. */
    external fun capitalizedWord(before: String, complete: Boolean, words: Array<String>): String?
    /** Whether a second space after [before] becomes a full stop. */
    external fun doubleSpaceFullStop(before: String): Boolean
    /** Whether [next] should be typed after a space because [before] ends with punctuation. */
    external fun autospaceAfterPunctuation(before: String, next: String): Boolean
    /** UTF-16 lengths of up to [limit] successive word deletions back from the end of [before]. */
    external fun wordDeleteLengths(before: String, limit: Int): IntArray
    /** UTF-16 units of [count] grapheme clusters at the start of [text] ([forward]) or at its end. */
    external fun graphemeLength(text: String, forward: Boolean, count: Int): Int

    /** Ranked candidates as a JSON array of {text, kind}; the first is what space commits. */
    external fun candidates(inputMethodId: String, input: String, limit: Int): String

    external fun latinCorrection(inputMethodId: String, typed: String): String?
    external fun phoneticCorrection(inputMethodId: String, typed: String): String?

    external fun nextWords(inputMethodId: String, previous: String, learned: String, limit: Int): String

    external fun isBlockedWord(inputMethodId: String, word: String, blockOffensive: Boolean): Boolean

    external fun preferAdjacentLetter(inputMethodId: String, prefix: String, primary: Int, alternate: Int): Boolean

    external fun latinPredictions(inputMethodId: String, typed: String, limit: Int): String

    /** JSON {"groups":[{"id","emoji":[{"e","n","t"}]}]}: Unicode emoji with names in [language] or English. */
    external fun emojiCatalog(language: String): String
    /** JSON array of emoji matching a search query in any bundled language. */
    external fun emojiSearch(query: String, limit: Int): String
    /** JSON array of emoji for a whole typed word in [language]. */
    external fun emojiSuggestions(language: String, word: String, limit: Int): String
    /** JSON [{"id","items":[...]}]. */
    external fun kaomojiCatalog(): String

    /** Applies [op] (add, pin, unpin, remove, clear, expire) to a clipboard history JSON. */
    external fun clipboardEdit(state: String, op: String, text: String, now: Long, maxAgeMs: Long): String
    /** JSON array of {text, time, pinned} matching [query], pinned first. */
    external fun clipboardSearch(state: String, query: String): String

    external fun setPersonalWords(schemeId: String, words: Array<String>)
    external fun personalCandidates(schemeId: String, input: String, limit: Int): String
}
