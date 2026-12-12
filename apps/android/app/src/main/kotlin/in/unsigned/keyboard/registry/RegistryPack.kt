package `in`.unsigned.keyboard.registry

import org.json.JSONObject

/** One catalog entry for display and download; the core decides versions, closures and installs. */
internal data class RegistryPack(
    val id: String, val version: String, val kind: String, val name: String,
    val languages: List<String>, val dependencies: List<String>, val size: Int,
    val hash: String, val license: String, val attribution: String,
    val install: List<Pair<String, String>>,
    /** Optional descriptive fields: description, script, typing style parts, add-on base. */
    val facts: PackFacts = PackFacts(),
) {
    val description: String? get() = facts.description
    val script: String? get() = facts.script
    val inputMethod: InputMethodFacts? get() = facts.inputMethod
    /** The word list this add-on word list extends, if any. */
    val extends: String? get() = facts.extends
    val voiceModel get() = kind == SPEECH
    val translationModel get() = kind == TRANSLATION
    /** Model packs are kept out of the typing pack store and streamed to disk. */
    val modelPack get() = voiceModel || translationModel

    companion object {
        const val SPEECH = "speech_to_text"
        const val TRANSLATION = "translation"

        fun maxBytes(kind: String) = when (kind) {
            SPEECH -> `in`.unsigned.keyboard.voice.VoiceModels.MAX_PACK_BYTES
            TRANSLATION -> `in`.unsigned.keyboard.translate.TranslationModels.MAX_PACK_BYTES
            else -> RegistryClient.MAX_BYTES
        }

        fun parse(json: JSONObject): RegistryPack {
            val id = json.getString("id")
            val version = json.getString("version")
            require(RegistryClient.validId(id) && RegistryClient.validVersion(version)) { "Invalid resource id/version" }
            val kind = json.getString("kind")
            require(kind in setOf("theme", "keyboard_layout", "input_method", "dictionary", "transliteration", "emoji", "emoji_annotations", "cldr_data", "kaomoji", SPEECH, TRANSLATION))
            val size = json.getLong("size")
            require(size in 1..maxBytes(kind).toLong()) { "Invalid resource size" }
            val hash = json.getString("sha256")
            require(hash.matches(Regex("[0-9a-f]{64}"))) { "Invalid SHA-256" }
            val name = json.getString("name"); require(name.length in 1..256)
            val license = json.getString("license"); require(license.length in 1..1024)
            val attribution = json.getString("attribution"); require(attribution.length <= 65536)
            val languages = json.getJSONArray("languages"); require(languages.length() <= 100)
            val dependencies = json.getJSONArray("dependencies"); require(dependencies.length() <= 64)
            val descriptions = (0 until dependencies.length()).map {
                val item = dependencies.getJSONObject(it)
                val dep = item.getString("id"); val range = item.getString("version")
                require(RegistryClient.validId(dep) && range.length in 1..128)
                "$dep $range" + if (item.optBoolean("optional")) " (optional)" else ""
            }
            val refs = json.getJSONArray("install"); require(refs.length() in 1..64)
            val plan = (0 until refs.length()).map {
                val item = refs.getJSONObject(it)
                val dep = item.getString("id"); val v = item.getString("version")
                require(RegistryClient.validId(dep) && RegistryClient.validVersion(v))
                dep to v
            }
            require(plan.map { it.first }.distinct().size == plan.size && (id to version) in plan)
            val facts = PackFacts.parse(json)
            return RegistryPack(id, version, kind, name, (0 until languages.length()).map { languages.getString(it) }, descriptions, size.toInt(), hash, license, attribution, plan, facts)
        }
    }
}
