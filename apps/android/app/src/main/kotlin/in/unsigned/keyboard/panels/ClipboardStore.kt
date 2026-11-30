package `in`.unsigned.keyboard.panels

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import `in`.unsigned.keyboard.Engine
import org.json.JSONArray
import java.io.File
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
            file.parentFile?.let { check(it.isDirectory || it.mkdirs()) }
            val staged = File.createTempFile("clipboard-", ".tmp", file.parentFile)
            try {
                staged.writeText(json)
                check(staged.renameTo(file))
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

    /** Clips matching [query] (all when blank), pinned first, after dropping expired ones. */
    fun clips(query: String = "", now: Long = System.currentTimeMillis()): List<StoredClip> {
        synchronized(UserDataGate.lock) {
            edit("expire", now = now)
            val json = JSONArray(Engine.clipboardSearch(read(), query))
            return (0 until json.length()).map { i ->
                val clip = json.getJSONObject(i)
                StoredClip(clip.getString("text"), clip.getLong("time"), clip.optBoolean("pinned"))
            }
        }
    }

    /** Erases the history file entirely, pins included. */
    fun erase() {
        synchronized(UserDataGate.lock) {
            if (file.exists()) check(file.delete())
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
