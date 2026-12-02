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
                "Move your settings to another phone, or keep a copy.",
            ) { requireActivity().onBackPressedDispatcher.onBackPressed() },
        )

        // BACKUP
        content.addSettingsSection(palette, title = "Backup") {
            actionRow(
                label = "Export backup",
                desc = "Choose what to include and save a ZIP. It isn’t encrypted, so keep it private. Clipboard pins are left out unless you pick them.",
                tagKey = "backup_export",
            ) {
                choose("Export contents", BackupCategory.entries.toSet()) { selected ->
                    action {
                        val files = BackupRepository.snapshot(requireContext(), selected)
                        MaterialAlertDialogBuilder(requireContext()).setTitle("Backup preview")
                            .setMessage("Not encrypted. Personal words, learned words and clipboard pins can contain private text. No password/incognito session data or unpinned clipboard history is collected.\n\n" + summary(files, selected))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton("Choose file") { _, _ ->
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
                label = "Restore backup",
                desc = "See everything in a backup before it replaces anything",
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
                label = "Importing a pack?",
                desc = "Pack files go in Packs, not here",
            ) { activity?.showLanguageResources() }
        }

        // ABOUT
        content.addSettingsSection(palette, title = "About") {
            kvRow(
                label = "Version",
                value = "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                tagKey = "version",
            )
            navRow(
                label = "Third-party notices",
                desc = "Unicode emoji data and CLDR annotations",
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
