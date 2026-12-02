package `in`.unsigned.keyboard.backup

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.IOException

class RestoreJournalTest {
    @Test fun interrupted_rollback_is_recovered_before_next_use() {
        val root = Files.createTempDirectory("recovery-test").toFile()
        try {
            val personal = root.resolve("personal").apply { mkdirs() }.resolve("word").apply { writeText("old personal") }
            val learned = root.resolve("learned").apply { mkdirs() }.resolve("word").apply { writeText("old learned") }
            val targets = mapOf("personal" to personal.parentFile!!, "learned" to learned.parentFile!!)
            var prefs = "old prefs"
            var failRecovery = false
            val first = RestoreJournal(root.resolve("journal"), targets, { prefs.toByteArray() }, { prefs = it.decodeToString() }, {
                if (failRecovery && it == personal.parentFile) throw IOException("disk unavailable during rollback")
            })
            assertThrows(IOException::class.java) { first.run {
                personal.writeText("new personal"); learned.writeText("new learned"); prefs = "new prefs"
                failRecovery = true
                throw IOException("interrupted after both file categories")
            } }
            assertTrue(root.resolve("journal/active").exists())
            val restarted = RestoreJournal(root.resolve("journal"), targets, { prefs.toByteArray() }, { prefs = it.decodeToString() }, {})
            restarted.recover()
            restarted.recover()
            assertEquals("old personal", personal.readText())
            assertEquals("old learned", learned.readText())
            assertEquals("old prefs", prefs)
            assertFalse(root.resolve("journal").exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun successful_transaction_retains_every_selected_change_after_recovery() {
        val root = Files.createTempDirectory("commit-test").toFile()
        try {
            val file = root.resolve("words").apply { writeText("old") }
            var prefs = "old prefs"
            val journal = RestoreJournal(root.resolve("journal"), mapOf("words" to file), { prefs.toByteArray() }, { prefs = it.decodeToString() }, {})
            journal.run { file.writeText("new"); prefs = "new prefs" }
            journal.recover()
            assertEquals("new", file.readText())
            assertEquals("new prefs", prefs)
        } finally { root.deleteRecursively() }
    }
    @Test fun failure_after_first_category_restores_every_previous_byte() {
        val root = Files.createTempDirectory("restore-test").toFile()
        try {
            val a = root.resolve("personal").apply { mkdirs() }.resolve("word").apply { writeText("old personal") }
            val b = root.resolve("learned").apply { mkdirs() }.resolve("word").apply { writeText("old learned") }
            var prefs = "old preferences"
            val journal = RestoreJournal(root.resolve("journal"), mapOf("personal" to a.parentFile!!, "learned" to b.parentFile!!),
                { prefs.toByteArray() }, { prefs = it.decodeToString() }, {})
            assertThrows(IOException::class.java) {
                journal.run {
                    a.writeText("new personal")
                    prefs = "new preferences"
                    throw IOException("storage failed before learned category")
                }
            }
            assertEquals("old personal", a.readText())
            assertEquals("old learned", b.readText())
            assertEquals("old preferences", prefs)
            assertFalse(root.resolve("journal/active").exists())
        } finally { root.deleteRecursively() }
    }
}
