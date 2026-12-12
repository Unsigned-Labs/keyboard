package `in`.unsigned.keyboard.packs

import android.content.Context
import android.net.Uri
import android.util.Log
import `in`.unsigned.keyboard.Engine
import `in`.unsigned.keyboard.layout.KeyboardLayout
import `in`.unsigned.keyboard.layout.LayoutInput
import `in`.unsigned.keyboard.layout.LayoutRole
import `in`.unsigned.keyboard.registry.PackFacts
import `in`.unsigned.keyboard.theme.KeyboardColorScheme
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A pack as the core lists it. */
data class PackInfo(
    val id: String,
    val kind: String,
    val version: String,
    val name: String,
    val language: String?,
    val imported: Boolean,
    val dependencies: List<String> = emptyList(),
    /** False for the packs every install keeps (QWERTY, symbols, pads, themes, emoji, CLDR data). */
    val removable: Boolean = true,
    val disabled: Boolean = false,
    /** A removed bundled pack that can be restored. */
    val removed: Boolean = false,
    /** An imported pack used instead of the bundled one with the same id. */
    val replacesBundled: Boolean = false,
    val active: Boolean = true,
    /** Why an enabled pack can't be used. */
    val problem: String? = null,
    /** ISO 15924 script code from the manifest (`Latn`, `Deva`). */
    val script: String? = null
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
    val fullStop: String = ".",
    /** The manifest's description. */
    val description: String? = null,
    /** The manifest's typing example, `input → output` or the output alone. */
    val example: String? = null
)

/** What importing a file would do, decided by the core. */
internal data class ImportPlan(
    val revision: Long,
    val bytes: ByteArray,
    val packs: List<PlannedPack>,
    val needsConfirmation: Boolean
)

internal data class PlannedPack(val id: String, val name: String, val version: String, val status: String, val replaces: String?)

/**
 * The app's file IO around the core pack manager: bundled packs from assets/packs (index.json and
 * pack ZIPs written by packtool), imported packs as filesDir/packs/<id>.zip, and the user's removed
 * and switched-off packs in filesDir/packs/state.json. Which packs load, what may be removed or
 * switched off, and what an import does are decided in the core, as on every platform.
 */
object PackRepository {
    private const val ASSET_DIR = "packs"
    private const val STATE_FILE = "state.json"

    private var loaded = false
    private var revision = 0L
    private var defaultInputMethod: String? = null
    private val layoutCache = mutableMapOf<String, KeyboardLayout>()

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (!loaded) reload(context)
    }

    /** Warms pack assets on a background thread so IME startup does not block the main thread. */
    fun preloadAsync(context: Context) {
        if (loaded) return
        val appContext = context.applicationContext
        Thread({ runCatching { ensureLoaded(appContext) } }, "pack-preload").apply { isDaemon = true }.start()
    }

    @Synchronized
    fun reload(context: Context) {
        Engine.reset()
        val index = JSONObject(context.assets.open("$ASSET_DIR/index.json").use { it.readBytes().decodeToString() })
        defaultInputMethod = index.optString("default_input_method").ifEmpty { null }
        val packs = index.getJSONArray("packs")
        for (i in 0 until packs.length()) {
            val entry = packs.getJSONObject(i)
            // The core lists a pack it can't read with its problem; the other packs still load.
            runCatching {
                val bytes = context.assets.open("$ASSET_DIR/${entry.getString("file")}").use { it.readBounded(MAX_PACK_FILE_BYTES) }
                Engine.addBundled(entry.toString(), bytes)
            }.onFailure { Log.w("PackRepository", "Skipped bundled ${entry.optString("file")}", it) }
        }
        for (file in importedFiles(context)) {
            // A damaged import must not stop the keyboard from starting; it stays on disk.
            runCatching { Engine.addImported(file.readBounded()) }
                .onFailure { Log.w("PackRepository", "Skipped ${file.name}", it) }
        }
        val state = stateFile(context)
        if (state.isFile) {
            runCatching { Engine.setState(state.readText()) }
                .onFailure { Log.w("PackRepository", "Ignored $STATE_FILE", it) }
        }
        Engine.rebuild()
        changed()
        loaded = true
    }

    private fun changed() {
        layoutCache.clear()
        revision++
    }

    private fun packDir(context: Context) = File(context.filesDir, ASSET_DIR)
    private fun stateFile(context: Context) = File(packDir(context), STATE_FILE)
    private fun importedFile(context: Context, id: String): File {
        require(ID.matches(id)) { "Invalid pack id" }
        return File(packDir(context), "$id.zip")
    }

    private fun importedFiles(context: Context): List<File> = packDir(context).listFiles().orEmpty()
        .filter { it.isFile && it.extension == "zip" && ID.matches(it.nameWithoutExtension) }
        .sortedBy { it.name }

    private fun File.readBounded(): ByteArray = inputStream().use { it.readBounded(MAX_PACK_FILE_BYTES) }

    /** Write via a temporary file and a same-directory rename, so a file is never half written. */
    private fun writeAtomically(target: File, bytes: ByteArray) {
        val dir = target.parentFile!!
        check(dir.isDirectory || dir.mkdirs()) { "Couldn't create ${dir.name}" }
        val temporary = File.createTempFile("write-", ".tmp", dir)
        try {
            temporary.outputStream().use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            check(temporary.renameTo(target)) { "Couldn't save ${target.name}" }
        } finally {
            temporary.delete()
        }
    }

    private fun saveState(context: Context) = writeAtomically(stateFile(context), Engine.state().encodeToByteArray())

    private fun installJournal(context: Context) = `in`.unsigned.keyboard.backup.RestoreJournal(
        File(context.noBackupFilesDir, "pack-install-journal"), mapOf("packs" to packDir(context)),
        { byteArrayOf() }, {}, { dir ->
            val fd = android.system.Os.open(dir.absolutePath, android.system.OsConstants.O_RDONLY, 0)
            try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
        })

    /** Called before any service reads packs, including after a process dies during a group install. */
    @Synchronized
    internal fun recoverInstalls(context: Context) { installJournal(context).recover() }

    /** Read a file and ask the core what importing it would do, without changing anything. */
    internal fun prepareImport(context: Context, uri: Uri): Result<ImportPlan> = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(MAX_PACK_FILE_BYTES) }
            ?: throw IllegalArgumentException("Couldn't read the file")
        planImport(context, bytes)
    }

    @Synchronized
    internal fun planImport(context: Context, bytes: ByteArray): ImportPlan {
        ensureLoaded(context)
        val plan = JSONObject(Engine.planImport(bytes))
        val packs = plan.getJSONArray("packs").objects().map {
            PlannedPack(it.getString("id"), it.getString("name"), it.getString("version"), it.getString("status"), it.str("replaces"))
        }
        return ImportPlan(revision, bytes, packs, plan.getBoolean("needs_confirmation"))
    }

    @Synchronized
    internal fun install(context: Context, plan: ImportPlan, confirmed: Boolean = false): Result<List<PackInfo>> = runCatching {
        check(plan.revision == revision) { "Packs changed while this file was open; import it again" }
        val ids = JSONArray(Engine.importPacks(plan.bytes, confirmed)).strings()
        try {
            installJournal(context).run {
                for (id in ids) writeAtomically(importedFile(context, id), checkNotNull(Engine.importedBytes(id)))
            }
        } catch (e: Exception) {
            // Keep the engine in step with what is on disk.
            try { recoverInstalls(context) } catch (unrecoverable: Exception) {
                android.os.Process.killProcess(android.os.Process.myPid())
                throw IllegalStateException("Pack install recovery requires restarting the app", unrecoverable)
            }
            reload(context)
            throw e
        }
        changed()
        val planned = plan.packs.mapTo(mutableSetOf()) { it.id }
        packs().filter { it.id in planned }
    }

    /** Remove an imported pack (deleting its file) or hide a removable bundled pack. */
    @Synchronized
    fun remove(context: Context, id: String): Result<Unit> = runCatching {
        ensureLoaded(context)
        val origin = Engine.removePack(id)
        if (origin == "imported") {
            val file = importedFile(context, id)
            check(!file.exists() || file.delete()) { "Couldn't delete $id" }
        }
        saveState(context)
        changed()
    }

    @Synchronized
    fun restore(context: Context, id: String): Result<Unit> = runCatching {
        ensureLoaded(context)
        Engine.restorePack(id)
        saveState(context)
        changed()
    }

    /** Switch a pack off (installed but unused) or on again. */
    @Synchronized
    fun setDisabled(context: Context, id: String, disabled: Boolean): Result<Unit> = runCatching {
        ensureLoaded(context)
        Engine.setDisabled(id, disabled)
        saveState(context)
        changed()
    }

    /** Packs in use that need [id]. */
    @Synchronized
    fun dependents(id: String): List<PackInfo> = JSONArray(Engine.dependents(id)).objects().map(::parseInfo)

    @Synchronized
    fun packs(): List<PackInfo> = JSONArray(Engine.listPacks()).objects().map(::parseInfo)

    /** Input methods whose required packs are in use. Word lists are optional. */
    @Synchronized
    fun inputMethods(): List<InputMethodInfo> = packs().filter { it.kind == "input_method" && it.active }.mapNotNull { info ->
        val pack = JSONObject(Engine.inputMethodJson(info.id) ?: return@mapNotNull null)
        val im = pack.getJSONObject("input_method")
        val layout = layout(im.getString("layout")) ?: return@mapNotNull null
        val facts = PackFacts.parse(JSONObject(Engine.packJson(info.id) ?: return@mapNotNull null))
        InputMethodInfo(
            id = info.id,
            name = im.getString("name"),
            shortLabel = im.str("short_label") ?: im.getString("name").take(2),
            layoutId = im.getString("layout"),
            transliterationId = im.str("transliteration"),
            language = pack.str("language"),
            direct = layout.input == LayoutInput.DIRECT,
            dictionaryId = im.str("dictionary")?.takeIf { id -> Engine.packJson(id)?.let { JSONObject(it).optBoolean("active") } == true },
            script = pack.str("script"),
            capitalizedWords = im.optJSONArray("capitalized_words").strings(),
            fullStop = im.str("full_stop") ?: ".",
            description = facts.description,
            example = facts.inputMethod?.example?.text
        )
    }

    /**
     * Usable methods, or, when every language pack is removed or switched off, plain typing on
     * the letters layout every install keeps.
     */
    @Synchronized
    fun typingMethods(): List<InputMethodInfo> = inputMethods().ifEmpty {
        val keptLetters = packs().firstOrNull { pack ->
            pack.kind == "keyboard_layout" && pack.active && !pack.removable && layout(pack.id)?.role == LayoutRole.LETTERS
        } ?: return@ifEmpty emptyList()
        listOf(InputMethodInfo(FALLBACK_ID, keptLetters.name, "EN", keptLetters.id, null, script = "Latn", fallback = true))
    }

    /** The input method a fresh install starts with (packtool's catalog for Android). */
    @Synchronized
    fun defaultInputMethod(): String? = defaultInputMethod

    @Synchronized
    fun layout(id: String): KeyboardLayout? = layoutCache.getOrPut(id) {
        val json = Engine.layout(id) ?: return null
        KeyboardLayout.fromLayoutJson(id, JSONObject(json))
    }

    /** The layout for a role: symbols pages, number/phone pads, email/URL/password keyboards. */
    @Synchronized
    fun roleLayout(role: LayoutRole): KeyboardLayout? = Engine.layoutForRole(role.id)?.let(::layout)

    /** Exact validated ZIP bytes, used for standard-pack export and hashed image content. */
    @Synchronized
    fun exportPack(context: Context, id: String): ByteArray {
        ensureLoaded(context)
        Engine.importedBytes(id)?.let { return it }
        val index = JSONObject(context.assets.open("$ASSET_DIR/index.json").use { it.readBytes().decodeToString() })
        val entry = index.getJSONArray("packs").objects().single { it.getString("id") == id }
        return context.assets.open("$ASSET_DIR/${entry.getString("file")}").use { it.readBounded(MAX_PACK_FILE_BYTES) }
    }

    @Synchronized
    fun themeData(context: Context, id: String?, dark: Boolean): `in`.unsigned.keyboard.theme.ThemeData {
        ensureLoaded(context)
        val candidates = packs().filter { it.kind == "theme" && it.active }
        val selected = candidates.firstOrNull { it.id == id }
            ?: candidates.first { !it.removable && JSONObject(Engine.packJson(it.id)!!).getJSONObject("theme").getString("appearance") == if (dark) "dark" else "light" }
        val json = JSONObject(Engine.packJson(selected.id)!!).getJSONObject("theme")
        val colors = json.getJSONObject("colors").let { obj -> obj.keys().asSequence().associateWith { obj.getLong(it).toInt() } }
        val background = json.optJSONObject("background")
        val image = background?.getString("image")?.let { path ->
            java.util.zip.ZipInputStream(exportPack(context, selected.id).inputStream()).use { zip ->
                var found: ByteArray? = null
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name == path) { found = zip.readBounded(8 * 1024 * 1024); break }
                }
                checkNotNull(found)
            }
        }
        return `in`.unsigned.keyboard.theme.ThemeData(selected.id, json.getString("appearance") == "dark", colors,
            json.getJSONObject("dimensions").optDouble("keyboard.border.width", 0.0).toFloat(), image,
            background?.getDouble("brightness")?.toFloat() ?: 1f)
    }

    /** The theme pack's colours for light or dark. */
    @Synchronized
    fun colorScheme(dark: Boolean): KeyboardColorScheme? {
        val json = Engine.theme(if (dark) "dark" else "light") ?: return null
        val colors = JSONObject(json).getJSONObject("colors")
        return KeyboardColorScheme.fromTokens(colors.keys().asSequence().associateWith { colors.getLong(it).toInt() })
    }

    private fun parseInfo(o: JSONObject) = PackInfo(
        id = o.getString("id"),
        kind = o.getString("kind"),
        version = o.getString("version"),
        name = o.getString("name"),
        language = o.str("language"),
        imported = o.optString("origin") == "imported",
        dependencies = o.optJSONArray("dependencies").strings(),
        removable = o.optBoolean("removable", true),
        disabled = o.optBoolean("disabled"),
        removed = o.optBoolean("removed"),
        replacesBundled = o.optBoolean("replaces_bundled"),
        active = o.optBoolean("active", true),
        problem = o.str("problem"),
        script = o.str("script")
    )

    private const val FALLBACK_ID = "fallback:latin"
    private val ID = Regex("[a-z0-9_-]+(\\.[a-z0-9_-]+)+")
}

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
private fun JSONArray?.strings() = if (this == null) emptyList() else (0 until length()).map { getString(it) }

/** org.json returns "null" from optString for JSON nulls; this returns a real null. */
internal fun JSONObject.str(name: String): String? =
    if (isNull(name)) null else optString(name).ifEmpty { null }
