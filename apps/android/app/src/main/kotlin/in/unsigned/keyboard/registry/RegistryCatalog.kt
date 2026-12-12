package `in`.unsigned.keyboard.registry

import `in`.unsigned.keyboard.Engine
import org.json.JSONArray
import org.json.JSONObject

/**
 * A registry `catalog.json`: its entries for display and download, and the core's decisions on
 * it (newest stable versions, install closures, updates, language setup).
 */
internal class RegistryCatalog private constructor(
    /** The catalog as served, handed to the core for every decision. */
    val json: String,
    val packs: List<RegistryPack>,
    /** The newest stable version of every pack, by id. */
    val latest: List<RegistryPack>,
) {
    val latestById: Map<String, RegistryPack> = latest.associateBy { it.id }
    private val byRef = packs.associateBy { it.id to it.version }

    /** An installed pack or model: its id and version. */
    data class Installed(val id: String, val version: String)

    data class Update(val id: String, val installed: String, val latest: String)

    /**
     * What to download to install the newest versions of [ids]: their install closures merged,
     * leaving out packs installed at that version or newer.
     */
    fun installPlan(ids: Collection<String>, installed: Collection<Installed>): List<RegistryPack> =
        refs(Engine.catalogInstallPlan(json, JSONArray(ids).toString(), installedJson(installed)))

    /** Every pack installing [id] brings, itself included. */
    fun closure(id: String): List<RegistryPack> = installPlan(listOf(id), emptyList())

    /** Installed packs with a newer stable version in the catalog. */
    fun updates(installed: Collection<Installed>): List<Update> {
        val items = JSONArray(Engine.catalogUpdates(json, installedJson(installed)))
        return (0 until items.length()).map {
            val item = items.getJSONObject(it)
            Update(item.getString("id"), item.getString("installed"), item.getString("latest"))
        }
    }

    /** The core's language setup (ways to type, add-ons, extras) for a language's [codes], as JSON. */
    fun languageSetup(codes: Collection<String>, installed: Collection<Installed>): String =
        Engine.catalogLanguageSetup(json, JSONArray(codes).toString(), installedJson(installed))

    fun entry(id: String, version: String): RegistryPack =
        requireNotNull(byRef[id to version]) { "Catalog has no $id $version" }

    private fun refs(raw: String): List<RegistryPack> {
        val items = JSONArray(raw)
        return (0 until items.length()).map {
            val item = items.getJSONObject(it)
            entry(item.getString("id"), item.getString("version"))
        }
    }

    companion object {
        /** Parses static `/catalog.json` emitted by `packtool registry`; the core checks it first. */
        fun parse(raw: String): RegistryCatalog {
            val latest = JSONArray(Engine.catalogLatest(raw))
            val items = JSONObject(raw).getJSONArray("packs")
            val packs = (0 until items.length()).map { RegistryPack.parse(items.getJSONObject(it)) }
            val byRef = packs.associateBy { it.id to it.version }
            val newest = (0 until latest.length()).map {
                val ref = latest.getJSONObject(it)
                byRef.getValue(ref.getString("id") to ref.getString("version"))
            }
            return RegistryCatalog(raw, packs, newest)
        }

        fun installedJson(installed: Collection<Installed>): String =
            JSONArray(installed.map { JSONObject().put("id", it.id).put("version", it.version) }).toString()
    }
}
