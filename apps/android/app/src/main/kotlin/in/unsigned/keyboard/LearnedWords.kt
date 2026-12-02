package `in`.unsigned.keyboard

import android.content.Context
import java.io.File
import `in`.unsigned.keyboard.backup.UserDataGate
import java.text.Normalizer
import java.util.Locale

internal fun Context.learnedWords() = LearnedWords(File(noBackupFilesDir, "learned-words"))

internal fun learnedKey(scope: WordScope, input: String): String? {
    if (input.length !in 1..64) return null
    val expected = runCatching { Character.UnicodeScript.forName(scope.script) }.getOrNull() ?: return null
    val key = Normalizer.normalize(input, Normalizer.Form.NFC).lowercase(Locale.ROOT).replace('’', '\'')
    val points = key.codePoints().toArray()
    if (points.isEmpty() || !Character.isLetter(points.first()) || points.last() == 39) return null
    if (points.any { cp ->
        if (Character.isLetter(cp)) Character.UnicodeScript.of(cp) != expected
        else cp != 39 && Character.getType(cp) !in setOf(6, 7, 8) // marks, not symbols or whitespace
    }) return null
    return key
}

/** Bounded, app-private storage, separate from explicitly entered personal words. */
internal class LearnedWords(private val directory: File) {
    private data class Lexicon(
        val words: LinkedHashMap<String, Int> = linkedMapOf(),
        val pairs: LinkedHashMap<Pair<String, String>, Int> = linkedMapOf()
    )

    fun scopes(): List<WordScope> = synchronized(UserDataGate.lock) { directory.listFiles().orEmpty().mapNotNull { file ->
        if (!file.isFile || file.extension != "learned") return@mapNotNull null
        val key = file.nameWithoutExtension
        WordScope.of(key.substringBefore('='), key.substringAfter('=', ""))
    } }

    fun words(scope: WordScope): List<String> = read(scope).words.keys.toList()

    fun followers(scope: WordScope, previous: String): List<Pair<String, Int>> {
        synchronized(UserDataGate.lock) {
            val key = learnedKey(scope, previous) ?: return emptyList()
            return read(scope).pairs.entries.asSequence().filter { it.key.first == key }
                .map { it.key.second to it.value }.toList()
        }
    }

    fun record(scope: WordScope, previous: String?, word: String) {
        synchronized(UserDataGate.lock) {
            val key = learnedKey(scope, word) ?: return
            val first = previous?.let { learnedKey(scope, it) }
            val lexicon = read(scope)
            lexicon.words.bump(key)
            if (first != null && first in lexicon.words) lexicon.pairs.bump(first to key)
            while (lexicon.words.size > 400) lexicon.words.remove(lexicon.words.keys.first())
            lexicon.pairs.keys.removeAll { (from, to) -> from !in lexicon.words || to !in lexicon.words }
            while (lexicon.pairs.size > 1000) lexicon.pairs.remove(lexicon.pairs.keys.first())
            write(scope, lexicon)
        }
    }

    fun remove(scope: WordScope, word: String) {
        synchronized(UserDataGate.lock) {
            val key = learnedKey(scope, word) ?: return
            val lexicon = read(scope)
            if (lexicon.words.remove(key) == null) return
            lexicon.pairs.keys.removeAll { it.first == key || it.second == key }
            write(scope, lexicon)
        }
    }

    fun clear() = synchronized(UserDataGate.lock) { scopes().forEach { scope -> check(file(scope).delete()) } }

    private fun <K> LinkedHashMap<K, Int>.bump(key: K) {
        synchronized(UserDataGate.lock) {
            this[key] = ((remove(key) ?: 0) + 1).coerceAtMost(4096)
        }
    }

    private fun file(scope: WordScope) = File(directory, "${scope.language}=${scope.script}.learned")

    private fun read(scope: WordScope): Lexicon = Lexicon().apply {
        synchronized(UserDataGate.lock) {
            val file = file(scope)
            if (file.isFile) file.useLines { lines ->
                lines.take(1400).forEach { line ->
                    val parts = line.split('\t', limit = 3)
                    val count = parts.last().toIntOrNull()?.takeIf { it in 1..4096 } ?: return@forEach
                    if (parts.size == 2) words[parts[0]] = count
                    if (parts.size == 3) pairs[parts[0] to parts[1]] = count
                }
            }
        }
    }

    private fun write(scope: WordScope, lexicon: Lexicon) {
        synchronized(UserDataGate.lock) {
            check(directory.isDirectory || directory.mkdirs())
            val staged = File.createTempFile("lexicon-", ".tmp", directory)
            try {
                staged.bufferedWriter().use { out ->
                    lexicon.words.forEach { (word, n) -> out.appendLine("$word\t$n") }
                    lexicon.pairs.forEach { (pair, n) -> out.appendLine("${pair.first}\t${pair.second}\t$n") }
                }
                check(staged.renameTo(file(scope)))
            } finally {
                staged.delete()
            }
        }
    }
}
