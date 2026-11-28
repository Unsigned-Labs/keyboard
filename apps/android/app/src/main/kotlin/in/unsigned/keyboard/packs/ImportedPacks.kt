package `in`.unsigned.keyboard.packs

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** One private snapshot, storing exactly one imported object per stable ID. */
internal class ImportedPacks(
    private val directory: File,
    private val publish: (File, File) -> Unit = { source, target ->
        if (!source.renameTo(target)) throw IOException("Couldn't save the resources")
    }
) {
    private val snapshot = File(directory, "installed.zip")

    private fun legacyFiles() = directory.listFiles().orEmpty()
        .filter { it.isFile && it.extension == "json" && isSafeId(it.nameWithoutExtension) }

    fun read(only: Set<String>? = null): Map<String, ByteArray> {
        val budget = PackBudget()
        if (!snapshot.exists()) return buildMap {
            for (file in legacyFiles()) {
                val id = file.nameWithoutExtension
                val size = file.length()
                budget.add(size)
                if (only == null || id in only) put(id, file.inputStream().use { it.readExactPack(size) })
            }
        }
        return ZipFile(snapshot).use { zip ->
            buildMap {
                val seen = mutableSetOf<String>()
                require(zip.size() <= MAX_STAGED_PACK_COUNT) { "At most 128 resource entries can be staged" }
                for (entry in zip.entries()) {
                    val id = entry.name.removeSuffix(".json")
                    check(!entry.isDirectory && entry.name == "$id.json" && isSafeId(id) && seen.add(id)) {
                        "Invalid installed resource snapshot"
                    }
                    budget.add(entry.size)
                    if (only == null || id in only) put(id, zip.getInputStream(entry).use { it.readExactPack(entry.size) })
                }
            }
        }
    }

    fun write(resources: Map<String, ByteArray>) {
        val budget = PackBudget()
        resources.values.forEach { budget.add(it.size.toLong()) }
        check(directory.isDirectory || directory.mkdirs()) { "Couldn't create the resources directory" }
        val staged = File.createTempFile("install-", ".tmp", directory)
        try {
            FileOutputStream(staged).use { stream ->
                ZipOutputStream(stream).use { zip ->
                    for ((id, bytes) in resources.toSortedMap()) {
                        require(isSafeId(id))
                        zip.putNextEntry(ZipEntry("$id.json"))
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                    zip.finish()
                    zip.flush()
                    stream.fd.sync()
                }
            }
            // Same-directory rename is the only point at which the new set becomes visible.
            publish(staged, snapshot)
            // If interrupted here, installed.zip is authoritative; legacy files cannot resurface.
            legacyFiles().forEach { it.delete() }
        } finally {
            staged.delete()
        }
    }

    private fun isSafeId(id: String) = id != "." && id != ".." && ID.matches(id)

    private companion object {
        val ID = Regex("[a-zA-Z0-9_.-]+")
    }
}
