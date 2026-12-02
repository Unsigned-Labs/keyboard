package `in`.unsigned.keyboard.registry

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RegistryPackTest {
    private fun metadata() = JSONObject("""{"id":"org.example.pack","version":"1.0.0","kind":"theme","name":"Example","languages":[],"dependencies":[],"size":12,"sha256":"${"a".repeat(64)}","license":"MIT","attribution":"Example author","install":[{"id":"org.example.pack","version":"1.0.0"}]}""")
    @Test fun preserves_catalog_licence_and_exact_install_versions() {
        val pack = RegistryPack.parse(metadata())
        assertEquals(listOf("org.example.pack" to "1.0.0"), pack.install)
        assertEquals("MIT", pack.license)
        assertEquals("Example author", pack.attribution)
        assertEquals(12, pack.size)
    }
    @Test fun refuses_unsafe_metadata_before_any_download() {
        for ((field, value) in listOf("id" to "../escape", "version" to "../../1", "size" to 33554433L, "size" to -1, "sha256" to "not a hash", "kind" to "executable")) {
            assertThrows("$field=$value", IllegalArgumentException::class.java) { RegistryPack.parse(metadata().put(field, value)) }
        }
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(metadata().put("install", org.json.JSONArray())) }
    }
}
