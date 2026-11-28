package `in`.unsigned.keyboard.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ImportedPacksTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun migrationKeepsLegacyImportsAndStoresOneEntryPerStableId() {
        val dir = folder.newFolder()
        File(dir, "shared.json").writeText("old")
        val store = ImportedPacks(dir)
        val next = store.read() + mapOf("shared" to "new".toByteArray(), "method" to "method".toByteArray())
        store.write(next)
        assertEquals(mapOf("shared" to "new", "method" to "method"), ImportedPacks(dir).read().mapValues { it.value.decodeToString() })
        assertEquals(listOf("installed.zip"), dir.list()!!.toList())
    }

    @Test fun failedPublishLeavesPreviousSnapshotUnchanged() {
        val dir = folder.newFolder()
        val store = ImportedPacks(dir)
        store.write(mapOf("shared" to "old".toByteArray(), "oldMethod" to "method".toByteArray()))
        val failingStore = ImportedPacks(dir) { _, _ -> throw IOException("publish failed") }
        assertThrows(IOException::class.java) {
            failingStore.write(mapOf("shared" to "new".toByteArray(), "nextMethod" to "method".toByteArray()))
        }
        assertEquals(mapOf("shared" to "old", "oldMethod" to "method"), store.read().mapValues { it.value.decodeToString() })
        assertEquals(listOf("installed.zip"), dir.list()!!.toList())
    }

    @Test fun tooManyLegacyResourcesAreNotLoadedOrPublished() {
        val dir = folder.newFolder()
        val resources = (0..128).associate { "resource-$it" to byteArrayOf(1) }
        resources.forEach { (id, bytes) -> File(dir, "$id.json").writeBytes(bytes) }
        val store = ImportedPacks(dir)
        assertThrows(IllegalArgumentException::class.java) { store.read() }
        assertThrows(IllegalArgumentException::class.java) { store.write(resources) }
        assertEquals(false, File(dir, "installed.zip").exists())
    }

    @Test fun inflatedSnapshotCannotExceedTheTotalByteLimit() {
        val dir = folder.newFolder()
        java.util.zip.ZipOutputStream(File(dir, "installed.zip").outputStream()).use { zip ->
            repeat(3) { i ->
                zip.putNextEntry(java.util.zip.ZipEntry("resource-$i.json"))
                val chunk = ByteArray(1024 * 1024)
                repeat(14) { zip.write(chunk) }
                zip.closeEntry()
            }
        }
        assertThrows(IllegalArgumentException::class.java) { ImportedPacks(dir).read() }
    }

    @Test fun removingAMethodDoesNotRemoveSharedDependencies() {
        val dir = folder.newFolder()
        val store = ImportedPacks(dir)
        store.write(listOf("one", "two", "layout", "dictionary").associateWith { it.toByteArray() })
        store.write(store.read() - "one")
        assertEquals(setOf("two", "layout", "dictionary"), store.read().keys)
    }
}
