package `in`.unsigned.keyboard.backup

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.Engine
import `in`.unsigned.keyboard.packs.PackRepository
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Recovery runs before any Activity, IME or spell-check service can consume private state. */
class KeyboardApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        synchronized(UserDataGate.lock) { BackupRepository.recover(this) }
        PackRepository.recoverInstalls(this)
    }
}

internal object BackupRepository {
    private fun targets(c: Context) = mapOf(
        "personal" to File(c.noBackupFilesDir, "personal-words"),
        "learned" to File(c.noBackupFilesDir, "learned-words"),
        "packs" to File(c.filesDir, "packs"),
        "pins" to File(c.noBackupFilesDir, "clipboard-history.json"))
    private fun prefs(c: Context) = PreferenceManager.getDefaultSharedPreferences(c)

    private fun journal(c: Context) = RestoreJournal(File(c.noBackupFilesDir, "restore-journal"), targets(c),
        { preferenceSnapshot(prefs(c).all) }, { restoreSnapshot(prefs(c), it); syncDirectory(File(c.applicationInfo.dataDir, "shared_prefs")) }, ::syncDirectory)

    fun recover(c: Context) = journal(c).recover()

    fun snapshot(c: Context, selected: Set<BackupCategory>): Map<String, ByteArray> = synchronized(PackRepository) {
        synchronized(UserDataGate.lock) {
            PackRepository.ensureLoaded(c)
            val files = BackupFiles.capture(targets(c), selected).toMutableMap()
            if (BackupCategory.PREFERENCES in selected) files["preferences/settings.json"] = BackupSettings.encode(prefs(c).all)
            if (BackupCategory.PACKS in selected) files["packs/state.json"] = Engine.state().toByteArray()
            validate(c, files)
            files
        }
    }

    /** Validate EVERY category, including deselected ones, before preview or any live write. */
    fun validate(c: Context, files: Map<String, ByteArray>) = synchronized(PackRepository) {
        BackupData.validate(files)
        if ("packs/_category" in files) {
            PackRepository.ensureLoaded(c)
            val imports = files.filterKeys { it.startsWith("packs/") && it.endsWith(".zip") }
            val infos = JSONArray(Engine.validateRestore(imports.values.toTypedArray(), files.getValue("packs/state.json").decodeToString(throwOnInvalidSequence = true)))
            val expected = (0 until infos.length()).map { "packs/${infos.getJSONObject(it).getString("id")}.zip" }.toSet()
            require(expected == imports.keys) { "Pack filename does not match its id" }
        }
    }

    /** Runs on the main thread: preferences and IME callbacks cannot interleave with application. */
    fun restore(c: Context, files: Map<String, ByteArray>, selected: Set<BackupCategory>) {
        check(Looper.myLooper() == Looper.getMainLooper())
        synchronized(PackRepository) { synchronized(UserDataGate.lock) {
            require(selected.isNotEmpty() && selected.all { "${it.prefix}/_category" in files })
            validate(c, files)
            try {
                journal(c).run {
                    BackupFiles.replace(files, selected, targets(c), ::syncDirectory)
                    if (BackupCategory.PREFERENCES in selected) {
                        val values = BackupSettings.decode(files.getValue("preferences/settings.json"))
                        val editor = prefs(c).edit()
                        BackupSettings.keys.forEach(editor::remove)
                        values.forEach { (key, value) -> put(editor, key, value) }
                        check(editor.commit()) { "Couldn't save restored preferences" }
                        syncDirectory(File(c.applicationInfo.dataDir, "shared_prefs"))
                    }
                }
            } finally {
                // A failed rollback leaves the journal active: fail closed rather than consume partial data.
                try { recover(c) } catch (unrecoverable: Exception) {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    throw IllegalStateException("Restore recovery requires restarting the app", unrecoverable)
                }
                PackRepository.reload(c)
            }
        } }
    }

    private fun put(editor: SharedPreferences.Editor, key: String, value: Any) {
        when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
            is Set<*> -> editor.putStringSet(key, value.map { it as String }.toSet())
            else -> error("Unsupported preference type")
        }
    }
    private fun preferenceSnapshot(values: Map<String, *>): ByteArray {
        val json = JSONObject()
        values.forEach { (key, value) ->
            val type = when (value) { is Boolean -> "boolean"; is Int -> "int"; is Long -> "long"; is Float -> "float"; is String -> "string"; is Set<*> -> "set"; else -> error("Unsupported preference type") }
            json.put(key, JSONObject().put("type", type).put("value", if (value is Set<*>) JSONArray(value.toList()) else value))
        }
        return json.toString().toByteArray()
    }
    private fun restoreSnapshot(prefs: SharedPreferences, bytes: ByteArray) {
        val json = JSONObject(bytes.decodeToString())
        val editor = prefs.edit().clear()
        json.keys().forEach { key ->
            val item = json.getJSONObject(key)
            val value: Any = when (item.getString("type")) {
                "boolean" -> item.getBoolean("value"); "int" -> item.getInt("value"); "long" -> item.getLong("value")
                "float" -> item.getDouble("value").toFloat(); "string" -> item.getString("value")
                "set" -> item.getJSONArray("value").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                else -> error("Invalid journal preference type")
            }
            put(editor, key, value)
        }
        check(editor.commit()) { "Couldn't recover preferences" }
    }
    private fun syncDirectory(dir: File) {
        val fd = Os.open(dir.absolutePath, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }
}
