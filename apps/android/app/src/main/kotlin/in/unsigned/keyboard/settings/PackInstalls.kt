package `in`.unsigned.keyboard.settings

import android.content.Context
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.packs.ImportPlan
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.packs.PackRepository

/**
 * Every way packs reach the device (language setup, the registry page, file import, restoring
 * an included pack) goes through here, so a new way to type is on the globe key right away.
 */
internal object PackInstalls {
    fun install(context: Context, plan: ImportPlan, confirmed: Boolean): Result<List<PackInfo>> {
        val before = presentIds()
        return PackRepository.install(context, plan, confirmed).onSuccess { installed ->
            putOnGlobeKey(context, before, installed)
        }
    }

    fun restore(context: Context, id: String): Result<Unit> {
        val before = presentIds()
        return PackRepository.restore(context, id).onSuccess {
            putOnGlobeKey(context, before, PackRepository.packs().filter { it.id == id })
        }
    }

    private fun presentIds(): Set<String> = PackRepository.packs().filterNot { it.removed }.mapTo(HashSet()) { it.id }

    private fun putOnGlobeKey(context: Context, before: Set<String>, installed: Collection<PackInfo>) {
        val newIds = LanguageSettings.newInputMethodIds(before, installed)
        if (newIds.isEmpty()) return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val merged = LanguageSettings.withNewInputMethods(
            prefs.getStringSet(LanguageSettings.PREF_ENABLED, null),
            PackRepository.typingMethods(),
            newIds,
        ) ?: return
        prefs.edit().putStringSet(LanguageSettings.PREF_ENABLED, merged).apply()
    }
}
