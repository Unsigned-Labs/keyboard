package `in`.unsigned.keyboard.packs

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import `in`.unsigned.keyboard.Engine
import `in`.unsigned.keyboard.EnglishDictionary
import `in`.unsigned.keyboard.layout.KeyboardLayout
import `in`.unsigned.keyboard.layout.LayoutInput
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PackInfo(
    val id: String,
    val kind: String,
    val version: String,
    val name: String,
    val language: String?,
    val imported: Boolean,
    val dependencies: List<String> = emptyList()
)

data class InputMethodInfo(
    val id: String,
    val name: String,
    val shortLabel: String,
    val layoutId: String,
    val transliterationId: String?,
    val language: String? = null,
    val direct: Boolean = false,
    val fallback: Boolean = false,
    val dictionaryId: String? = null,
    val script: String? = null,
    val capitalizedWords: List<String> = emptyList(),
    val fullStop: String = "."
)

/**
 * Packs bundled in the APK (assets/packs, copied from the repo's modules/ folder) plus packs the
 * user imported from files (filesDir/packs). The settings screen and the keyboard run in the same
 * process and share this state.
 */
object PackRepository {
    private const val ASSET_DIR = "packs"

    private var loaded = false
    private var revision = 0L
    private var importedIds = emptySet<String>()
    private val layoutCache = mutableMapOf<String, KeyboardLayout>()
    private val englishDictionaries = mutableMapOf<String, EnglishDictionary>()
    private var factoryPacks: Map<String, FactoryPack>? = null
    private var removedFactoryIds = emptySet<String>()

    private data class FactoryPack(val info: PackInfo, val path: String)

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (!loaded) reload(context)
    }

    @Synchronized
    fun reload(context: Context) {
        val imports = try {
            importStore(context).read()
        } catch (e: Exception) {
            // Don't let damaged import storage prevent the keyboard from starting. Keep it
            // untouched on disk; a later import will report the storage failure instead.
            Log.w("PackRepository", "Couldn't read imported resources", e)
            emptyMap()
        }
        val removed = FactoryPackRemovals(context.filesDir).read()
        try {
            stage(context, imports, removed)
        } catch (e: Exception) {
            if (imports.isEmpty()) throw e
            // An old snapshot may fit alone but no longer fit alongside factory packs.
            // Keep it intact rather than silently dropping some imported entries.
            Log.w("PackRepository", "Couldn't stage imported resources", e)
            stage(context, emptyMap(), removed)
        }
    }

    private fun stage(
        context: Context,
        imports: Map<String, ByteArray>,
        removed: Set<String> = removedFactoryIds,
        required: Set<String> = emptySet(),
        publish: () -> Unit = {}
    ) {
        val factories = factoryPacks ?: loadFactoryCatalog(context).also { factoryPacks = it }
        val stagedIds = mutableSetOf<String>()
        val budget = PackBudget()
        imports.values.forEach { budget.add(it.size.toLong()) }
        Engine.beginStaging()
        try {
            factories.values.filterNot { it.info.id in removed }.forEach { factory ->
                Engine.stagePack(context.assets.open(factory.path).use(budget::read))
            }
            for ((id, bytes) in imports) {
                try {
                    val fields = declaredResource(bytes)
                    require(fields["id"] == id) { "Imported resource ID does not match: $id" }
                    require(factories[id]?.let { it.info.kind == fields["kind"] } != false) {
                        "$id is already used by a different kind of resource"
                    }
                    val info = JSONObject(Engine.stagePack(bytes))
                    require(info.getString("version") == fields["version"]) {
                        "A newer version (${info.getString("version")}) of ${info.getString("name")} is already installed"
                    }
                    stagedIds += id
                } catch (e: Exception) {
                    // Legacy imports that no longer validate are skipped, but a newly
                    // imported resource must load or the entire proposed change is rejected.
                    if (id in required) throw e
                }
            }
            if (required.isNotEmpty()) Engine.validateStaging(required.toTypedArray())
            publish()
            Engine.finishStaging(true)
            importedIds = stagedIds
            removedFactoryIds = removed
            layoutCache.clear()
            englishDictionaries.clear()
            revision++
            loaded = true
        } finally {
            Engine.finishStaging(false)
        }
    }

    private fun loadFactoryCatalog(context: Context): Map<String, FactoryPack> = buildMap {
        fun visit(dir: String) {
            for (entry in context.assets.list(dir).orEmpty().sorted()) {
                val path = "$dir/$entry"
                if (!entry.endsWith(".json")) {
                    visit(path)
                } else {
                    val info = JsonReader(context.assets.open(path).reader(Charsets.UTF_8)).use(::readFactoryInfo)
                    put(info.id, FactoryPack(info, path))
                }
            }
        }
        visit(ASSET_DIR)
    }

    /** Read the display metadata without loading removed resources into the engine or parsing word lists. */
    private fun readFactoryInfo(reader: JsonReader): PackInfo = with(reader) {
        var resource = emptyMap<String, String>()
        var language = emptyMap<String, String>()
        var layoutName: String? = null
        var methodName: String? = null
        fun name() = when (resource["kind"]) {
            "keyboard_layout" -> layoutName
            "input_method" -> methodName
            "dictionary" -> language["name"]?.let { "$it dictionary" }
            "transliteration" -> language["name"]?.let { "$it transliteration" }
            else -> null
        }
        beginObject()
        while (hasNext()) {
            when (nextName()) {
                "resource" -> resource = readStringFields(setOf("id", "kind", "version"))
                "language" -> if (peek() == JsonToken.BEGIN_OBJECT) {
                    language = readStringFields(setOf("tag", "name"))
                } else {
                    skipValue()
                }
                "layout" -> layoutName = readStringFields(setOf("name"))["name"]
                "input_method" -> methodName = readStringFields(setOf("name"))["name"]
                else -> skipValue()
            }
            if (name() != null && language.isNotEmpty()) break
        }
        PackInfo(
            id = resource.getValue("id"), kind = resource.getValue("kind"),
            version = resource.getValue("version"), name = checkNotNull(name()),
            language = language["tag"], imported = false
        )
    }

    private fun JsonReader.readStringFields(keys: Set<String>): Map<String, String> = buildMap {
        beginObject()
        while (hasNext()) {
            val field = nextName()
            if (field in keys && peek() == JsonToken.STRING) put(field, nextString()) else skipValue()
        }
        endObject()
    }

    private fun declaredResource(bytes: ByteArray): Map<String, String> =
        JsonReader(bytes.inputStream().reader(Charsets.UTF_8)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                if (reader.nextName() == "resource") {
                    return@use reader.readStringFields(setOf("id", "kind", "version"))
                }
                reader.skipValue()
            }
            emptyMap()
        }

    private fun importStore(context: Context) = ImportedPacks(File(context.filesDir, "packs"))

    /** Read and validate a whole document without touching installed state. */
    internal fun prepareImport(context: Context, uri: Uri): Result<ImportPlan> = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(MAX_PACK_FILE_BYTES) }
            ?: throw IllegalArgumentException("Couldn't read the file")

        val inspected = JSONObject(Engine.inspectImport(bytes))
        val report = inspected.getJSONObject("report")
        val resources = report.getJSONArray("resources")
        val ranges = inspected.getJSONArray("ranges")
        val warnings = report.getJSONArray("warnings")
        val seen = mutableSetOf<String>()
        val incoming = (0 until resources.length()).mapNotNull { index ->
            val resource = resources.getJSONObject(index)
            val id = resource.getString("id")
            if (!seen.add(id)) return@mapNotNull null
            val range = ranges.getJSONArray(index)
            val start = range.getInt(0)
            val end = range.getInt(1)
            val body = if (start == 0 && end == bytes.size) bytes else bytes.copyOfRange(start, end)
            IncomingPack(id, resource.getString("kind"), resource.getString("version"), body)
        }
        require(incoming.isNotEmpty()) { "The bundle does not contain any resources" }
        describeImport(context, inspected.getBoolean("bundle"), incoming, (0 until warnings.length()).map(warnings::getString))
    }

    @Synchronized
    private fun describeImport(context: Context, bundle: Boolean, incoming: List<IncomingPack>, warnings: List<String>): ImportPlan {
        ensureLoaded(context)
        val installed = packs().associateBy { it.id }
        val factories = factoryPacks.orEmpty()
        val compareIds = incoming.filter { installed[it.id]?.let { active -> active.imported && active.version == it.version } == true }
            .mapTo(mutableSetOf()) { it.id }
        val stored = if (compareIds.isEmpty()) emptyMap() else importStore(context).read(compareIds)
        return describeImportPlan(revision, bundle, incoming, warnings, installed, factories.mapValues { it.value.info },
            { active ->
                if (active.imported) stored.getValue(active.id) else context.assets.open(factories.getValue(active.id).path)
                    .use { it.readBounded(MAX_PACK_FILE_BYTES) }
            }, Engine::compareVersions, { before, after ->
                before.contentEquals(after) || Engine.samePackContent(before, after)
            })
    }

    @Synchronized
    internal fun install(context: Context, plan: ImportPlan, confirmed: Boolean = false): Result<List<PackInfo>> = runCatching {
        plan.requireApproval(revision, confirmed)
        if (plan.changed.isNotEmpty()) {
            val store = importStore(context)
            val next = store.read() + plan.changed.associate { it.id to it.bytes }
            stage(context, next, required = plan.changed.mapTo(mutableSetOf()) { it.id }) { store.write(next) }
        }
        val ids = plan.resources.mapTo(mutableSetOf()) { it.id }
        packs().filter { it.id in ids }
    }

    @Synchronized
    fun remove(context: Context, id: String): Result<Unit> = runCatching {
        ensureLoaded(context)
        val installed = packs().firstOrNull { it.id == id } ?: error("Resource is not installed")
        if (installed.imported) {
            val store = importStore(context)
            val next = store.read() - id
            // An input method's layout, rules, and dictionary may be shared. Only remove this ID.
            stage(context, next) { store.write(next) }
        } else {
            removeFactory(context, id).getOrThrow()
        }
    }

    @Synchronized
    fun removeFactory(context: Context, id: String): Result<Unit> = runCatching {
        ensureLoaded(context)
        require(id in factoryPacks.orEmpty()) { "Resource isn't included in this version" }
        val removals = FactoryPackRemovals(context.filesDir)
        stage(context, importStore(context).read(), removedFactoryIds + id) { removals.remove(id) }
    }

    @Synchronized
    fun restoreFactory(context: Context, id: String): Result<Unit> = runCatching {
        ensureLoaded(context)
        require(id in factoryPacks.orEmpty()) { "Resource isn't included in this version" }
        val removals = FactoryPackRemovals(context.filesDir)
        stage(context, importStore(context).read(), removedFactoryIds - id) { removals.restore(id) }
    }

    @Synchronized
    fun removedFactoryPacks(): List<PackInfo> = factoryPacks.orEmpty().values
        .filter { it.info.id in removedFactoryIds }.map { it.info }

    @Synchronized
    fun shadowedFactoryPacks(): List<PackInfo> = factoryPacks.orEmpty().values
        .filter { it.info.id in importedIds && it.info.id !in removedFactoryIds }.map { it.info }

    @Synchronized
    internal fun englishDictionary(context: Context, id: String): EnglishDictionary? {
        ensureLoaded(context)
        return englishDictionaries.getOrPut(id) {
            val json = Engine.packJson(id) ?: return null
            val words = JSONObject(json).optJSONObject("dictionary")?.optJSONObject("words") ?: return null
            EnglishDictionary(words.keys().asSequence().associateWith { words.getDouble(it).toInt() })
        }
    }

    @Synchronized
    fun hasEnabledFactoryCopy(id: String): Boolean = id in factoryPacks.orEmpty() && id !in removedFactoryIds

    @Synchronized
    fun packs(): List<PackInfo> {
        val array = JSONArray(Engine.listPacks())
        return (0 until array.length()).map { parseInfo(array.getJSONObject(it)) }
    }

    /** Input methods whose required layout and phonetic rules are installed. Word lists are optional. */
    @Synchronized
    fun inputMethods(): List<InputMethodInfo> {
        val installed = packs()
        val kinds = installed.associate { it.id to it.kind }
        return installed.filter { it.kind == "input_method" }.mapNotNull { info ->
            val json = Engine.packJson(info.id) ?: return@mapNotNull null
            val pack = JSONObject(json)
            val im = pack.getJSONObject("input_method")
            InputMethodInfo(
                id = info.id,
                name = im.getString("name"),
                shortLabel = im.str("short_label") ?: im.getString("name").take(2),
                layoutId = im.getString("layout"),
                transliterationId = im.str("transliteration"),
                language = info.language,
                dictionaryId = im.str("dictionary"),
                script = pack.optJSONObject("language")?.str("script"),
                capitalizedWords = im.optJSONArray("capitalized_words")?.let { words ->
                    (0 until words.length()).map(words::getString)
                }.orEmpty(),
                fullStop = im.str("full_stop") ?: "."
            ).takeIf { hasTypingResources(it, kinds) }?.let {
                val layout = layout(it.layoutId) ?: return@mapNotNull null
                it.copy(direct = layout.input == LayoutInput.DIRECT)
            }
        }
    }

    /** Installed, usable methods, or the independent English keyboard when none are usable. */
    @Synchronized
    fun typingMethods(): List<InputMethodInfo> = withTypingFallback(inputMethods())

    @Synchronized
    fun installedUses(id: String): List<PackInfo> = packs().filter { it.kind == "input_method" && id in it.dependencies }

    @Synchronized
    fun layout(id: String): KeyboardLayout? = layoutCache.getOrPut(id) {
        if (id == BasicEnglish.LAYOUT_ID) return BasicEnglish.layout
        val json = Engine.packJson(id) ?: return null
        KeyboardLayout.fromPackJson(id, JSONObject(json))
    }

    private fun parseInfo(o: JSONObject) = PackInfo(
        id = o.getString("id"),
        kind = o.getString("kind"),
        version = o.getString("version"),
        name = o.getString("name"),
        language = o.str("language"),
        imported = o.getString("id") in importedIds,
        dependencies = o.optJSONArray("dependencies")?.let { array ->
            (0 until array.length()).map { array.getString(it) }
        }.orEmpty()
    )
}

/** org.json returns "null" from optString for JSON nulls; this returns a real null. */
internal fun JSONObject.str(name: String): String? =
    if (isNull(name)) null else optString(name).ifEmpty { null }
