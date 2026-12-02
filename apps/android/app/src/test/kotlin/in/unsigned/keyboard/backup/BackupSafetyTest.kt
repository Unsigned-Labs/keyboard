package `in`.unsigned.keyboard.backup

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.nio.file.Files

class BackupSafetyTest {
    @Test fun actual_app_appearance_values_roundtrip_without_aliases() {
        assertEquals(mapOf("theme" to "DEFAULT_DARK"), BackupSettings.decode("{\"theme\":\"DEFAULT_DARK\"}".toByteArray()))
        assertEquals(mapOf("theme" to "DEFAULT_LIGHT"), BackupSettings.decode("{\"theme\":\"DEFAULT_LIGHT\"}".toByteArray()))
    }
    private fun zip(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (name, bytes) -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
    }.toByteArray()
    private fun files() = mapOf("preferences/_category" to byteArrayOf(), "preferences/settings.json" to "{\"sound\":false,\"height_portrait\":105}".toByteArray())

    @Test fun archive_rejects_path_traversal_before_extracting_any_entry() {
        for (path in listOf("../evil", "/absolute", "personal/../../evil", "personal\\evil", "personal/./word", "other/file")) {
            assertThrows(Exception::class.java) { BackupArchive.decode(zip(mapOf(path to byteArrayOf(1)))) }
        }
    }
    @Test fun tampered_payload_is_rejected_even_with_same_length() {
        val original = files()
        val archive = BackupArchive.encode(original)
        val decoded = BackupArchive.decode(archive)
        assertEquals(false, BackupSettings.decode(decoded.getValue("preferences/settings.json"))["sound"])
        val declarations = JSONArray()
        original.forEach { (path, bytes) -> declarations.put(JSONObject().put("path", path).put("size", bytes.size).put("sha256", BackupArchive.hash(bytes))) }
        val manifest = JSONObject().put("format", "unsigned-keyboard-backup").put("version", 1).put("files", declarations)
        val changed = original.toMutableMap().apply { this["preferences/settings.json"] = "{\"sound\":false,\"height_portrait\":106}".toByteArray() }
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.decode(zip(changed + ("backup.json" to manifest.toString().toByteArray()))) }
    }
    @Test fun truncated_zip_is_rejected() {
        val bytes = BackupArchive.encode(files())
        assertThrows(Exception::class.java) { BackupArchive.decode(bytes.copyOf(bytes.size - 25)) }
    }
    @Test fun excessive_entry_count_is_rejected() {
        val entries = (0..BackupArchive.MAX_ENTRIES).associate { "personal/f$it" to byteArrayOf() }
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.decode(zip(entries)) }
    }
    @Test fun oversized_expanded_entry_is_refused_even_when_compressed_small() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("personal/huge"))
            val chunk = ByteArray(1024 * 1024)
            repeat(65) { z.write(chunk) }
            z.closeEntry()
        }
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.decode(out.toByteArray()) }
    }
    @Test fun combined_expansion_is_bounded_across_individually_valid_entries() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            val chunk = ByteArray(1024 * 1024)
            repeat(3) { index ->
                z.putNextEntry(ZipEntry("personal/file$index"))
                repeat(45) { z.write(chunk) }
                z.closeEntry()
            }
        }
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.decode(out.toByteArray()) }
    }
    @Test fun duplicate_zip_entry_names_are_refused() {
        val bytes = zip(mapOf("personal/a" to byteArrayOf(1), "personal/b" to byteArrayOf(2)))
        val name = "personal/b".toByteArray()
        for (i in 0..bytes.size-name.size) if (name.indices.all { bytes[i+it] == name[it] }) bytes[i+name.lastIndex] = 'a'.code.toByte()
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.decode(bytes) }
    }
    @Test fun category_subsets_roundtrip_arbitrary_unicode_bytes_without_cross_category_leaks() {
        val prefixes = BackupCategory.entries.map { it.prefix }
        val unicode = listOf("", "ভাষা", "e\u0301", "👩‍💻", "العربية")
        for (mask in 0 until (1 shl prefixes.size)) {
            val selected = prefixes.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
            val input = selected.mapIndexed { i, prefix -> "$prefix/fixture" to unicode[i].toByteArray() }.toMap()
            val actual = BackupArchive.decode(BackupArchive.encode(input))
            assertEquals(input.keys, actual.keys)
            input.forEach { (path, bytes) -> assertArrayEquals(path, bytes, actual.getValue(path)) }
        }
    }

    @Test fun settings_never_coerce_types_or_restore_private_histories() {
        for (json in listOf("{\"sound\":\"false\"}", "{\"height_portrait\":\"105\"}", "{\"height_portrait\":105.0}",
            "{\"height_portrait\":151}", "{\"theme\":\"unknown\"}", "{\"enabled_input_methods\":[1]}",
            "{\"emoji_recent\":\"private\"}", "{\"unknown\":true}", "{\"sound\":null}")) {
            assertThrows(IllegalArgumentException::class.java) { BackupSettings.decode(json.toByteArray()) }
        }
        assertEquals("{\"sound\":false}", BackupSettings.encode(mapOf("sound" to false, "emoji_recent" to "private", "editor_password" to "secret")).decodeToString())
        assertEquals(setOf(BackupCategory.PREFERENCES, BackupCategory.PACKS), BackupCategory.entries.filter { it.defaultSelected }.toSet())
    }
    @Test fun category_payload_names_and_word_records_are_validated() {
        for ((path, text) in listOf("personal/en=Latn.words" to "two words\n", "learned/en=Latn.learned" to "hello\t0\n",
            "learned/en=Latn.learned" to "hello\tthere\t1\n", "pins/clipboard.json" to "[{\"text\":\"private\",\"time\":1,\"pinned\":false}]",
            "preferences/not-settings.json" to "{}")) {
            val category = path.substringBefore('/')
            assertThrows(IllegalArgumentException::class.java) { BackupData.validate(mapOf("$category/_category" to byteArrayOf(), path to text.toByteArray())) }
        }
    }
    @Test fun pack_backup_does_not_capture_unmanaged_or_temporary_zip_files() {
        val root = Files.createTempDirectory("backup-pack-files").toFile()
        try {
            root.resolve("installed.zip").writeText("obsolete unmanaged bytes")
            root.resolve("write-123.tmp").writeText("temporary")
            root.resolve("org.example.theme.zip").writeText("managed bytes")
            val captured = BackupFiles.capture(mapOf("packs" to root), setOf(BackupCategory.PACKS))
            assertEquals(setOf("packs/_category", "packs/org.example.theme.zip"), captured.keys)
            assertEquals("managed bytes", captured.getValue("packs/org.example.theme.zip").decodeToString())
        } finally { root.deleteRecursively() }
    }

    @Test fun selected_personal_and_learned_files_roundtrip_while_packs_stay_unchanged() {
        val root = Files.createTempDirectory("backup-files").toFile()
        try {
            val targets = mapOf("personal" to root.resolve("personal").apply { mkdirs() }, "learned" to root.resolve("learned").apply { mkdirs() },
                "packs" to root.resolve("packs").apply { mkdirs() }, "pins" to root.resolve("clipboard"))
            targets.getValue("personal").resolve("as=Beng.words").writeText("ভাষা\n")
            targets.getValue("learned").resolve("en=Latn.learned").writeText("hello\t3\nthere\t2\nhello\tthere\t1\n")
            val pack = targets.getValue("packs").resolve("org.example.theme.zip").apply { writeText("excluded pack bytes") }
            val selected = setOf(BackupCategory.PERSONAL, BackupCategory.LEARNED)
            val backup = BackupArchive.encode(BackupFiles.capture(targets, selected))
            targets.getValue("personal").resolve("as=Beng.words").writeText("সাল\n")
            targets.getValue("learned").resolve("en=Latn.learned").writeText("changed\t1\n")
            val decoded = BackupArchive.decode(backup)
            BackupData.validate(decoded)
            BackupFiles.replace(decoded, selected, targets) {}
            assertEquals("ভাষা\n", targets.getValue("personal").resolve("as=Beng.words").readText())
            assertEquals("hello\t3\nthere\t2\nhello\tthere\t1\n", targets.getValue("learned").resolve("en=Latn.learned").readText())
            assertEquals("excluded pack bytes", pack.readText())
            assertFalse(targets.getValue("pins").exists())
        } finally { root.deleteRecursively() }
    }
    @Test fun clipboard_export_requires_separate_selection_and_contains_pins_only() {
        val root = Files.createTempDirectory("backup-pins").toFile()
        try {
            val file = root.resolve("clipboard").apply { writeText("[{\"text\":\"pin\",\"time\":1,\"pinned\":true},{\"text\":\"private unpinned\",\"time\":2,\"pinned\":false}]") }
            val targets = mapOf("pins" to file)
            assertEquals(emptyMap<String, ByteArray>(), BackupFiles.capture(targets, emptySet()))
            val pins = BackupFiles.capture(targets, setOf(BackupCategory.PINS))
            assertEquals(1, BackupData.pins(pins.getValue("pins/clipboard.json")).length())
            assertEquals("pin", BackupData.pins(pins.getValue("pins/clipboard.json")).getJSONObject(0).getString("text"))
            file.writeText("[{\"text\":\"old pin\",\"time\":3,\"pinned\":true},{\"text\":\"keep unpinned\",\"time\":4,\"pinned\":false}]")
            BackupFiles.replace(pins, setOf(BackupCategory.PINS), targets) {}
            val result = JSONArray(file.readText())
            assertEquals(2, result.length())
            assertEquals(listOf("pin", "keep unpinned"), (0 until result.length()).map { result.getJSONObject(it).getString("text") })
            assertEquals(listOf(true, false), (0 until result.length()).map { result.getJSONObject(it).getBoolean("pinned") })
        } finally { root.deleteRecursively() }
    }
}
