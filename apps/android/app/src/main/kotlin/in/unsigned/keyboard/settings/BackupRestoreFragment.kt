package `in`.unsigned.keyboard.settings

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.BuildConfig
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.backup.BackupArchive
import `in`.unsigned.keyboard.backup.BackupCategory
import `in`.unsigned.keyboard.backup.BackupRepository

class BackupDraft : androidx.lifecycle.ViewModel() { var bytes: ByteArray? = null }

/** Backup & about screen matching design-reference.html Screen 8 ("Backup & about"). */
class BackupRestoreFragment : Fragment(), RefreshableSettings {
    private val draft get() = androidx.lifecycle.ViewModelProvider(this)[BackupDraft::class.java]
    private var exporting: ByteArray?
        get() = draft.bytes
        set(value) { draft.bytes = value }
    private var scrollView: ScrollView? = null
    private var rootContent: LinearLayout? = null

    private val create = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val bytes = exporting
        exporting = null
        if (result.resultCode == Activity.RESULT_OK) action {
            requireNotNull(bytes) { getString(R.string.backup_preview_lost) }
            val uri = requireNotNull(result.data?.data)
            requireContext().contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                ?: error(getString(R.string.backup_write_failed))
            // Read back the selected document, not just the bytes supplied to its provider.
            val actual = requireContext().contentResolver.openInputStream(uri)?.use { BackupArchive.readBounded(it) }
            check(actual?.contentEquals(bytes) == true) { getString(R.string.backup_readback_failed) }
            toast(getString(R.string.backup_saved_verified))
        }
    }

    private val open = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) action {
            val uri = requireNotNull(result.data?.data)
            val bytes = requireContext().contentResolver.openInputStream(uri)?.use { BackupArchive.readBounded(it) }
                ?: error(getString(R.string.backup_read_failed))
            val files = BackupArchive.decode(bytes, requireContext().cacheDir)
            BackupRepository.validate(requireContext(), files)
            val available = BackupCategory.entries.filter { "${it.prefix}/_category" in files }.toSet()
            choose(getString(R.string.backup_restore_contents), available, files) { selected ->
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_replace_title)
                    .setMessage(getString(R.string.backup_replace_message, summary(files, selected)))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.backup_restore_action) { _, _ -> action {
                        BackupRepository.restore(requireContext(), files, selected)
                        toast(getString(R.string.backup_restored_toast))
                        // Rebuild all screens from committed preferences.
                        requireActivity().recreate()
                    } }.show()
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        val palette = SettingsPalette.of(context)
        val (scroll, content) = createSettingsScrollPage(context, palette)
        scrollView = scroll
        rootContent = content
        render()
        return scroll
    }

    override fun onResume() {
        super.onResume()
        scrollView?.let { scroll ->
            rootContent?.let { content -> scrollToSearchTag(scroll, content, arguments?.getString("search_key")) }
        }
    }

    override fun refresh() {
        if (isAdded) render()
    }

    private fun render() {
        val context = context ?: return
        val content = rootContent ?: return
        val palette = SettingsPalette.of(context)
        val activity = activity as? SettingsActivity

        content.removeAllViews()
        content.addView(
            createBackHeader(
                context,
                palette,
                getString(R.string.ui_nav_backup),
                getString(R.string.backup_subtitle),
            ) { requireActivity().onBackPressedDispatcher.onBackPressed() },
        )

        // BACKUP
        content.addSettingsSection(palette, title = getString(R.string.backup_section)) {
            actionRow(
                label = getString(R.string.backup_export_label),
                desc = getString(R.string.backup_export_desc),
                tagKey = "backup_export",
            ) {
                choose(getString(R.string.backup_export_contents), BackupCategory.entries.toSet()) { selected ->
                    action {
                        val files = BackupRepository.snapshot(requireContext(), selected)
                        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_preview_title)
                            .setMessage(getString(R.string.backup_preview_message, summary(files, selected)))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.backup_choose_file) { _, _ ->
                                action {
                                    exporting = BackupArchive.encode(files)
                                    create.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                        addCategory(Intent.CATEGORY_OPENABLE)
                                        type = "application/zip"
                                        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                                        putExtra(Intent.EXTRA_TITLE, "unsigned-keyboard-backup.zip")
                                    })
                                }
                            }.show()
                    }
                }
            }
            actionRow(
                label = getString(R.string.backup_restore_label),
                desc = getString(R.string.backup_restore_desc),
                tagKey = "backup_restore",
            ) {
                open.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                })
            }
        }

        // Standalone pack import hint card
        content.addSettingsSection(palette) {
            navRow(
                label = getString(R.string.backup_import_pack_label),
                desc = getString(R.string.backup_import_pack_desc),
            ) { activity?.showLanguageResources() }
        }

        // ABOUT
        content.addSettingsSection(palette, title = getString(R.string.backup_section_about)) {
            kvRow(
                label = getString(R.string.backup_version_label),
                value = getString(R.string.backup_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                tagKey = "version",
            )
            navRow(
                label = getString(R.string.backup_notices_label),
                desc = getString(R.string.backup_notices_desc),
                tagKey = "third_party_notices",
            ) {
                val text = resources.openRawResource(R.raw.third_party_notices).bufferedReader().use { it.readText() }
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.settings_notices)
                    .setMessage(text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
    }

    private fun choose(title: String, available: Set<BackupCategory>, files: Map<String, ByteArray>? = null, done: (Set<BackupCategory>) -> Unit) {
        val categories = BackupCategory.entries.filter { it in available }
        val selected = categories.filter { it.defaultSelected }.toMutableSet()
        MaterialAlertDialogBuilder(requireContext()).setTitle(title)
            .setMultiChoiceItems(categories.map { category ->
                if (files == null) category.label else getString(
                    R.string.backup_category_files,
                    category.label,
                    files.keys.count { it.startsWith("${category.prefix}/") && !it.endsWith("/_category") },
                )
            }.toTypedArray(), BooleanArray(categories.size) { categories[it] in selected }) { _, index, checked ->
                if (checked) selected.add(categories[index]) else selected.remove(categories[index])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.backup_continue) { _, _ -> if (selected.isNotEmpty()) done(selected) else toast(getString(R.string.backup_choose_at_least_one)) }
            .show()
    }

    private fun summary(files: Map<String, ByteArray>, categories: Set<BackupCategory>): String = categories.joinToString("\n") { category ->
        val entries = files.filterKeys { it.startsWith("${category.prefix}/") && !it.endsWith("/_category") }
        getString(R.string.backup_summary_line, category.label, entries.size, entries.values.sumOf { it.size.toLong() }) +
            if (category == BackupCategory.PACKS) "\n" + entries.keys.filter { it.endsWith(".zip") }.joinToString("\n") { it.substringAfter('/') } else ""
    }

    private fun action(block: () -> Unit) {
        try { block() } catch (error: Exception) {
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_error_title)
                .setMessage(error.message ?: getString(R.string.backup_error_fallback))
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }

    private fun toast(text: String) = Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()
}
