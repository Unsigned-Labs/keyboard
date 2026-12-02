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
    @Test fun voice_models_may_exceed_the_typing_pack_limit_only_up_to_their_own() {
        val voice = metadata().put("kind", "speech_to_text").put("size", 43537433L).put("languages", org.json.JSONArray(listOf("en", "hi", "bn", "as")))
        val pack = RegistryPack.parse(voice)
        assertTrue(pack.voiceModel)
        assertEquals(listOf("en", "hi", "bn", "as"), pack.languages)
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(voice.put("size", 192L * 1024 * 1024 + 1)) }
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(metadata().put("size", 43537433L)) }
    }
    @Test fun translation_models_may_exceed_the_voice_limit_only_up_to_their_own() {
        val model = metadata().put("kind", "translation").put("size", 223613544L).put("languages", org.json.JSONArray(listOf("en", "hi", "bn", "as")))
        val pack = RegistryPack.parse(model)
        assertTrue(pack.translationModel && pack.modelPack && !pack.voiceModel)
        assertEquals(223613544, pack.size)
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(model.put("size", 256L * 1024 * 1024 + 1)) }
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(metadata().put("kind", "speech_to_text").put("size", 223613544L)) }
    }
}
