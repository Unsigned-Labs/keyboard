package `in`.unsigned.keyboard.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.packs.PackRepository

class ThemesFragment : PreferenceFragmentCompat(), RefreshableSettings {
    private var exporting: String? = null
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val id = exporting
        if (uri != null && id != null) runCatching {
            val bytes = PackRepository.exportPack(requireContext(), id)
            requireContext().contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
        }.onFailure { e -> MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.theme_error).setMessage(e.message).setPositiveButton(android.R.string.ok, null).show() }
    }
    override fun onCreatePreferences(state: Bundle?, rootKey: String?) {
        exporting = state?.getString("exporting")
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext());refresh()
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        wrapPreferenceScreenWithHeader(super.onCreateView(inflater, container, savedInstanceState), getString(R.string.settings_themes), "Colours from your packs.")

    override fun onSaveInstanceState(outState: Bundle) { outState.putString("exporting", exporting);super.onSaveInstanceState(outState) }
    override fun onResume() { super.onResume();refresh() }
    override fun refresh() {
        val context = context ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        PackRepository.ensureLoaded(context)
        preferenceScreen.removeAll()
        preferenceScreen.addPreference(Preference(context).apply {
            setTitle(R.string.theme_follow_appearance)
            setOnPreferenceClickListener { prefs.edit().remove("keyboard_theme").apply();true }
            isIconSpaceReserved = false
        })
        preferenceScreen.addPreference(Preference(context).apply {
            setTitle(R.string.theme_create)
            setOnPreferenceClickListener { (requireActivity() as SettingsActivity).showThemeEditor(prefs.getString("keyboard_theme", null));true }
            isIconSpaceReserved = false
        })
        for (pack in PackRepository.packs().filter { it.kind == "theme" && it.active }) {
            preferenceScreen.addPreference(Preference(context).apply {
                key = "theme:${pack.id}";title = pack.name
                summary = if (prefs.getString("keyboard_theme", null) == pack.id) getString(R.string.theme_selected) else pack.id
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    MaterialAlertDialogBuilder(context).setTitle(pack.name)
                        .setItems(arrayOf(getString(R.string.theme_use), getString(R.string.theme_edit_copy), getString(R.string.theme_export))) { _, which ->
                            when (which) {
                                0 -> { prefs.edit().putString("keyboard_theme", pack.id).apply();refresh() }
                                1 -> (requireActivity() as SettingsActivity).showThemeEditor(pack.id)
                                2 -> { exporting = pack.id;export.launch("${pack.id}.zip") }
                            }
                        }.setNegativeButton(android.R.string.cancel, null).show()
                    true
                }
            })
        }
    }
}
