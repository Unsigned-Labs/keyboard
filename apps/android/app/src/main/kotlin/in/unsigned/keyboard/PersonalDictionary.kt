package `in`.unsigned.keyboard

import android.content.Context
import `in`.unsigned.keyboard.packs.InputMethodInfo
import java.io.File
import `in`.unsigned.keyboard.backup.UserDataGate
import java.io.FileOutputStream
import java.text.Normalizer
import java.util.Locale

internal data class WordScope private constructor(val language: String, val script: String) {
    companion object {
        fun of(language: String?, script: String?): WordScope? {
            if (language == null || !language.matches(Regex("[a-zA-Z0-9_.-]+")) ||
                script == null || !script.matches(Regex("[a-zA-Z]{4}"))) return null
            return WordScope(language.lowercase(Locale.ROOT), script.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) })
        }
    }
}

internal val InputMethodInfo.latinSuggestions: Boolean
    get() = !direct && transliterationId == null && script.equals("Latn", ignoreCase = true)

internal val InputMethodInfo.personalWordScope: WordScope?
    get() = if (latinSuggestions || transliterationId != null || !script.equals("Latn", ignoreCase = true))
        WordScope.of(language, script) else null

internal fun Context.personalDictionary() = PersonalDictionary(File(noBackupFilesDir, "personal-words"))

/** App-private, no-backup storage. Words are only changed by explicit settings actions. */
internal class PersonalDictionary(private val directory: File) {
    fun scopes(): List<WordScope> = synchronized(UserDataGate.lock) { directory.listFiles().orEmpty().mapNotNull { file ->
        if (!file.isFile || file.extension != "words") return@mapNotNull null
        val key = file.nameWithoutExtension
        WordScope.of(key.substringBeforeLast('='), key.substringAfterLast('=', ""))
    }.distinct() }

    fun words(scope: WordScope): List<String> = synchronized(UserDataGate.lock) { file(scope).let { file ->
        if (file.isFile) file.readLines().distinct() else emptyList()
    } }

    fun add(scope: WordScope, word: String): Boolean {
        synchronized(UserDataGate.lock) {
            val normalized = nfc(word.trim())
            require(normalized.isNotEmpty() && normalized.length <= MAX_WORD_LENGTH &&
                normalized.codePoints().anyMatch { Character.isLetter(it) } &&
                normalized.none { it.isWhitespace() || it.isISOControl() })
            val existing = words(scope)
            if (normalized in existing) return false
            require(existing.size < MAX_WORDS)
            write(scope, existing + normalized)
            return true
        }
    }

    fun remove(scope: WordScope, word: String): Boolean {
        synchronized(UserDataGate.lock) {
            val existing = words(scope)
            val updated = existing - nfc(word)
            if (existing.size == updated.size) return false
            write(scope, updated)
            return true
        }
    }

    private fun file(scope: WordScope) = File(directory, "${scope.language}=${scope.script}.words")

    private fun write(scope: WordScope, words: List<String>) {
        synchronized(UserDataGate.lock) {
            val target = file(scope)
            if (words.isEmpty()) {
                check(!target.exists() || target.delete())
                return
            }
            check(directory.isDirectory || directory.mkdirs())
            val staged = File.createTempFile("words-", ".tmp", directory)
            try {
                FileOutputStream(staged).use { output ->
                    output.write(words.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                check(staged.renameTo(target))
            } finally {
                staged.delete()
            }
        }
    }

    companion object {
        const val MAX_WORD_LENGTH = 64
        const val MAX_WORDS = 1000
    }
}

private fun nfc(text: String) = Normalizer.normalize(text, Normalizer.Form.NFC)
private fun englishKey(text: String) = nfc(text).lowercase(Locale.ROOT).replace('’', '\'')

internal fun englishPersonalCandidates(input: String, words: List<String>): List<String> {
    val prefix = englishKey(input)
    if (prefix.isEmpty()) return emptyList()
    return words.asSequence().filter { englishKey(it).startsWith(prefix) }.sortedBy(::englishKey).toList()
}

/** Keep the base composing choice first: personal words are committed only when selected. */
internal fun mergePersonalCandidates(
    base: List<String>, personal: List<String>, limit: Int, ignoreCase: Boolean = false
): List<String> {
    if (personal.isEmpty() || base.isEmpty()) return base.take(limit)
    val seen = mutableSetOf<String>()
    return sequenceOf(base.first()).plus(personal).plus(base.asSequence().drop(1))
        .filter { seen.add(if (ignoreCase) englishKey(it) else nfc(it)) }.take(limit).toList()
}
