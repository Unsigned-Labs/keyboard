package `in`.unsigned.keyboard.translate

import android.content.Context
import android.util.AtomicFile
import `in`.unsigned.keyboard.Engine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Region of one engine file inside a translation pack ZIP. */
internal data class FileRegion(val offset: Long, val size: Long)

/**
 * An installed translation pack: the verified pack ZIP and the regions of its engine files.
 * [previewDirections] are its manifest's `translation.preview_directions`.
 */
internal data class TranslationModel(
    val id: String, val version: String, val name: String,
    val sourceLanguages: List<String>, val targetLanguages: List<String>,
    val license: String, val attribution: String, val file: File,
    val regions: Map<String, FileRegion>, val sha256: String,
    val previewDirections: Set<LanguagePair> = emptySet()
) {
    fun offers(source: String, target: String) = source != target && source in sourceLanguages && target in targetLanguages
    fun directions(): List<LanguagePair> = sourceLanguages.flatMap { s -> targetLanguages.filter { it != s }.map { t -> LanguagePair(s, t) } }
    fun isPreview(pair: LanguagePair) = pair in previewDirections

    fun toJson(): JSONObject = JSONObject().put("id", id).put("version", version).put("name", name)
        .put("source_languages", JSONArray(sourceLanguages)).put("target_languages", JSONArray(targetLanguages))
        .put("preview_directions", JSONArray(previewDirections.map { JSONObject().put("source", it.source).put("target", it.target) }))
        .put("license", license).put("attribution", attribution).put("file", file.name).put("sha256", sha256)
        .put("regions", JSONObject().apply { regions.forEach { (name, r) -> put(name, JSONArray(listOf(r.offset, r.size))) } })

    companion object {
        /** Files the native engine reads; mirrors resource-format's translation::ENGINE_FILES. */
        val ENGINE_FILES = listOf("model.bin", "config.json", "source_vocabulary.json", "target_vocabulary.json", "source.spm", "target.spm")

        /** Parse Engine.translationPack output or an index entry. Fields come from the Rust verifier. */
        fun parse(json: JSONObject, file: File): TranslationModel {
            fun strings(name: String) = json.getJSONArray(name).let { a -> (0 until a.length()).map { a.getString(it) } }
            val previews = json.optJSONArray("preview_directions")?.let { a ->
                (0 until a.length()).map { a.getJSONObject(it).let { d -> LanguagePair(d.getString("source"), d.getString("target")) } }.toSet()
            }.orEmpty()
            val regionJson = json.getJSONObject("regions")
            val regions = ENGINE_FILES.associateWith { name ->
                val pair = regionJson.getJSONArray(name)
                FileRegion(pair.getLong(0), pair.getLong(1))
            }
            return TranslationModel(
                json.getString("id"), json.getString("version"), json.getString("name"),
                strings("source_languages"), strings("target_languages"), json.getString("license"),
                if (json.isNull("attribution")) "" else json.optString("attribution"), file, regions, json.getString("sha256"), previews
            ).also {
                require(it.sha256.matches(Regex("[0-9a-f]{64}")) && regions.values.all { r -> r.offset >= 0 && r.size > 0 }) {
                    "Invalid translation model metadata"
                }
            }
        }
    }
}

/**
 * App-private store of downloaded translation model packs, apart from the typing pack store so
 * the typing engine never loads model bytes. Under noBackupFilesDir: models are
 * re-downloadable and never part of backups. Writes happen only from explicit settings actions.
 */
internal object TranslationModels {
    /** Mirrors resource-format's MAX_TRANSLATION_PACK_BYTES. */
    const val MAX_PACK_BYTES = 256 * 1024 * 1024
    private const val INDEX = "models.json"
    private val lock = Any()

    fun dir(context: Context) = File(context.noBackupFilesDir, "translate").apply { mkdirs() }

    /** Full streamed verification (every SHA-256, model header, vocabulary tags). Never on the main thread. */
    fun verify(file: File): TranslationModel = TranslationModel.parse(JSONObject(Engine.translationPack(file.path)), file)

    /** Installed models from the index; files are re-verified when a translation session opens them. */
    fun installed(context: Context): List<TranslationModel> = synchronized(lock) {
        val dir = dir(context)
        val index = AtomicFile(File(dir, INDEX))
        if (!index.baseFile.exists()) return emptyList()
        runCatching {
            val array = JSONArray(String(index.readFully(), Charsets.UTF_8))
            (0 until array.length()).mapNotNull { i ->
                val json = array.getJSONObject(i)
                val file = File(dir, json.getString("file"))
                if (file.parentFile != dir || !file.isFile) null else TranslationModel.parse(json, file)
            }
        }.getOrDefault(emptyList())
    }

    /** The installed model offering [source] -> [target], if any. */
    fun forDirection(context: Context, source: String, target: String): TranslationModel? =
        installed(context).firstOrNull { it.offers(source, target) }

    fun tempFile(context: Context): File = File(dir(context), ".download-${System.nanoTime()}.part")

    fun clearTemp(context: Context) {
        dir(context).listFiles { f -> f.name.startsWith(".download-") }?.forEach { it.delete() }
    }

    /**
     * Verify a completed download and atomically make it the installed version of its id. The
     * pack must be exactly the catalog identity the user confirmed.
     */
    fun install(context: Context, download: File, id: String, version: String): TranslationModel = synchronized(lock) {
        try {
            val checked = verify(download)
            require(checked.id == id && checked.version == version) { "Downloaded model identity/version differs from catalog" }
            val dir = dir(context)
            val target = File(dir, "${checked.id}-${checked.version}.zip")
            check(download.renameTo(target)) { "Could not store translation model" }
            val model = checked.copy(file = target)
            writeIndex(dir, installed(context).filter { it.id != id } + model)
            dir.listFiles { f -> f.name.startsWith("$id-") && f.name.endsWith(".zip") && f != target }?.forEach { it.delete() }
            model
        } finally {
            download.delete()
        }
    }

    fun remove(context: Context, id: String) = synchronized(lock) {
        val dir = dir(context)
        val all = installed(context)
        writeIndex(dir, all.filter { it.id != id })
        all.filter { it.id == id }.forEach { it.file.delete() }
    }

    private fun writeIndex(dir: File, models: List<TranslationModel>) {
        val index = AtomicFile(File(dir, INDEX))
        val stream = index.startWrite()
        try {
            stream.write(JSONArray(models.map { it.toJson() }).toString().toByteArray())
            index.finishWrite(stream)
        } catch (error: Exception) {
            index.failWrite(stream)
            throw error
        }
    }
}
