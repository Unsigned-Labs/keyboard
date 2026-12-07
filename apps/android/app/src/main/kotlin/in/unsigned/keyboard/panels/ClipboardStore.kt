package `in`.unsigned.keyboard.panels

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import `in`.unsigned.keyboard.Engine
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors
import `in`.unsigned.keyboard.backup.UserDataGate

internal data class StoredClip(val text: String, val time: Long, val pinned: Boolean)

internal const val PREF_CLIPBOARD_HISTORY = "clipboard_history"
internal const val PREF_CLIPBOARD_CHIP = "clipboard_recent_chip"
/** Unpinned clips are kept for an hour, as Gboard does. */
internal const val CLIP_EXPIRY_MS = 60 * 60 * 1000L
/** How long a new copy is offered as a chip in the suggestion strip. */
internal const val CLIP_CHIP_MS = 60 * 1000L

internal fun Context.clipboardStore() = ClipboardStore(File(noBackupFilesDir, "clipboard-history.json"))

/** Clipboard history in app-private, non-backed-up storage; the list logic lives in the core. */
internal class ClipboardStore(private val file: File) {
    private fun read(): String = if (file.isFile) runCatching { file.readText() }.getOrDefault("") else ""

    private fun write(json: String) {
        synchronized(UserDataGate.lock) {
            val dir = file.parentFile
            if (dir != null && !dir.isDirectory && !dir.mkdirs()) return
            val staged = File.createTempFile("clipboard-", ".tmp", dir)
            try {
                staged.writeText(json)
                if (!staged.renameTo(file)) {
                    staged.copyTo(file, overwrite = true)
                }
            } finally {
                staged.delete()
            }
        }
    }

    fun edit(op: String, text: String = "", now: Long = System.currentTimeMillis()) {
        synchronized(UserDataGate.lock) {
            val before = read()
            val after = Engine.clipboardEdit(before, op, text, now, CLIP_EXPIRY_MS)
            if (after != before) write(after)
        }
    }

    /** Runs [edit] on a dedicated single-thread I/O executor so clipboard listeners never block the UI thread. */
    fun editAsync(op: String, text: String = "", now: Long = System.currentTimeMillis(), onComplete: (() -> Unit)? = null) {
        ioExecutor.execute {
            runCatching { edit(op, text, now) }
            onComplete?.invoke()
        }
    }

    /** Clips matching [query] (all when blank), pinned first, after dropping expired ones. */
    fun clips(query: String = "", now: Long = System.currentTimeMillis()): List<StoredClip> {
        synchronized(UserDataGate.lock) {
            edit("expire", now = now)
            val raw = runCatching { Engine.clipboardSearch(read(), query) }.getOrDefault("[]")
            val json = runCatching { JSONArray(raw) }.getOrElse { return emptyList() }
            return buildList(json.length()) {
                for (i in 0 until json.length()) {
                    val clip = json.optJSONObject(i) ?: continue
                    val text = clip.optString("text", "")
                    if (text.isEmpty()) continue
                    add(StoredClip(text, clip.optLong("time", 0L), clip.optBoolean("pinned", false)))
                }
            }
        }
    }

    /** Erases the history file entirely, pins included. */
    fun erase() {
        synchronized(UserDataGate.lock) {
            if (file.exists()) file.delete()
        }
    }

    companion object {
        private val ioExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "clipboard-store-io").apply { isDaemon = true }
        }
    }
}

/** Whether a copy may be kept or offered: never sensitive clips, private fields or incognito. */
internal fun clipAllowed(sensitive: Boolean, incognito: Boolean, text: CharSequence?): Boolean =
    !sensitive && !incognito && !text.isNullOrBlank()

/** Android 13's sensitive-content flag, also honoured on older versions when apps set it. */
internal fun ClipDescription.isSensitive(): Boolean {
    val extras: PersistableBundle = extras ?: return false
    val key = if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE"
    return extras.getBoolean(key, false)
}

/** Only plain text is kept: images, files and intents are skipped without being opened. */
internal fun ClipData.plainText(): String? = if (itemCount == 0) null else getItemAt(0).text?.toString()
