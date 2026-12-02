package `in`.unsigned.keyboard.backup

import java.io.File
import java.io.FileOutputStream

/** Shared by every personal/learned/clipboard operation and restore. One app process only. */
internal object UserDataGate { val lock = Any() }

/** Undo journal. Recovery is repeatable; an active journal is never discarded on recovery failure. */
internal class RestoreJournal(
    private val directory: File,
    private val targets: Map<String, File>,
    private val readPreferences: () -> ByteArray,
    private val writePreferences: (ByteArray) -> Unit,
    private val syncDirectory: (File) -> Unit
) {
    private val active get() = File(directory, "active")
    fun recover() {
        if (!active.exists()) { directory.deleteRecursively(); return }
        if (!File(directory, "committed").exists()) {
            targets.forEach { (name, target) ->
                check(!target.exists() || target.deleteRecursively()) { "Cannot remove interrupted restore" }
                val source = File(directory, "old/$name")
                if (source.exists()) copyDurable(source, target)
                syncTree(target)
                syncDirectory(target.parentFile!!)
            }
            writePreferences(File(directory, "preferences").readBytes())
            durableWrite(File(directory, "committed"), byteArrayOf(1))
            syncDirectory(directory)
        }
        val finished = File(directory.parentFile, "${directory.name}-finished")
        check(!finished.exists() || finished.deleteRecursively())
        check(directory.renameTo(finished)) { "Cannot finish restore recovery" }
        syncDirectory(directory.parentFile!!)
        check(finished.deleteRecursively())
    }

    private fun syncTree(file: File) {
        if (file.isDirectory) {
            file.listFiles().orEmpty().forEach(::syncTree)
            syncDirectory(file)
        }
    }

    fun run(apply: () -> Unit) {
        recover()
        check(directory.mkdirs())
        try {
            targets.forEach { (name, source) -> if (source.exists()) copyDurable(source, File(directory, "old/$name")) }
            durableWrite(File(directory, "preferences"), readPreferences())
            syncTree(directory)
            syncDirectory(directory.parentFile!!)
            durableWrite(active, byteArrayOf(1))
            syncDirectory(directory)
            apply()
            durableWrite(File(directory, "committed"), byteArrayOf(1))
            syncDirectory(directory)
        } catch (failure: Throwable) {
            try { recover() } catch (rollback: Throwable) { failure.addSuppressed(rollback) }
            throw failure
        }
        recover()
    }
}

internal fun durableWrite(target: File, bytes: ByteArray) {
    val parent = checkNotNull(target.parentFile)
    check(parent.isDirectory || parent.mkdirs())
    FileOutputStream(target).use { it.write(bytes); it.fd.sync() }
}

private fun copyDurable(source: File, target: File) {
    if (source.isDirectory) {
        check(target.isDirectory || target.mkdirs())
        source.listFiles().orEmpty().forEach { copyDurable(it, File(target, it.name)) }
    } else durableWrite(target, source.readBytes())
}
