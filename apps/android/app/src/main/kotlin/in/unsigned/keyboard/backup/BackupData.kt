package `in`.unsigned.keyboard.backup

import `in`.unsigned.keyboard.WordScope
import `in`.unsigned.keyboard.learnedKey
import org.json.JSONArray
import java.text.Normalizer

internal object BackupData {
    fun validate(files: Map<String, ByteArray>) {
        val categories = files.keys.map(BackupCategory::forPath).toSet()
        categories.forEach { require(files["${it.prefix}/_category"]?.isEmpty() == true) { "Missing category marker" } }
        files.forEach { (path, bytes) ->
            val name = path.substringAfter('/')
            if (name == "_category") return@forEach
            try { when (BackupCategory.forPath(path)) {
                BackupCategory.PREFERENCES -> {
                    require(name == "settings.json")
                    BackupSettings.decode(bytes)
                }
                BackupCategory.PERSONAL, BackupCategory.LEARNED -> validateWords(path, bytes)
                BackupCategory.PINS -> { require(name == "clipboard.json"); pins(bytes) }
                BackupCategory.PACKS -> require(name == "state.json" || name.matches(Regex("[a-z0-9_-]+(\\.[a-z0-9_-]+)+\\.zip")))
            } } catch (error: Exception) { throw IllegalArgumentException("Invalid backup entry: $path (${error.message})", error) }
        }
        if (BackupCategory.PREFERENCES in categories) require("preferences/settings.json" in files)
        if (BackupCategory.PACKS in categories) require("packs/state.json" in files)
        if (BackupCategory.PINS in categories) require("pins/clipboard.json" in files)
    }

    private fun validateWords(path: String, bytes: ByteArray) {
        val personal = path.startsWith("personal/")
        val name = path.substringAfter('/')
        require(name.endsWith(if (personal) ".words" else ".learned"))
        val key = name.substringBeforeLast('.')
        val scope = requireNotNull(WordScope.of(key.substringBefore('='), key.substringAfter('=', "")))
        require(key == "${scope.language}=${scope.script}")
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        val lines = text.trimEnd('\n').split('\n').filter { it.isNotEmpty() }
        require(lines.size <= if (personal) 1000 else 1400)
        require(lines.distinct().size == lines.size)
        if (personal) {
            lines.forEach { word ->
                require(word.length in 1..64 && word == Normalizer.normalize(word, Normalizer.Form.NFC) &&
                    word.codePoints().anyMatch { Character.isLetter(it) } && word.none { it.isWhitespace() || it.isISOControl() })
            }
        } else {
            val words = mutableSetOf<String>()
            val pairs = mutableListOf<Pair<String, String>>()
            lines.forEach { line ->
                val fields = line.split('\t')
                require(fields.size in 2..3 && fields.last().toIntOrNull() in 1..4096)
                fields.dropLast(1).forEach { require(learnedKey(scope, it) == it) }
                if (fields.size == 2) require(words.add(fields[0])) else pairs += fields[0] to fields[1]
            }
            require(words.size <= 400 && pairs.size <= 1000 && pairs.distinct().size == pairs.size)
            pairs.forEach { require(it.first in words && it.second in words) }
        }
    }

    fun pins(bytes: ByteArray): JSONArray {
        val items = JSONArray(bytes.decodeToString(throwOnInvalidSequence = true))
        require(items.length() <= 50)
        val seen = mutableSetOf<String>()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            require(item.keys().asSequence().toSet() == setOf("text", "time", "pinned"))
            require(item.get("text") is String && item.getString("text").isNotBlank() && item.getString("text").codePointCount(0, item.getString("text").length) in 1..5000 && seen.add(item.getString("text")))
            require(item.get("pinned") == true && (item.get("time") is Long || item.get("time") is Int) && item.getLong("time") >= 0)
        }
        return items
    }
}
