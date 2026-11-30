package `in`.unsigned.keyboard.settings

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.backup.BackupArchive
import `in`.unsigned.keyboard.backup.BackupCategory
import `in`.unsigned.keyboard.backup.BackupRepository

class BackupDraft : androidx.lifecycle.ViewModel() { var bytes: ByteArray? = null }

/** Local system documents picker only. No storage permission, account, network or cloud API. */
class BackupRestoreFragment : PreferenceFragmentCompat() {
    private val draft get() = androidx.lifecycle.ViewModelProvider(this)[BackupDraft::class.java]
    private var exporting: ByteArray?
        get() = draft.bytes
        set(value) { draft.bytes = value }
    private val create = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val bytes = exporting
        exporting = null
        if (result.resultCode == Activity.RESULT_OK) action {
            requireNotNull(bytes) { "Backup preview was lost; export again" }
            val uri = requireNotNull(result.data?.data)
            requireContext().contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                ?: error("Couldn't write backup")
            // Read back the selected document, not just the bytes supplied to its provider.
            val actual = requireContext().contentResolver.openInputStream(uri)?.use { BackupArchive.readBounded(it) }
            check(actual?.contentEquals(bytes) == true) { "Backup readback failed" }
            toast("Backup saved and verified")
        }
    }
    private val open = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) action {
            val uri = requireNotNull(result.data?.data)
            val bytes = requireContext().contentResolver.openInputStream(uri)?.use { BackupArchive.readBounded(it) }
                ?: error("Couldn't read backup")
            val files = BackupArchive.decode(bytes, requireContext().cacheDir)
            BackupRepository.validate(requireContext(), files)
            val available = BackupCategory.entries.filter { "${it.prefix}/_category" in files }.toSet()
            choose("Restore contents", available, files) { selected ->
                MaterialAlertDialogBuilder(requireContext()).setTitle("Replace selected data?")
                    .setMessage("Selected categories replace current data; unselected categories stay unchanged. Clipboard restores only pins, retaining unpinned history.\n\n" + summary(files, selected))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton("Restore") { _, _ -> action {
                        BackupRepository.restore(requireContext(), files, selected)
                        toast("Selected data restored")
                        // Back-stack Preference objects cache values; rebuild them from committed preferences.
                        requireActivity().recreate()
                    } }.show()
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addPreference(Preference(context).apply {
                title = "Export backup"
                summary = "Choose categories and save a local ZIP. Not encrypted; keep it private. Clipboard pins are never selected by default."
                setOnPreferenceClickListener {
                    choose("Export contents", BackupCategory.entries.toSet()) { selected -> action {
                        val files = BackupRepository.snapshot(requireContext(), selected)
                        MaterialAlertDialogBuilder(requireContext()).setTitle("Backup preview")
                            .setMessage("Not encrypted. Personal words, learned words and clipboard pins can contain private text. No password/incognito session data or unpinned clipboard history is collected.\n\n" + summary(files, selected))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton("Choose file") { _, _ -> action {
                                exporting = BackupArchive.encode(files)
                                create.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                    addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"
                                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                                    putExtra(Intent.EXTRA_TITLE, "unsigned-keyboard-backup.zip")
                                })
                            } }.show()
                    } }
                    true
                }
            })
            addPreference(Preference(context).apply {
                title = "Restore backup"
                summary = "Open a local backup, validate and preview all contents before replacing selected categories. Content-pack ZIPs are imported in Language resources instead."
                setOnPreferenceClickListener {
                    open.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"
                        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    }); true
                }
            })
        }
    }

    private fun choose(title: String, available: Set<BackupCategory>, files: Map<String, ByteArray>? = null, done: (Set<BackupCategory>) -> Unit) {
        val categories = BackupCategory.entries.filter { it in available }
        val selected = categories.filter { it.defaultSelected }.toMutableSet()
        MaterialAlertDialogBuilder(requireContext()).setTitle(title)
            .setMultiChoiceItems(categories.map { category ->
                category.label + if (files == null) "" else " — ${files.keys.count { it.startsWith("${category.prefix}/") && !it.endsWith("/_category") }} files"
            }.toTypedArray(), BooleanArray(categories.size) { categories[it] in selected }) { _, index, checked ->
                if (checked) selected.add(categories[index]) else selected.remove(categories[index])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Continue") { _, _ -> if (selected.isNotEmpty()) done(selected) else toast("Choose at least one category") }
            .show()
    }
    private fun summary(files: Map<String, ByteArray>, categories: Set<BackupCategory>): String = categories.joinToString("\n") { category ->
        val entries = files.filterKeys { it.startsWith("${category.prefix}/") && !it.endsWith("/_category") }
        "${category.label}: ${entries.size} files, ${entries.values.sumOf { it.size.toLong() }} bytes" +
            if (category == BackupCategory.PACKS) "\n" + entries.keys.filter { it.endsWith(".zip") }.joinToString("\n") { it.substringAfter('/') } else ""
    }
    private fun action(block: () -> Unit) {
        try { block() } catch (error: Exception) {
            MaterialAlertDialogBuilder(requireContext()).setTitle("Backup operation failed")
                .setMessage(error.message ?: "Couldn't complete backup operation")
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }
    private fun toast(text: String) = Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()
}
