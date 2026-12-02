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

    /** Ranked candidates as a JSON array of {text, kind}; the first is what space commits. */
    external fun candidates(inputMethodId: String, input: String, limit: Int): String

    external fun setPersonalWords(schemeId: String, words: Array<String>)
    external fun personalCandidates(schemeId: String, input: String, limit: Int): String
}
