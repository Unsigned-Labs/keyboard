package `in`.unsigned.keyboard.settings

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.packs.PackRepository
import java.util.Locale

class LanguageResourcesFragment : PreferenceFragmentCompat(), RefreshableSettings {
    private val pickPack = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) (activity as? SettingsActivity)?.importPack(uri)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        refresh()
    }

    override fun onResume() {
        super.onResume()
        scrollToSearchTarget()
    }

    override fun refresh() {
        val context = context ?: return
        PackRepository.ensureLoaded(context)
        val all = PackRepository.packs()
        val installed = all.filterNot { it.removed }
        val removed = all.filter { it.removed }
        val availableMethods = PackRepository.inputMethods().mapTo(mutableSetOf()) { it.id }
        preferenceScreen.apply {
            removeAll()
            addPreference(Preference(context).apply {
                summary = getString(R.string.settings_resources_intro)
                isSelectable = false
                isIconSpaceReserved = false
            })
            addPreference(Preference(context).apply {
                key = "pack_import"
                setTitle(R.string.settings_resource_import)
                setSummary(R.string.settings_resource_import_summary)
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    pickPack.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    true
                }
            })
            addPreference(Preference(context).apply {
                title = "Pack registry"
                summary = "Optional downloads and explicit update checks · offline by default"
                isIconSpaceReserved = false
                setOnPreferenceClickListener { (activity as? SettingsActivity)?.showRegistry(); true }
            })
            val installedCategory = PreferenceCategory(context).apply {
                setTitle(R.string.settings_resources_installed)
                isIconSpaceReserved = false
            }
            addPreference(installedCategory)
            if (installed.isEmpty()) {
                installedCategory.addPreference(Preference(context).apply {
                    setSummary(R.string.settings_resources_empty)
                    isSelectable = false
                    isIconSpaceReserved = false
                })
            }
            for (pack in installed.sortedBy(::displayName)) {
                val unavailable = pack.kind == "input_method" && pack.id !in availableMethods
                if (pack.removable) installedCategory.addPreference(SwitchPreferenceCompat(context).apply {
                    key = "pack_enabled:${pack.id}"
                    isPersistent = false
                    title = getString(R.string.settings_resource_enabled, displayName(pack))
                    isChecked = !pack.disabled
                    isIconSpaceReserved = false
                    setOnPreferenceChangeListener { _, enabled ->
                        changeEnabled(pack, enabled as Boolean)
                        false // refresh after the core accepts the change
                    }
                })
                installedCategory.addPreference(Preference(context).apply {
                    key = "pack:${pack.id}"
                    title = displayName(pack)
                    val source = if (pack.imported) R.string.settings_resource_source_imported
                        else R.string.settings_resource_source_included
                    val kind = getString(kindLabel(pack))
                    summary = when {
                        !pack.removable -> getString(R.string.settings_resource_unremovable, kind)
                        pack.disabled -> getString(R.string.settings_resource_disabled, kind)
                        unavailable -> getString(R.string.settings_resource_unavailable, kind)
                        else -> getString(R.string.settings_resource_row_summary, kind, getString(source))
                    }
                    isIconSpaceReserved = false
                    setOnPreferenceClickListener {
                        showInstalled(pack, unavailable)
                        true
                    }
                })
            }
            if (removed.isNotEmpty()) {
                val removedCategory = PreferenceCategory(context).apply {
                    setTitle(R.string.settings_resources_removed)
                    isIconSpaceReserved = false
                }
                addPreference(removedCategory)
                for (pack in removed.sortedBy(::displayName)) {
                    removedCategory.addPreference(Preference(context).apply {
                        key = "pack:${pack.id}"
                        title = displayName(pack)
                        summary = getString(R.string.settings_resource_tap_restore, getString(kindLabel(pack)))
                        isIconSpaceReserved = false
                        setOnPreferenceClickListener {
                            showRestore(pack)
                            true
                        }
                    })
                }
            }
        }
    }

    private fun changeEnabled(pack: PackInfo, enabled: Boolean) {
        val dependents = if (enabled) emptyList() else PackRepository.dependents(pack.id)
        if (dependents.isEmpty()) {
            applyResourceChange { PackRepository.setDisabled(requireContext(), pack.id, !enabled) }
        } else {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_resource_disable_title)
                .setMessage(getString(R.string.settings_resource_disable_dependents, dependents.joinToString(", ", transform = ::displayName)))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.settings_resource_disable) { _, _ ->
                    applyResourceChange { PackRepository.setDisabled(requireContext(), pack.id, true) }
                }.show()
        }
    }

    private fun showInstalled(pack: PackInfo, unavailable: Boolean) {
        val dependents = PackRepository.dependents(pack.id)
        val lines = mutableListOf(description(pack, unavailable))
        pack.problem?.let { lines += it }
        if (dependents.isNotEmpty()) {
            lines += getString(R.string.settings_resource_used_by, dependents.joinToString(", ", transform = ::displayName))
            lines += getString(R.string.settings_resource_required_notice)
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(displayName(pack))
            .setMessage(lines.joinToString("\n\n"))
            .setNeutralButton(R.string.settings_resource_details) { _, _ -> showDetails(pack) }
            .setNegativeButton(android.R.string.cancel, null)
        if (pack.removable) dialog.setPositiveButton(R.string.settings_resource_remove) { _, _ ->
            applyResourceChange { PackRepository.remove(requireContext(), pack.id) }
        }
        dialog.show()
    }

    private fun showRestore(pack: PackInfo) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.settings_resource_restore_title, displayName(pack)))
            .setMessage(R.string.settings_resource_restore_message)
            .setPositiveButton(R.string.settings_resource_restore) { _, _ ->
                applyResourceChange { PackRepository.restore(requireContext(), pack.id) }
            }
            .setNeutralButton(R.string.settings_resource_details) { _, _ -> showDetails(pack) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showDetails(pack: PackInfo) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_resource_details)
            .setMessage(getString(R.string.settings_resource_details_value, pack.id, pack.version))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private inline fun applyResourceChange(action: () -> Result<Unit>) {
        action().onFailure {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_resource_change_error)
                .setMessage(it.message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        refresh()
    }

    private fun displayName(pack: PackInfo) = resourceDisplayName(requireContext(), pack)

    private fun kindLabel(pack: PackInfo): Int = when (pack.kind) {
        "input_method" -> R.string.settings_resource_kind_style
        "keyboard_layout" -> R.string.settings_resource_kind_layout
        "transliteration" -> R.string.settings_resource_kind_phonetic
        "dictionary" -> R.string.settings_resource_kind_dictionary
        else -> R.string.settings_resource_kind_other
    }

    private fun description(pack: PackInfo, unavailable: Boolean): String = getString(when (pack.kind) {
        "input_method" -> if (unavailable) R.string.settings_resource_unavailable_description else R.string.settings_resource_style_description
        "keyboard_layout" -> R.string.settings_resource_layout_description
        "transliteration" -> R.string.settings_resource_phonetic_description
        "dictionary" -> R.string.settings_resource_dictionary_description
        else -> R.string.settings_resources_intro
    })
}
