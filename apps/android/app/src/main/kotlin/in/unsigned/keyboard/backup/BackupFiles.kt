package `in`.unsigned.keyboard.backup

import org.json.JSONArray
import java.io.File

/** File categories only; no engine mutation, preferences cache, or archive-path extraction. */
internal object BackupFiles {
    fun capture(targets: Map<String, File>, selected: Set<BackupCategory>): Map<String, ByteArray> {
        val files = linkedMapOf<String, ByteArray>()
        selected.forEach { files["${it.prefix}/_category"] = byteArrayOf() }
        for (category in listOf(BackupCategory.PERSONAL, BackupCategory.LEARNED, BackupCategory.PACKS)) {
            if (category !in selected) continue
            targets.getValue(category.prefix).listFiles().orEmpty().filter { it.isFile &&
                (category != BackupCategory.PACKS || it.name.matches(Regex("[a-z0-9_-]+(\\.[a-z0-9_-]+)+\\.zip"))) &&
                it.name.endsWith(when (category) { BackupCategory.PERSONAL -> ".words"; BackupCategory.LEARNED -> ".learned"; else -> ".zip" })
            }.forEach { file -> files["${category.prefix}/${file.name}"] = file.inputStream().use { BackupArchive.readBounded(it) } }
        }
        if (BackupCategory.PINS in selected) {
            val file = targets.getValue("pins")
            val history = if (file.isFile) JSONArray(file.readText()) else JSONArray()
            val pins = JSONArray()
            for (i in 0 until history.length()) if (history.getJSONObject(i).optBoolean("pinned")) pins.put(history.getJSONObject(i))
            files["pins/clipboard.json"] = pins.toString().toByteArray()
        }
        return files
    }

    fun replace(files: Map<String, ByteArray>, selected: Set<BackupCategory>, targets: Map<String, File>, syncDirectory: (File) -> Unit) {
        selected.filter { it != BackupCategory.PREFERENCES && it != BackupCategory.PINS }.forEach { category ->
            val target = targets.getValue(category.prefix)
            check(!target.exists() || target.deleteRecursively())
            check(target.mkdirs())
            files.filterKeys { it.startsWith("${category.prefix}/") && !it.endsWith("/_category") }.forEach { (path, bytes) ->
                durableWrite(File(target, path.substringAfter('/')), bytes)
            }
            syncDirectory(target); syncDirectory(target.parentFile!!)
        }
        if (BackupCategory.PINS in selected) {
            val file = targets.getValue("pins")
            val incoming = BackupData.pins(files.getValue("pins/clipboard.json"))
            val names = (0 until incoming.length()).map { incoming.getJSONObject(it).getString("text") }.toSet()
            val old = if (file.isFile) JSONArray(file.readText()) else JSONArray()
            for (i in 0 until old.length()) {
                val clip = old.getJSONObject(i)
                if (!clip.optBoolean("pinned") && clip.getString("text") !in names) incoming.put(clip)
            }
            durableWrite(file, incoming.toString().toByteArray()); syncDirectory(file.parentFile!!)
        }
    }
}
