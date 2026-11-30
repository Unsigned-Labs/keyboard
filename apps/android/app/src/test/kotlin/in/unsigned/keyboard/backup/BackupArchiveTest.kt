package `in`.unsigned.keyboard.backup

import org.junit.Assert.*
import org.junit.Test

class BackupArchiveTest {
    @Test fun selected_categories_roundtrip_without_clipboard_by_default() {
        val archive = BackupArchive.encode(mapOf("preferences/settings.json" to "{}".toByteArray(),
            "personal/en=Latn.words" to "ধন্যবাদ\n".toByteArray()))
        val decoded = BackupArchive.decode(archive)
        assertEquals(setOf("preferences/settings.json", "personal/en=Latn.words"), decoded.keys)
        assertEquals("ধন্যবাদ\n", decoded.getValue("personal/en=Latn.words").decodeToString())
        assertFalse(BackupCategory.PINS.defaultSelected)
    }
}
