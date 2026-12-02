package `in`.unsigned.keyboard.backup

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal enum class BackupCategory(val prefix: String, val label: String, val defaultSelected: Boolean = true) {
    PREFERENCES("preferences", "Preferences"), PERSONAL("personal", "Personal words", false),
    LEARNED("learned", "Learned words and pairs", false), PACKS("packs", "Imported packs, themes and pack state"),
    PINS("pins", "Clipboard pins (may contain private text)", false);
    companion object {
        fun forPath(path: String): BackupCategory = entries.single { it.prefix == path.substringBefore('/') }
    }
}

/** A settings backup, deliberately NOT a content-pack ZIP. Never extracts archive paths to disk. */
internal object BackupArchive {
    const val MAX_BYTES = 64 * 1024 * 1024
    const val MAX_EXPANDED = 128 * 1024 * 1024
    const val MAX_ENTRIES = 512
    private const val FORMAT = "unsigned-keyboard-backup"
    fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    fun readBounded(input: InputStream, limit: Int = MAX_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(out.size().toLong() + n <= limit) { "Backup exceeds size limit" }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun safe(path: String) {
        require(path.length <= 200 && !path.contains('\\') && path.split('/').size == 2 &&
            path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && !it.contains(':') && it.none(Char::isISOControl) }) { "Unsafe backup path" }
        BackupCategory.forPath(path)
    }

    fun encode(files: Map<String, ByteArray>): ByteArray {
        require(files.size < MAX_ENTRIES)
        val manifest = JSONObject().put("format", FORMAT).put("version", 1)
        val entries = JSONArray()
        var total = 0L
        files.toSortedMap().forEach { (path, bytes) ->
            safe(path)
            total += bytes.size
            require(bytes.size <= MAX_BYTES && total <= MAX_EXPANDED)
            entries.put(JSONObject().put("path", path).put("size", bytes.size).put("sha256", hash(bytes)))
        }
        manifest.put("files", entries)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            (mapOf("backup.json" to manifest.toString().toByteArray()) + files.toSortedMap()).forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
        return out.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    fun decode(bytes: ByteArray, scratch: File = File(System.getProperty("java.io.tmpdir"))): Map<String, ByteArray> {
        require(bytes.size <= MAX_BYTES) { "Backup exceeds size limit" }
        val temporary = File.createTempFile("backup-validate-", ".zip", scratch)
        try {
            temporary.writeBytes(bytes)
            val files = linkedMapOf<String, ByteArray>()
            var total = 0L
            ZipFile(temporary).use { zip ->
                require(zip.size() in 1..MAX_ENTRIES) { "Too many backup entries" }
                zip.entries().asSequence().forEach { entry ->
                    require(!entry.isDirectory && entry.name !in files) { "Duplicate or directory entry" }
                    if (entry.name != "backup.json") safe(entry.name)
                    require(entry.size in 0..MAX_BYTES.toLong()) { "Entry exceeds size limit" }
                    val data = zip.getInputStream(entry).use { readBounded(it, minOf(MAX_BYTES.toLong(), MAX_EXPANDED - total).toInt()) }
                    total += data.size
                    require(total <= MAX_EXPANDED && data.size.toLong() == entry.size) { "Invalid expanded size" }
                    files[entry.name] = data
                }
            }
            val manifest = JSONObject(checkNotNull(files.remove("backup.json")) { "Not a keyboard backup" }.decodeToString(throwOnInvalidSequence = true))
            require(manifest.keys().asSequence().toSet() == setOf("format", "version", "files") && manifest.get("format") == FORMAT && manifest.get("version") == 1) { "Unknown backup format" }
            val declarations = manifest.getJSONArray("files")
            val seen = mutableSetOf<String>()
            for (i in 0 until declarations.length()) {
                val item = declarations.getJSONObject(i)
                require(item.keys().asSequence().toSet() == setOf("path", "size", "sha256"))
                val path = item.getString("path")
                require(seen.add(path))
                val data = checkNotNull(files[path]) { "Missing backup entry" }
                require(item.get("size") is Int && item.getInt("size") == data.size && item.get("sha256") == hash(data)) { "Backup hash or size mismatch" }
            }
            require(seen == files.keys) { "Undeclared backup entry" }
            return files
        } finally { temporary.delete() }
    }
}
