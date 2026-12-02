package `in`.unsigned.keyboard.voice

import android.content.Context
import android.util.AtomicFile
import `in`.unsigned.keyboard.Engine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** An installed speech_to_text pack: the verified pack ZIP and its stored model.bin region. */
internal data class VoiceModel(
    val id: String, val version: String, val name: String, val languages: List<String>,
    val license: String, val attribution: String, val file: File,
    val offset: Long, val size: Long, val sha256: String, val multilingual: Boolean
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("version", version).put("name", name)
        .put("languages", JSONArray(languages)).put("license", license).put("attribution", attribution)
        .put("file", file.name).put("model_offset", offset).put("model_size", size).put("sha256", sha256)
        .put("multilingual", multilingual)

    companion object {
        /** Parse Engine.speechPack output or an index entry. Fields come from the Rust verifier. */
        fun parse(json: JSONObject, file: File): VoiceModel {
            val languages = json.getJSONArray("languages")
            return VoiceModel(
                json.getString("id"), json.getString("version"), json.getString("name"),
                (0 until languages.length()).map { languages.getString(it) },
                json.getString("license"), if (json.isNull("attribution")) "" else json.optString("attribution"),
                file, json.getLong("model_offset"), json.getLong("model_size"), json.getString("sha256"),
                json.getBoolean("multilingual")
            ).also {
                require(it.offset >= 0 && it.size > 0 && it.sha256.matches(Regex("[0-9a-f]{64}"))) { "Invalid voice model metadata" }
            }
        }
    }
}

/**
 * App-private store of downloaded voice model packs, kept apart from the typing pack store so
 * the typing engine never loads model bytes. Under noBackupFilesDir: models are re-downloadable
 * and never part of backups. Writes happen only from explicit settings actions.
 */
internal object VoiceModels {
    /** Mirrors resource-format's MAX_SPEECH_PACK_BYTES. */
    const val MAX_PACK_BYTES = 192 * 1024 * 1024
    const val PREF_MODEL = "voice_model"
    private const val INDEX = "models.json"
    private val lock = Any()

    fun dir(context: Context) = File(context.noBackupFilesDir, "voice").apply { mkdirs() }

    /** Full streamed verification (every SHA-256 and the GGML header). Never on the main thread. */
    fun verify(file: File): VoiceModel = VoiceModel.parse(JSONObject(Engine.speechPack(file.path)), file)

    /** Installed models from the index; files are re-verified when a voice session opens them. */
    fun installed(context: Context): List<VoiceModel> = synchronized(lock) {
        val dir = dir(context)
        val index = AtomicFile(File(dir, INDEX))
        if (!index.baseFile.exists()) return emptyList()
        runCatching {
            val array = JSONArray(String(index.readFully(), Charsets.UTF_8))
            (0 until array.length()).mapNotNull { i ->
                val json = array.getJSONObject(i)
                val file = File(dir, json.getString("file"))
                if (file.parentFile != dir || !file.isFile) null else VoiceModel.parse(json, file)
            }
        }.getOrDefault(emptyList())
    }

    fun selected(context: Context, preferred: String?): VoiceModel? =
        installed(context).let { all -> all.firstOrNull { it.id == preferred } ?: all.firstOrNull() }

    fun tempFile(context: Context): File = File(dir(context), ".download-${System.nanoTime()}.part")

    /** Remove abandoned partial downloads. */
    fun clearTemp(context: Context) {
        dir(context).listFiles { f -> f.name.startsWith(".download-") }?.forEach { it.delete() }
    }

    /**
     * Verify a completed download and atomically make it the installed version of its id. The
     * pack must be exactly the catalog identity the user confirmed. Returns the installed model.
     */
    fun install(context: Context, download: File, id: String, version: String): VoiceModel = synchronized(lock) {
        try {
            val checked = verify(download)
            require(checked.id == id && checked.version == version) { "Downloaded model identity/version differs from catalog" }
            val dir = dir(context)
            val target = File(dir, "${checked.id}-${checked.version}.zip")
            check(download.renameTo(target)) { "Could not store voice model" }
            val model = checked.copy(file = target)
            val others = installed(context).filter { it.id != id }
            writeIndex(dir, others + model)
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

    private fun writeIndex(dir: File, models: List<VoiceModel>) {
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
