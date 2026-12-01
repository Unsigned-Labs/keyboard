package `in`.unsigned.keyboard.translate

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import `in`.unsigned.keyboard.Engine
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Where a translation was requested; a result lands only if the editor is still the same. */
internal data class TranslateTarget(val generation: Long, val packageName: String?, val fieldId: Int, val inputType: Int)

/**
 * Translates the panel's text on one worker thread: verifies the installed pack in Rust,
 * loads it once per panel session, processes text in Rust and runs the native engine.
 * Results are delivered on the main thread, only for the newest request. Text and translations
 * are never logged or stored; sentences already translated in this session are cached in memory.
 */
internal class TranslateSession(private val context: Context, private val listener: Listener) {
    sealed class State {
        object Loading : State()
        object Translating : State()
        data class Done(val target: TranslateTarget, val text: String) : State()
        data class Failed(val message: String, val needsModels: Boolean) : State()
    }

    interface Listener { fun onTranslateState(request: Long, state: State) }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "unsigned-translate").apply { priority = Thread.NORM_PRIORITY - 1 } }
    @Volatile private var latest = 0L
    // Worker-thread state.
    private var loaded: Loaded? = null
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 256
    }

    private class Loaded(val model: TranslationModel, val handle: Long)

    /** Translate [text]; supersedes earlier requests (their results are dropped). Returns the request id. */
    fun request(target: TranslateTarget, text: String, pair: LanguagePair): Long {
        val id = ++latest
        worker.execute { run(id, target, text, pair) }
        return id
    }

    /** Drop pending results (editor changed, text cleared). The model stays loaded. */
    fun invalidate() { latest++ }

    /** End the session: drop results, stop native work and free the model. */
    fun release() {
        latest++
        loaded?.let { NativeTranslator.cancel(it.handle) }
        worker.execute { unload() }
    }

    /** The service is gone: release and stop the worker. */
    fun shutdown() {
        release()
        worker.shutdown()
    }

    private fun post(id: Long, state: State) { main.post { if (id == latest) listener.onTranslateState(id, state) } }

    private fun unload() {
        loaded?.let { NativeTranslator.cancel(it.handle); NativeTranslator.close(it.handle) }
        loaded = null
        cache.clear()
    }

    private fun run(id: Long, target: TranslateTarget, text: String, pair: LanguagePair) {
        if (id != latest) return
        val label = "${translateLanguageName(pair.source)} → ${translateLanguageName(pair.target)}"
        try {
            val model = TranslationModels.forDirection(context, pair.source, pair.target)
                ?: return post(id, State.Failed("No model for $label. Download one in Translation settings.", true))
            val handle = ensureLoaded(id, model) ?: return
            if (id != latest) return
            if (text.isBlank()) return post(id, State.Done(target, ""))
            post(id, State.Translating)
            val prepared = JSONObject(Engine.translationPrepare(text, pair.source, pair.target))
            val segments = prepared.getJSONArray("segments")
            val sources = (0 until segments.length()).map { segments.getJSONObject(it).getString("source") }
            val tags = prepared.getString("source_tag") to prepared.getString("target_tag")
            val missing = sources.filter { it.isNotEmpty() && cache["${tags.second}\u0000$it"] == null }.distinct()
            if (missing.isNotEmpty()) {
                val start = SystemClock.elapsedRealtime()
                val raw = NativeTranslator.translate(handle, missing.joinToString("\n").toByteArray(), tags.first, tags.second, BEAM, MAX_TOKENS)
                    ?: return // cancelled
                val outputs = String(raw, Charsets.UTF_8).split('\n')
                if (outputs.size != missing.size) throw IllegalStateException("engine returned ${outputs.size} of ${missing.size} sentences")
                missing.zip(outputs).forEach { (source, output) -> cache["${tags.second}\u0000$source"] = output }
                // Timing only; never text.
                Log.i(TAG, "translated ${missing.size} sentence(s) in ${SystemClock.elapsedRealtime() - start} ms")
            }
            val outputs = sources.map { if (it.isEmpty()) "" else cache["${tags.second}\u0000$it"].orEmpty() }
            val translated = Engine.translationFinish(prepared.toString(), outputs.toTypedArray())
            post(id, State.Done(target, translated))
        } catch (error: OutOfMemoryError) {
            unload()
            post(id, State.Failed("Not enough memory to translate. Close other apps and try again.", false))
        } catch (error: Exception) {
            Log.w(TAG, "translation failed: ${error.javaClass.simpleName}")
            post(id, State.Failed("Translation failed: ${error.message ?: error.javaClass.simpleName}", false))
        }
    }

    /** Verify (every SHA-256) and open the model unless this exact pack is already open. */
    private fun ensureLoaded(id: Long, installed: TranslationModel): Long? {
        loaded?.let { if (it.model.file == installed.file && it.model.sha256 == installed.sha256) return it.handle }
        unload()
        post(id, State.Loading)
        val start = SystemClock.elapsedRealtime()
        val model = try {
            TranslationModels.verify(installed.file).also {
                check(it.id == installed.id && it.sha256 == installed.sha256) { "installed index differs" }
            }
        } catch (error: Exception) {
            post(id, State.Failed("The ${installed.name} model is missing or damaged. Download it again in Translation settings.", true))
            return null
        }
        val names = TranslationModel.ENGINE_FILES.toTypedArray()
        val handle = NativeTranslator.open(
            model.file.path, names, LongArray(names.size) { model.regions.getValue(names[it]).offset },
            LongArray(names.size) { model.regions.getValue(names[it]).size }, threads()
        )
        loaded = Loaded(model.copy(file = File(model.file.path)), handle)
        Log.i(TAG, "model verified and loaded in ${SystemClock.elapsedRealtime() - start} ms")
        return handle
    }

    private fun threads() = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    companion object {
        private const val TAG = "UnsignedTranslate"
        /** Greedy search: per-token cancellation and the lowest latency (FLORES quality in docs/translate.md). */
        const val BEAM = 1
        const val MAX_TOKENS = 256
    }
}
