package `in`.unsigned.keyboard.settings

import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.packs.PackRepository
import java.util.Locale

/** Packs screen matching design-reference.html Screen 7 ("Packs"). */
class LanguageResourcesFragment : Fragment(), RefreshableSettings {
    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(requireContext())
    private var scrollView: ScrollView? = null
    private var rootContent: LinearLayout? = null

    private val pickPack = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) (activity as? SettingsActivity)?.importPack(uri)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        val palette = SettingsPalette.of(context)
        val (scroll, content) = createSettingsScrollPage(context, palette)
        scrollView = scroll
        rootContent = content
        refresh()
        return scroll
    }

    override fun onResume() {
        super.onResume()
        refresh()
        scrollView?.let { scroll ->
            rootContent?.let { content -> scrollToSearchTag(scroll, content, arguments?.getString("search_key")) }
        }
    }

    override fun refresh() {
        val context = context ?: return
        val content = rootContent ?: return
        val palette = SettingsPalette.of(context)
        val activity = activity as? SettingsActivity

        PackRepository.ensureLoaded(context)
        val all = PackRepository.packs()
        val installed = all.filterNot { it.removed }
        val removed = all.filter { it.removed }
        val availableMethods = PackRepository.inputMethods().mapTo(mutableSetOf()) { it.id }
        val netEnabled = prefs.getBoolean("registry_access", false)

        content.removeAllViews()
        content.addView(
            createBackHeader(
                context,
                palette,
                getString(R.string.ui_nav_packs),
                "Layouts, rules, word lists and themes. Turn off what you don’t use.",
            ) { requireActivity().onBackPressedDispatcher.onBackPressed() },
        )

        // 2-column Top Action Tiles: Import file (inverted) & Browse registry (outlined)
        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(20), context.dp(16), 0) }
        }
        actionsRow.addView(
            topActionCard(
                palette = palette,
                inverted = true,
                iconRes = R.drawable.ic_ui_upload,
                title = "Import file",
                subtitle = ".zip pack from Pack Studio",
                tagKey = "pack_import",
            ) {
                pickPack.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
        )
        actionsRow.addView(
            topActionCard(
                palette = palette,
                inverted = false,
                iconRes = R.drawable.ic_ui_search,
                title = "Browse registry",
                subtitle = if (netEnabled) "Find packs online" else "Off · turn on in Privacy",
                tagKey = "pack_registry",
            ) {
                activity?.showRegistry()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = context.dp(8)
            },
        )
        content.addView(actionsRow)

        // Imported by you
        val importedPacks = installed.filter { it.imported }.sortedBy(::displayName)
        if (importedPacks.isNotEmpty()) {
            content.addSettingsSection(palette, title = "Imported by you") {
                for (pack in importedPacks) {
                    val unavailable = pack.kind == "input_method" && pack.id !in availableMethods
                    packRow(this, palette, pack, unavailable)
                }
            }
        }

        // Bundled / included packs grouped by language
        val bundled = installed.filterNot { it.imported }
        val langOrder = listOf("as", "bn", "hi", "en")
        val byGroup = bundled.groupBy { pack ->
            val code = pack.language?.lowercase(Locale.ROOT)?.substringBefore('-')
            when {
                code in langOrder -> code!!
                !code.isNullOrBlank() -> code
                else -> "shared"
            }
        }
        val orderedGroupKeys = byGroup.keys.sortedWith(
            compareBy<String>(
                {
                    when {
                        it == "shared" -> Int.MAX_VALUE
                        it in langOrder -> langOrder.indexOf(it)
                        else -> langOrder.size
                    }
                },
                { it },
            ),
        )
        for (groupKey in orderedGroupKeys) {
            val sectionTitle = when (groupKey) {
                "as" -> "Assamese"
                "bn" -> "Bengali"
                "hi" -> "Hindi"
                "en" -> "English"
                "shared" -> "Shared & base"
                else -> Locale.forLanguageTag(groupKey).getDisplayLanguage(resources.configuration.locales[0])
                    .ifBlank { groupKey }
            }
            val groupPacks = byGroup.getValue(groupKey).sortedBy(::displayName)
            content.addSettingsSection(palette, title = sectionTitle) {
                for (pack in groupPacks) {
                    val unavailable = pack.kind == "input_method" && pack.id !in availableMethods
                    packRow(this, palette, pack, unavailable)
                }
            }
        }

        // Removed bundled packs (tap to restore)
        if (removed.isNotEmpty()) {
            content.addSettingsSection(palette, title = getString(R.string.settings_resources_removed)) {
                for (pack in removed.sortedBy(::displayName)) {
                    navRow(
                        label = displayName(pack),
                        desc = getString(R.string.settings_resource_tap_restore, getString(kindLabel(pack))),
                        tagKey = "pack:${pack.id}",
                    ) { showRestore(pack) }
                }
            }
        }

        // MAINTENANCE
        content.addSettingsSection(
            palette,
            title = "Maintenance",
            footer = "Checksums catch damaged files. They don’t prove who made a pack, so check its licence and source first.",
        ) {
            actionRow(
                label = "Check for updates",
                desc = if (netEnabled) "Sends pack IDs and versions only" else "Needs registry access, which is off",
                dimmed = !netEnabled,
                tagKey = "pack_check_updates",
            ) { activity?.showRegistry() }
            actionRow(
                label = "Restore included resources",
                desc = if (removed.isEmpty()) "All included resources are installed"
                else "Bring back ${removed.size} removed included resource(s)",
                tagKey = "pack_restore_all",
            ) {
                if (removed.isEmpty()) {
                    Toast.makeText(context, "All included resources are already installed", Toast.LENGTH_SHORT).show()
                } else {
                    MaterialAlertDialogBuilder(context)
                        .setTitle("Restore included resources?")
                        .setMessage("Restore ${removed.size} removed resource(s) that came with the app.")
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.settings_resource_restore) { _, _ ->
                            var failed: String? = null
                            for (pack in removed) {
                                PackRepository.restore(context, pack.id).onFailure { failed = it.message }
                            }
                            if (failed != null) {
                                MaterialAlertDialogBuilder(context)
                                    .setTitle(R.string.settings_resource_change_error)
                                    .setMessage(failed)
                                    .setPositiveButton(android.R.string.ok, null)
                                    .show()
                            }
                            refresh()
                        }
                        .show()
                }
            }
        }
    }

    private fun packRow(section: SectionBuilder, palette: SettingsPalette, pack: PackInfo, unavailable: Boolean) {
        val context = requireContext()
        val source = if (pack.imported) R.string.settings_resource_source_imported else R.string.settings_resource_source_included
        val kind = getString(kindLabel(pack))
        val desc = when {
            !pack.removable -> getString(R.string.settings_resource_unremovable, kind)
            pack.disabled -> getString(R.string.settings_resource_disabled, kind)
            unavailable -> getString(R.string.settings_resource_unavailable, kind)
            else -> "${getString(source)} · v${pack.version}"
        }
        if (!pack.removable) {
            section.navRow(label = displayName(pack), desc = desc, tagKey = "pack:${pack.id}") {
                showInstalled(pack, unavailable)
            }
            return
        }
        // Removable pack: tapping label opens details/remove dialog; switch toggles enabled state
        val switchView = MonochromeSwitchView(context, palette).apply { checked = !pack.disabled }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(56)
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
            tag = "pack:${pack.id}"
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rippleDrawable(palette.ripple)
                isClickable = true
                isFocusable = true
                addView(TextView(context).apply {
                    text = displayName(pack)
                    setTextColor(palette.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                })
                addView(TextView(context).apply {
                    text = desc
                    setTextColor(palette.inkMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = context.dp(3) }
                })
                setOnClickListener { showInstalled(pack, unavailable) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(14)
            })
            addView(switchView.apply {
                tag = "pack_enabled:${pack.id}"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                contentDescription = getString(R.string.settings_resource_enabled, displayName(pack))
                isClickable = true
                isFocusable = true
                setOnClickListener { changeEnabled(pack, !checked) }
            })
        }
        section.customRow(row)
    }

    private fun topActionCard(
        palette: SettingsPalette,
        inverted: Boolean,
        iconRes: Int,
        title: String,
        subtitle: String,
        tagKey: String,
        onClick: () -> Unit,
    ): LinearLayout {
        val context = requireContext()
        val bg = if (inverted) palette.invertedBg else palette.surface
        val stroke = if (inverted) palette.invertedBg else palette.borderBadge
        val fg = if (inverted) palette.invertedInk else palette.ink
        val sub = if (inverted) palette.invertedMuted else palette.inkMuted
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = context.dp(92)
            setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(14))
            background = rippleDrawable(
                if (inverted) palette.invertedRipple else palette.ripple,
                roundedDrawable(bg, context.dpF(16f), stroke, context.dp(1)),
                context.dpF(16f),
            )
            tag = tagKey
            isClickable = true
            isFocusable = true
            addView(createIconView(context, iconRes, 22, fg))
            addView(TextView(context).apply {
                text = title
                setTextColor(fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(Typeface.SANS_SERIF, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(10) }
            })
            addView(TextView(context).apply {
                text = subtitle
                setTextColor(sub)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(2) }
            })
            setOnClickListener { onClick() }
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
