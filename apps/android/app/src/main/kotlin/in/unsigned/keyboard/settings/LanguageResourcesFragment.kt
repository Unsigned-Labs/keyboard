package `in`.unsigned.keyboard.settings

import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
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
    /** Languages whose full file list is open. */
    private val expandedFiles = HashSet<String>()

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
                getString(R.string.packs_page_subtitle),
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
                title = getString(R.string.packs_import_title),
                subtitle = getString(R.string.packs_import_subtitle),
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
                title = getString(R.string.registry_title),
                subtitle = getString(if (netEnabled) R.string.registry_tile_on else R.string.registry_tile_off),
                tagKey = "pack_registry",
            ) {
                activity?.showRegistry()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = context.dp(8)
            },
        )
        content.addView(actionsRow)

        // Installed packs grouped by language A–Z, then shared packs.
        // Roles (way to type, add-on, extra) come from each pack's manifest.
        val languages = LanguageSetups.installed(all, installedPackFacts(all))
        fun groupTitle(code: String): String = when (code) {
            InstalledLanguage.SHARED -> getString(R.string.registry_updates_shared)
            else -> OnboardingState.languageForCode(code)?.displayLabel ?: LanguageDisplay.displayNameForCode(code)
        }
        val ordered = languages.sortedWith(
            compareBy<InstalledLanguage>({ it.code == InstalledLanguage.SHARED }, { groupTitle(it.code).lowercase(Locale.ROOT) }),
        )
        for (language in ordered) {
            if (language.code == InstalledLanguage.SHARED) {
                content.addSettingsSection(palette, title = groupTitle(language.code)) {
                    for (pack in sortedFiles(language.files)) {
                        packRow(this, palette, pack, pack.kind == "input_method" && pack.id !in availableMethods)
                    }
                }
                continue
            }
            content.addView(languageCard(palette, language, groupTitle(language.code), availableMethods))
        }

        // Removed bundled packs (tap to restore)
        if (removed.isNotEmpty()) {
            content.addSettingsSection(palette, title = getString(R.string.settings_resources_removed)) {
                for (pack in removed.sortedBy { it.name }) {
                    navRow(
                        label = pack.name,
                        desc = getString(R.string.settings_resource_tap_restore, getString(kindLabel(pack))),
                        tagKey = "pack:${pack.id}",
                    ) { showRestore(pack) }
                }
            }
        }

        // MAINTENANCE
        content.addSettingsSection(
            palette,
            title = getString(R.string.packs_maintenance),
            footer = getString(R.string.packs_maintenance_footer),
        ) {
            actionRow(
                label = getString(R.string.packs_check_updates),
                desc = getString(if (netEnabled) R.string.packs_check_updates_on else R.string.packs_check_updates_off),
                dimmed = !netEnabled,
                tagKey = "pack_check_updates",
            ) { activity?.showRegistry() }
            actionRow(
                label = getString(R.string.packs_restore_all),
                desc = if (removed.isEmpty()) getString(R.string.packs_restore_all_none)
                else resources.getQuantityString(R.plurals.packs_restore_all_some, removed.size, removed.size),
                tagKey = "pack_restore_all",
            ) {
                if (removed.isEmpty()) {
                    Toast.makeText(context, R.string.packs_restore_all_none, Toast.LENGTH_SHORT).show()
                } else {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.packs_restore_all_title)
                        .setMessage(resources.getQuantityString(R.plurals.packs_restore_all_message, removed.size, removed.size))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.settings_resource_restore) { _, _ ->
                            var failed: String? = null
                            for (pack in removed) {
                                PackInstalls.restore(context, pack.id).onFailure { failed = it.message }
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
            pack.problem != null -> getString(R.string.settings_resource_problem, kind)
            !pack.removable -> getString(R.string.settings_resource_unremovable, kind)
            pack.disabled -> getString(R.string.settings_resource_disabled, kind)
            unavailable -> getString(R.string.settings_resource_unavailable, kind)
            else -> getString(R.string.packs_file_line, kind, getString(source), pack.version)
        }
        if (!pack.removable) {
            section.navRow(label = pack.name, desc = desc, tagKey = "pack:${pack.id}") {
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
                    text = pack.name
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
                contentDescription = getString(R.string.packs_file_enabled, pack.name, kind)
                isClickable = true
                isFocusable = true
                setOnClickListener { changeEnabled(pack, !checked) }
            })
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_ui_delete)
                setColorFilter(palette.inkMuted)
                background = rippleDrawable(palette.ripple, radiusPx = context.dpF(20f))
                scaleType = android.widget.ImageView.ScaleType.CENTER
                contentDescription = getString(R.string.packs_file_delete, pack.name, kind)
                tag = "pack_delete:${pack.id}"
                setOnClickListener { confirmPackRemoval(setOf(pack.id), pack.name) { refresh() } }
            }, LinearLayout.LayoutParams(context.dp(40), context.dp(40)).apply { marginStart = context.dp(6) })
        }
        section.customRow(row)
    }

    private fun sortedFiles(files: List<PackInfo>): List<PackInfo> =
        files.sortedWith(compareBy<PackInfo>({ !it.imported }, { kindOrder(it.kind) }, { it.name }))

    /** One language: its ways to type, extras, "Remove <language>" and the full file list. */
    private fun languageCard(
        palette: SettingsPalette,
        language: InstalledLanguage,
        title: String,
        availableMethods: Set<String>,
    ): LinearLayout {
        val context = requireContext()
        val languageName = OnboardingState.languageForCode(language.code)?.englishName
            ?: LanguageDisplay.displayNameForCode(language.code)
        val added = language.files.filter { it.imported && it.removable }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(palette.surface, context.dpF(16f), palette.border, context.dp(1))
            clipToOutline = true
            tag = "pack_language:${language.code}"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(24), context.dp(16), 0) }
        }

        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(56)
            setPadding(context.dp(16), context.dp(10), context.dp(12), context.dp(10))
            addView(TextView(context).apply {
                text = title
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = SettingsTypography.bold(context)
                ViewCompat.setAccessibilityHeading(this, true)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8) })
            if (added.isNotEmpty()) {
                addView(TextView(context).apply {
                    text = getString(R.string.settings_resource_delete_language, languageName)
                    setTextColor(palette.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = SettingsTypography.bold(context)
                    gravity = Gravity.CENTER
                    minHeight = context.dp(40)
                    setPadding(context.dp(14), context.dp(6), context.dp(14), context.dp(6))
                    background = rippleDrawable(
                        palette.ripple,
                        roundedDrawable(palette.surface, context.dpF(20f), palette.ink, context.dp(1)),
                        context.dpF(20f),
                    )
                    isClickable = true
                    isFocusable = true
                    tag = "pack_remove_language:${language.code}"
                    setOnClickListener {
                        confirmPackRemoval(added.mapTo(LinkedHashSet()) { it.id }, languageName) { refresh() }
                    }
                })
            }
        })

        if (language.waysToType.isNotEmpty()) {
            card.addView(divider(palette))
            card.addView(sectionLabel(palette, getString(R.string.setup_ways_to_type)))
            language.waysToType.forEachIndexed { index, way ->
                if (index > 0) card.addView(divider(palette))
                val info = way.pack.info
                val line = when {
                    info.disabled -> listOfNotNull(
                        way.pack.facts.inputMethod?.example?.text,
                        getString(R.string.packs_way_off),
                    ).joinToString(" · ")
                    info.id !in availableMethods -> getString(R.string.packs_way_unavailable)
                    else -> buildList {
                        if (!info.imported) add(getString(R.string.packs_comes_with_app))
                        way.pack.facts.inputMethod?.example?.let { add(it.text) }
                        if (way.wordSuggestions) {
                            add(getString(if (way.moreWords) R.string.packs_with_more_words else R.string.packs_with_words))
                        }
                    }.joinToString(" · ")
                }
                card.addView(featureRow(palette, listOf(info), info.name, line, info.id !in availableMethods))
            }
        }

        val extras = ArrayList<View>()
        if (language.addOns.isNotEmpty()) {
            // Every add-on word list of the language is one extra, as in language setup.
            val addOns = language.addOns.map { it.pack.info }
            val improves = language.addOns.flatMap { it.extendsWaysToType }.distinctBy { it.info.id }
            val line = when {
                addOns.all { it.disabled } -> getString(R.string.packs_extra_off)
                improves.isEmpty() -> getString(R.string.packs_more_words_unused)
                else -> getString(R.string.packs_more_words_for, context.joinList(improves.map { it.info.name }))
            }
            extras += featureRow(
                palette,
                addOns,
                getString(R.string.setup_more_words_title),
                line,
                unavailable = false,
                removeTitle = getString(R.string.packs_more_words_for_language, languageName),
            )
        }
        for (emoji in language.emojiSearch) {
            val info = emoji.info
            val line = if (info.disabled) getString(R.string.packs_extra_off) else emoji.facts.description
            val title = emojiSearchTitle(requireContext(), languageName, listOfNotNull(info.language))
            extras += featureRow(palette, listOf(info), title, line, unavailable = false)
        }
        if (extras.isNotEmpty()) {
            card.addView(divider(palette))
            card.addView(sectionLabel(palette, getString(R.string.setup_extras)))
            extras.forEachIndexed { index, row ->
                if (index > 0) card.addView(divider(palette))
                card.addView(row)
            }
        }

        OnboardingState.languageForCode(language.code)?.let { known ->
            card.addView(divider(palette))
            card.addView(linkRow(palette, getString(R.string.packs_add_way, languageName)) {
                (activity as? SettingsActivity)?.showOnboarding(languages = listOf(known.code), waysOnly = true)
            })
        }

        // Every file of the language, for people who want the details.
        val files = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (language.code in expandedFiles) View.VISIBLE else View.GONE
        }
        val sortedFiles = sortedFiles(language.files)
        files.addSettingsSection(palette, topMarginDp = 0) {
            for (pack in sortedFiles) {
                packRow(this, palette, pack, pack.kind == "input_method" && pack.id !in availableMethods)
            }
        }
        (files.getChildAt(0)?.layoutParams as? LinearLayout.LayoutParams)?.setMargins(context.dp(12), 0, context.dp(12), context.dp(12))
        card.addView(divider(palette))
        fun filesLabel(open: Boolean) = if (open) getString(R.string.packs_hide_files) else getString(R.string.packs_show_files, sortedFiles.size)
        val toggle = linkRow(palette, filesLabel(language.code in expandedFiles), chevronRotation(language.code in expandedFiles)) {}
        toggle.tag = "pack_files:${language.code}"
        toggle.setOnClickListener {
            val open = language.code !in expandedFiles
            if (open) expandedFiles += language.code else expandedFiles -= language.code
            files.visibility = if (open) View.VISIBLE else View.GONE
            (toggle.getChildAt(0) as? TextView)?.text = filesLabel(open)
            toggle.getChildAt(1)?.rotation = chevronRotation(open)
            toggle.stateDescriptionCompat(open)
        }
        toggle.stateDescriptionCompat(language.code in expandedFiles)
        card.addView(toggle)
        card.addView(files)
        return card
    }

    private fun View.stateDescriptionCompat(expanded: Boolean) {
        ViewCompat.setStateDescription(
            this,
            getString(if (expanded) R.string.packs_files_shown else R.string.packs_files_hidden),
        )
    }

    /**
     * A way to type or an extra: on/off switch, name, one line about it and a delete button. An
     * extra made of several packs switches and deletes them together.
     */
    private fun featureRow(
        palette: SettingsPalette,
        packs: List<PackInfo>,
        title: String,
        line: String?,
        unavailable: Boolean,
        removeTitle: String = title,
    ): LinearLayout {
        val context = requireContext()
        val pack = packs.first()
        val removable = packs.filter { it.removable }
        val off = packs.all { it.disabled }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(64)
            setPadding(context.dp(16), context.dp(12), context.dp(8), context.dp(12))
            tag = "pack:${pack.id}"
            if (removable.isNotEmpty()) {
                addView(MonochromeSwitchView(context, palette).apply {
                    checked = !off
                    tag = "pack_enabled:${pack.id}"
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    contentDescription = getString(R.string.settings_resource_enabled, title)
                    isClickable = true
                    isFocusable = true
                    accessibilityDelegate = object : View.AccessibilityDelegate() {
                        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                            super.onInitializeAccessibilityNodeInfo(host, info)
                            info.className = "android.widget.Switch"
                            info.isCheckable = true
                            info.isChecked = checked
                        }
                    }
                    setOnClickListener { changeEnabled(removable, !checked) }
                }, LinearLayout.LayoutParams(context.dp(52), context.dp(32)).apply { marginEnd = context.dp(14) })
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rippleDrawable(palette.ripple, radiusPx = context.dpF(8f))
                isClickable = true
                isFocusable = true
                addView(TextView(context).apply {
                    text = title
                    setTextColor(palette.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = SettingsTypography.medium(context)
                    alpha = if (off) 0.6f else 1f
                })
                if (!line.isNullOrBlank()) {
                    addView(TextView(context).apply {
                        text = line
                        setTextColor(palette.inkMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        typeface = SettingsTypography.body(context)
                        setLineSpacing(0f, 1.3f)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = context.dp(3) }
                    })
                }
                setOnClickListener {
                    if (packs.size == 1) showInstalled(pack, unavailable) else showGroup(packs, title, line, removeTitle)
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (removable.isNotEmpty()) {
                addView(ImageButton(context).apply {
                    setImageResource(R.drawable.ic_ui_delete)
                    setColorFilter(palette.inkMuted)
                    background = rippleDrawable(palette.ripple, radiusPx = context.dpF(24f))
                    scaleType = android.widget.ImageView.ScaleType.CENTER
                    contentDescription = getString(R.string.settings_resource_delete, removeTitle)
                    tag = "pack_delete:${pack.id}"
                    setOnClickListener { confirmPackRemoval(removable.mapTo(LinkedHashSet()) { it.id }, removeTitle) { refresh() } }
                }, LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply { marginStart = context.dp(4) })
            }
        }
    }

    /** An extra made of several packs: what it does and its files, with Remove for all of them. */
    private fun showGroup(packs: List<PackInfo>, title: String, line: String?, removeTitle: String) {
        val files = packs.joinToString("\n") { getString(R.string.packs_group_file, it.name) }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(listOfNotNull(line, files).joinToString("\n\n"))
            .setNegativeButton(android.R.string.cancel, null)
        val removable = packs.filter { it.removable }
        if (removable.isNotEmpty()) dialog.setPositiveButton(R.string.settings_resource_remove) { _, _ ->
            confirmPackRemoval(removable.mapTo(LinkedHashSet()) { it.id }, removeTitle) { refresh() }
        }
        dialog.show()
    }

    /** The right chevron turned to point down (closed) or up (open). */
    private fun chevronRotation(open: Boolean): Float = if (open) -90f else 90f

    private fun linkRow(palette: SettingsPalette, label: String, chevronRotation: Float = 0f, onClick: () -> Unit): LinearLayout {
        val context = requireContext()
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(52)
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
            background = rippleDrawable(palette.ripple)
            isClickable = true
            isFocusable = true
            addView(TextView(context).apply {
                text = label
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = SettingsTypography.medium(context)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8) })
            addView(createIconView(context, R.drawable.ic_ui_chevron_right, 18, palette.inkMuted).apply {
                rotation = chevronRotation
            })
            setOnClickListener { onClick() }
        }
    }

    private fun divider(palette: SettingsPalette): View = View(requireContext()).apply {
        setBackgroundColor(palette.border)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, requireContext().dp(1))
    }

    private fun sectionLabel(palette: SettingsPalette, label: String): TextView = TextView(requireContext()).apply {
        val context = requireContext()
        text = label.uppercase()
        setTextColor(palette.inkMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = SettingsTypography.mono(context)
        letterSpacing = 0.08f
        ViewCompat.setAccessibilityHeading(this, true)
        setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(2))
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

    private fun changeEnabled(pack: PackInfo, enabled: Boolean) = changeEnabled(listOf(pack), enabled)

    /** Switches [packs] on or off together, first naming what stops working when they go off. */
    private fun changeEnabled(packs: List<PackInfo>, enabled: Boolean) {
        val ids = packs.mapTo(HashSet()) { it.id }
        fun apply(disabled: Boolean) = applyResourceChange {
            runCatching { for (pack in packs) PackRepository.setDisabled(requireContext(), pack.id, disabled).getOrThrow() }
        }
        val dependents = if (enabled) emptyList() else packs.flatMap { PackRepository.dependents(it.id) }
            .filter { it.id !in ids }.distinctBy { it.id }
        if (dependents.isEmpty()) {
            apply(!enabled)
        } else {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_resource_disable_title)
                .setMessage(getString(R.string.settings_resource_disable_dependents, dependents.joinToString(", ", transform = PackInfo::name)))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.settings_resource_disable) { _, _ -> apply(true) }
                .show()
        }
    }

    private fun showInstalled(pack: PackInfo, unavailable: Boolean) {
        val dependents = PackRepository.dependents(pack.id)
        val lines = mutableListOf(description(pack, unavailable))
        pack.problem?.let { lines += it }
        if (dependents.isNotEmpty()) {
            lines += getString(R.string.settings_resource_used_by, dependents.joinToString(", ", transform = PackInfo::name))
            lines += getString(R.string.settings_resource_required_notice)
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(pack.name)
            .setMessage(lines.joinToString("\n\n"))
            .setNeutralButton(R.string.settings_resource_details) { _, _ -> showDetails(pack) }
            .setNegativeButton(android.R.string.cancel, null)
        if (pack.removable) dialog.setPositiveButton(R.string.settings_resource_remove) { _, _ ->
            confirmPackRemoval(setOf(pack.id), pack.name) { refresh() }
        }
        dialog.show()
    }

    private fun showRestore(pack: PackInfo) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.settings_resource_restore_title, pack.name))
            .setMessage(R.string.settings_resource_restore_message)
            .setPositiveButton(R.string.settings_resource_restore) { _, _ ->
                applyResourceChange { PackInstalls.restore(requireContext(), pack.id) }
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

    private fun kindOrder(kind: String): Int = when (kind) {
        "input_method" -> 0
        "keyboard_layout" -> 1
        "transliteration" -> 2
        "dictionary" -> 3
        else -> 4
    }

    private fun kindLabel(pack: PackInfo): Int = PackKinds.label(pack.kind)

    private fun description(pack: PackInfo, unavailable: Boolean): String = getString(when (pack.kind) {
        "input_method" -> if (unavailable) R.string.settings_resource_unavailable_description else R.string.settings_resource_style_description
        "keyboard_layout" -> R.string.settings_resource_layout_description
        "transliteration" -> R.string.settings_resource_phonetic_description
        "dictionary" -> R.string.settings_resource_dictionary_description
        else -> R.string.settings_resources_intro
    })
}
