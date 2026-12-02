package `in`.unsigned.keyboard.registry

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RegistryPackTest {
    private fun metadata(id: String = "org.example.pack", version: String = "1.0.0") = JSONObject(
        """{"id":"$id","version":"$version","kind":"theme","name":"Example","languages":[],"dependencies":[],"size":12,"sha256":"${"a".repeat(64)}","license":"MIT","attribution":"Example author","install":[{"id":"$id","version":"$version"}]}"""
    )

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
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(metadata().put("install", JSONArray())) }
    }

    @Test fun voice_models_may_exceed_the_typing_pack_limit_only_up_to_their_own() {
        val voice = metadata().put("kind", "speech_to_text").put("size", 43537433L).put("languages", JSONArray(listOf("en", "hi", "bn", "as")))
        val pack = RegistryPack.parse(voice)
        assertTrue(pack.voiceModel)
        assertEquals(listOf("en", "hi", "bn", "as"), pack.languages)
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(voice.put("size", 192L * 1024 * 1024 + 1)) }
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(metadata().put("size", 43537433L)) }
    }

    @Test fun translation_models_may_exceed_the_voice_limit_only_up_to_their_own() {
        val model = metadata().put("kind", "translation").put("size", 223613544L).put("languages", JSONArray(listOf("en", "hi", "bn", "as")))
        val pack = RegistryPack.parse(model)
        assertTrue(pack.translationModel && pack.modelPack && !pack.voiceModel)
        assertEquals(223613544, pack.size)
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(model.put("size", 256L * 1024 * 1024 + 1)) }
        assertThrows(IllegalArgumentException::class.java) { RegistryPack.parse(metadata().put("kind", "speech_to_text").put("size", 223613544L)) }
    }

    @Test fun local_semver_comparison_latest_stable_and_update_checks() {
        assertTrue(RegistryPack.compareSemver("1.10.0", "1.9.0") > 0)
        assertTrue(RegistryPack.compareSemver("1.0.0", "1.0.0-rc.1") > 0)
        assertEquals(0, RegistryPack.compareSemver("1.0.0+build1", "1.0.0+build2"))
        val catalogJson = JSONObject()
            .put("schema_version", 1)
            .put("packs", JSONArray(listOf(
                metadata("org.example.theme", "1.9.0"),
                metadata("org.example.theme", "1.10.0"),
                metadata("org.example.theme", "2.0.0-alpha.1"),
                metadata("org.example.other", "1.0.0")
            ))).toString()
        val all = RegistryPack.parseCatalog(catalogJson)
        val latest = RegistryPack.latestStable(all)
        assertEquals(listOf("org.example.other" to "1.0.0", "org.example.theme" to "1.10.0"), latest.map { it.id to it.version })

        val updates = RegistryPack.checkUpdates(
            listOf(
                "org.example.theme" to "1.9.0",
                "org.example.other" to "1.0.0",
                "org.example.other" to "2.0.0",
                "org.example.missing" to "1.0.0"
            ),
            all
        )
        assertEquals(
            listOf(
                RegistryPack.UpdateStatus.UPDATE_AVAILABLE,
                RegistryPack.UpdateStatus.CURRENT,
                RegistryPack.UpdateStatus.NEWER_INSTALLED,
                RegistryPack.UpdateStatus.NOT_FOUND
            ),
            updates.map { it.status }
        )
    }
}
