package `in`.unsigned.keyboard

import `in`.unsigned.keyboard.backup.BackupSettings
import org.junit.Assert.*
import org.junit.Test

class LanguageMemoryTest {
    @Test fun roundTripsEntriesAndRespectsScopePrecedence() {
        val asScope = WordScope.of("as", "Beng")!!
        val enScope = WordScope.of("en", "Latn")!!

        var saved: String? = null
        saved = LanguageMemory.upsert(saved, LanguageMemory.SCOPE_ALL, "unsigned", "Unsigned")
        saved = LanguageMemory.upsert(saved, LanguageMemory.scopeKey(asScope), "guwahati", "গুৱাহাটী")
        saved = LanguageMemory.upsert(saved, LanguageMemory.scopeKey(enScope), "unsigned", "Unsigned Labs")
        saved = LanguageMemory.upsert(saved, LanguageMemory.scopeKey(enScope), "", "Assam")

        val entries = LanguageMemory.decode(saved)
        assertEquals(4, entries.size)
        assertEquals("Unsigned Labs", LanguageMemory.exactPreferred(entries, enScope, "unsigned"))
        assertEquals("Unsigned", LanguageMemory.exactPreferred(entries, asScope, "UNSIGNED"))
        assertEquals("গুৱাহাটী", LanguageMemory.exactPreferred(entries, asScope, "guwahati"))
        assertEquals("Assam", LanguageMemory.exactPreferred(entries, enScope, "assam"))

        assertEquals(listOf("গুৱাহাটী"), LanguageMemory.matches(entries, asScope, "guw"))
        assertTrue(LanguageMemory.isProtected(entries, asScope, "গুৱাহাটী"))
        assertTrue(LanguageMemory.isProtected(entries, enScope, "Unsigned Labs"))
        assertFalse(LanguageMemory.isProtected(entries, enScope, "random"))

        val afterRemove = LanguageMemory.decode(LanguageMemory.remove(saved, LanguageMemory.scopeKey(asScope), "guwahati"))
        assertNull(LanguageMemory.exactPreferred(afterRemove, asScope, "guwahati"))
    }

    @Test fun backupSettingsAllowsLanguageMemoryRoundTrip() {
        val encodedMemory = LanguageMemory.upsert(null, LanguageMemory.SCOPE_ALL, "ghy", "Guwahati")
        val bytes = BackupSettings.encode(mapOf(PREF_LANGUAGE_MEMORY to encodedMemory))
        val decoded = BackupSettings.decode(bytes)
        assertEquals(encodedMemory, decoded[PREF_LANGUAGE_MEMORY])
    }

    @Test fun rejectsInvalidOrControlCharactersAndHandlesCorruptJson() {
        assertEquals(emptyList<LanguageMemoryEntry>(), LanguageMemory.decode("{not-json"))
        assertThrows(IllegalArgumentException::class.java) {
            LanguageMemory.upsert(null, LanguageMemory.SCOPE_ALL, "ok", "   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanguageMemory.upsert(null, LanguageMemory.SCOPE_ALL, "bad\nkey", "Good")
        }
    }
}
