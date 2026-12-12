package `in`.unsigned.keyboard.settings

import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.registry.CatalogSignature
import `in`.unsigned.keyboard.registry.RegistryClient
import `in`.unsigned.keyboard.registry.RegistryPack
import `in`.unsigned.keyboard.translate.TranslationModels
import `in`.unsigned.keyboard.voice.VoiceModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Registry access, adding languages (the same ways-to-type page as first setup) and updates.
 * Network belongs to explicit settings actions, never to the IME service or a worker.
 */
class RegistryFragment : Fragment() {
    private val controller = RegistryViewController(this)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        controller.onCreateView()

    override fun onStop() { controller.cancel(); super.onStop() }
    override fun onResume() { super.onResume(); controller.render() }

    companion object {
        internal const val CONSENT = RegistryInstaller.PREF_CONSENT
        const val ARG_KIND = "kind"
    }
}

/**
 * The page's state, rendering and requests, kept out of [RegistryFragment] as in onboarding:
 * the Fragment lint checks follow every call from a Fragment and take far too long on this graph.
 */
private class RegistryViewController(private val fragment: RegistryFragment) {
    private val context get() = fragment.context
    private val activity get() = fragment.activity
    private val isAdded get() = fragment.isAdded
    private val resources get() = fragment.resources
    private val lifecycleScope get() = fragment.lifecycleScope
    private val arguments get() = fragment.arguments
    private fun requireContext() = fragment.requireContext()
    private fun requireActivity() = fragment.requireActivity()
    private fun getString(resId: Int): String = fragment.getString(resId)
    private fun getString(resId: Int, vararg formatArgs: Any): String = fragment.getString(resId, *formatArgs)

    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(requireContext())
    private var client: RegistryClient? = null
    private var job: Job? = null
    private var status: String? = null
    private var rootContent: LinearLayout? = null
    private var statusView: TextView? = null
    /** Models (voice and translation settings open this page for their kind) or themes. */
    private var models = emptyList<RegistryPack>()
    private var catalog = emptyList<RegistryPack>()
    private var updates: FoundUpdates? = null
    private val enabled get() = prefs.getBoolean(CONSENT, false)
    private val source get() = RegistryInstaller.source
    private val kindFilter get() = arguments?.getString(RegistryFragment.ARG_KIND)

    /** What an update check found and the install that brings it. */
    private class FoundUpdates(val summary: UpdateSummary, val plan: OnboardingInstallPlan, val packs: List<RegistryPack>)

    fun onCreateView(): View {
        val context = requireContext()
        val (scroll, content) = createSettingsScrollPage(context, SettingsPalette.of(context))
        rootContent = content
        PackRepository.ensureLoaded(context)
        render()
        return scroll
    }

    fun render() {
        val context = context ?: return
        val content = rootContent ?: return
        val palette = SettingsPalette.of(context)
        content.removeAllViews()
        content.addView(
            createBackHeader(context, palette, getString(R.string.registry_title), getString(R.string.registry_subtitle)) {
                requireActivity().onBackPressedDispatcher.onBackPressed()
            },
        )
        content.addSettingsSection(palette, topMarginDp = 20) {
            toggleRow(
                label = getString(R.string.registry_allow_title),
                desc = getString(if (enabled) R.string.registry_allow_on else R.string.registry_allow_off),
                checked = enabled,
                tagKey = CONSENT,
            ) { on ->
                prefs.edit().putBoolean(CONSENT, on).apply()
                if (!on) {
                    cancel(); models = emptyList(); updates = null; status = getString(R.string.registry_status_off)
                }
                render()
            }
            noteRow(
                if (source.signed) getString(R.string.registry_origin_desc, source.origin, CatalogSignature.UNSIGNED_REGISTRY_NPUB_SHORT)
                else getString(R.string.registry_origin_desc_local, source.origin),
            )
            customRow(TextView(context).apply {
                text = status ?: getString(if (enabled) R.string.registry_status_ready else R.string.registry_status_initial)
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setLineSpacing(0f, 1.3f)
                setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
                ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
                statusView = this
            })
        }
        if (!enabled) return
        content.addSettingsSection(palette) {
            if (job?.isActive == true) {
                actionRow(getString(R.string.registry_cancel_title), getString(R.string.registry_cancel_desc)) {
                    cancel(); status = getString(R.string.registry_status_cancelled); render()
                }
            } else {
                val kind = kindFilter
                if (kind == null) {
                    navRow(
                        getString(R.string.onboarding_add_languages_button),
                        getString(R.string.onboarding_home_card_desc),
                        tagKey = "registry_add_languages",
                    ) { (activity as? SettingsActivity)?.showOnboarding() }
                    navRow(getString(R.string.registry_themes_title), getString(R.string.registry_themes_desc), tagKey = "registry_themes") {
                        browseKind(THEME_KIND)
                    }
                } else {
                    navRow(getString(R.string.registry_models_title), getString(R.string.registry_models_desc)) { browseKind(kind) }
                }
                navRow(getString(R.string.registry_updates_title), getString(R.string.registry_updates_desc), tagKey = "registry_updates") {
                    checkUpdates()
                }
            }
        }
        updates?.let { renderUpdates(content, palette, it) }
        if (models.isNotEmpty()) renderModels(content, palette)
    }

    /** The update check in language-setup words: one card per language, then shared packs. */
    private fun renderUpdates(content: LinearLayout, palette: SettingsPalette, found: FoundUpdates) {
        val context = requireContext()
        for (language in found.summary.languages) {
            content.addSettingsSection(palette, title = language.language.englishName) {
                for (way in language.waysToType) noteRow(way.pack.name)
                if (language.moreWords) noteRow(getString(R.string.setup_more_words_title))
                for (extra in language.extras) {
                    noteRow(
                        if (extra.role == PackRole.EMOJI_SEARCH) emojiSearchTitle(context, language.language.englishName, extra.pack.languages)
                        else extra.pack.name,
                    )
                }
            }
        }
        if (found.summary.other.isNotEmpty()) {
            content.addSettingsSection(palette, title = getString(R.string.registry_updates_shared)) {
                for (pack in found.summary.other) noteRow(pack.name)
            }
        }
        val bytes = found.plan.totalDownloadBytes
        val label = if (bytes > 0) {
            getString(R.string.registry_update_all_size, OnboardingState.formatSize(bytes))
        } else {
            getString(R.string.registry_update_all)
        }
        content.addView(
            createPrimaryButton(context, palette, label) { installUpdates(found) }.apply { tag = "registry_update_all" },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(context.dp(16), context.dp(16), context.dp(16), 0)
            },
        )
        content.addView(
            createTechnicalDetails(context, palette) { found.packs },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(context.dp(20), context.dp(8), context.dp(20), 0)
            },
        )
    }

    private fun installedVersion(pack: RegistryPack): String? =
        if (pack.modelPack) RegistryInstaller.installedModels(requireContext())[pack.id]
        else PackRepository.packs().firstOrNull { it.id == pack.id && !it.removed }?.version

    private fun renderModels(content: LinearLayout, palette: SettingsPalette) {
        val title = if (models.first().modelPack) R.string.registry_models_title else R.string.registry_themes_title
        content.addSettingsSection(palette, title = getString(title)) {
            for (pack in models) {
                val version = installedVersion(pack)
                val state = when {
                    version == null -> getString(R.string.registry_state_available)
                    version == pack.version -> getString(R.string.registry_state_current, pack.version)
                    else -> getString(R.string.registry_state_update, version, pack.version)
                }
                val desc = listOfNotNull(pack.description, "${OnboardingState.formatSize(pack.size.toLong())} · $state").joinToString("\n")
                navRow(label = pack.name, desc = desc, tagKey = "registry_pack:${pack.id}") { packDetails(pack) }
            }
        }
    }

    fun cancel() {
        val transport = client
        job?.cancel(); job = null; client = null
        transport?.cancel()
    }

    /** Runs [work] off the main thread; its second argument throws once the person cancels. */
    private fun <T> request(work: (RegistryClient, () -> Unit) -> T, success: (T) -> Unit, retry: () -> Unit) {
        cancel()
        val errOff = getString(R.string.registry_err_off)
        val transport = RegistryInstaller.createClient { enabled }
        client = transport
        job = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { work(transport) { ensureActive() } }
                ensureActive(); check(enabled) { errOff }
                status = getString(R.string.registry_status_complete)
                job = null; client = null
                success(result)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                status = getString(R.string.registry_status_failed, error.message ?: getString(R.string.registry_err_unavailable))
                job = null; client = null
                render()
                if (isAdded && enabled) MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.registry_dialog_failed_title)
                    .setMessage(error.message ?: getString(R.string.registry_err_unavailable))
                    .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.registry_retry) { _, _ -> retry() }.show()
            }
            finally { if (client === transport) { client = null; job = null } }
        }
        status = getString(R.string.registry_status_connecting); render()
    }

    private fun showStatus(text: String) {
        status = text
        statusView?.text = text
    }

    /** Packs of one [kind] that stand on their own: models or themes. */
    private fun browseKind(kind: String): Unit = request({ transport, _ ->
        val all = RegistryInstaller.fetchCatalog(prefs, transport).packs
        all to RegistryPack.latestStable(all).filter { it.kind == kind }.sortedBy { it.name.lowercase(Locale.ROOT) }
    }, { (all, found) ->
        catalog = all
        models = found
        updates = null
        status = resources.getQuantityString(
            if (kind == THEME_KIND) R.plurals.registry_status_themes else R.plurals.registry_status_models,
            found.size,
            found.size,
        )
        render()
    }, { browseKind(kind) })

    private fun installPack(pack: RegistryPack) {
        val appCtx = requireContext().applicationContext
        val sharedPrefs = prefs
        val all = catalog
        request({ transport, checkActive ->
            val plan = OnboardingState.resolveInstallPlan(
                setOf(pack.id), all, PackRepository.packs().associateBy { it.id }, RegistryInstaller.installedModels(appCtx),
            )
            RegistryInstaller.installPlan(appCtx, sharedPrefs, transport, plan, progressLine(appCtx, transport), checkActive)
        }, {
            status = getString(R.string.registry_status_pack_installed, pack.name)
            render()
        }, { installPack(pack) })
    }

    private fun progressLine(appCtx: android.content.Context, transport: RegistryClient) = object : RegistryInstaller.Progress {
        override fun restoring(name: String) = post(appCtx.getString(R.string.onboarding_progress_restoring, name))
        override fun downloading(number: Int, total: Int, pack: RegistryPack, percent: Int) =
            post(appCtx.getString(R.string.onboarding_progress_downloading, number, total, pack.name, percent))
        override fun verifying() = post(appCtx.getString(R.string.onboarding_progress_verifying))
        private fun post(text: String) {
            activity?.runOnUiThread { if (isAdded && client === transport) showStatus(text) }
        }
    }

    private fun checkUpdates() {
        val appCtx = requireContext().applicationContext
        request({ transport, _ ->
            val catalog = RegistryInstaller.fetchCatalog(prefs, transport).packs
            val installedPacks = PackRepository.packs().associateBy { it.id }
            val installedModels = RegistryInstaller.installedModels(appCtx)
            val present = installedPacks.values.filterNot { it.removed }
            val updatedIds = RegistryPack.checkUpdates(present.map { it.id to it.version } + installedModels.toList(), catalog)
                .filter { it.status == RegistryPack.UpdateStatus.UPDATE_AVAILABLE }
                .mapTo(LinkedHashSet()) { it.id }
            val languages = present.mapNotNullTo(LinkedHashSet()) { LanguageDisplay.normalizeCode(it.language) }
            val setups = OnboardingState.languageSetups(languages, catalog, installedPacks, installedModels)
            val plan = OnboardingState.resolveInstallPlan(updatedIds, catalog, installedPacks, installedModels)
            FoundUpdates(LanguageSetups.updates(updatedIds, setups, catalog), plan, plan.typingBundles.flatten() + plan.modelPacks)
        }, { found ->
            updates = found.takeUnless { it.summary.isEmpty }
            models = emptyList()
            val count = found.summary.languages.sumOf { it.waysToType.size + it.extras.size + (if (it.moreWords) 1 else 0) } +
                found.summary.other.size
            status = if (found.summary.isEmpty) {
                getString(R.string.registry_status_up_to_date)
            } else {
                resources.getQuantityString(R.plurals.registry_status_updates, count, count)
            }
            render()
        }, ::checkUpdates)
    }

    private fun installUpdates(found: FoundUpdates) {
        val appCtx = requireContext().applicationContext
        val sharedPrefs = prefs
        request({ transport, checkActive ->
            RegistryInstaller.installPlan(appCtx, sharedPrefs, transport, found.plan, progressLine(appCtx, transport), checkActive)
        }, {
            updates = null
            status = getString(R.string.registry_status_updated)
            render()
        }, { installUpdates(found) })
    }

    private fun modelLabel(pack: RegistryPack) = getString(if (pack.voiceModel) R.string.registry_kind_voice else R.string.registry_kind_translation)

    /** What a model or theme does and whether it's installed, with its files behind Technical details. */
    private fun packDetails(pack: RegistryPack) {
        val context = requireContext()
        if (pack.modelPack) require(pack.install == listOf(pack.id to pack.version)) { getString(R.string.registry_err_model_deps) }
        val current = installedVersion(pack)
        val about = listOfNotNull(
            pack.description,
            current?.let { getString(R.string.registry_installed_version, it) } ?: getString(R.string.registry_not_installed),
            if (!pack.modelPack) null
            else getString(if (pack.voiceModel) R.string.registry_privacy_voice else R.string.registry_privacy_translation),
        ).joinToString("\n\n")
        val packs = runCatching { RegistryPack.resolveInstallPlan(pack, catalog) }.getOrElse { listOf(pack) }
        val details = createTechnicalDetails(context, SettingsPalette.of(context)) { packs }.apply {
            setPadding(context.dp(24), context.dp(4), context.dp(24), 0)
        }
        val dialog = MaterialAlertDialogBuilder(context).setTitle(pack.name)
            .setMessage(about)
            .setView(details)
            .setNegativeButton(android.R.string.cancel, null)
        if (current != pack.version) {
            val bytes = OnboardingState.downloadBytes(
                setOf(pack.id), catalog, PackRepository.packs().associateBy { it.id }, RegistryInstaller.installedModels(context),
            )
            dialog.setPositiveButton(getString(R.string.registry_download_size, OnboardingState.formatSize(bytes))) { _, _ ->
                if (pack.modelPack) downloadModel(pack) else installPack(pack)
            }
        }
        if (current != null && pack.modelPack) dialog.setNeutralButton(R.string.registry_remove) { _, _ ->
            if (pack.voiceModel) VoiceModels.remove(context, pack.id) else TranslationModels.remove(context, pack.id)
            render()
        }
        dialog.show()
    }

    /** Streams the model to app-private storage, then the Rust verifier checks it before it is used. */
    private fun downloadModel(pack: RegistryPack) {
        val appCtx = requireContext().applicationContext
        val sharedPrefs = prefs
        val errOff = getString(R.string.registry_err_off)
        request({ transport, _ ->
            RegistryInstaller.downloadAndInstallModel(
                appContext = appCtx,
                prefs = sharedPrefs,
                client = transport,
                pack = pack,
                currentNumber = 1,
                totalDownloads = 1,
                onDownloadProgress = { _, _, model, percent ->
                    activity?.runOnUiThread {
                        if (isAdded && client === transport) showStatus(appCtx.getString(R.string.registry_downloading_model, model.name, percent))
                    }
                },
                onVerifying = {},
                ensureAllowed = { check(sharedPrefs.getBoolean(CONSENT, false)) { errOff } },
            ).second
        }, { label ->
            status = getString(R.string.registry_status_model_installed, modelLabel(pack), label)
            render()
        }, { downloadModel(pack) })
    }

    companion object {
        const val CONSENT = RegistryInstaller.PREF_CONSENT
        const val THEME_KIND = "theme"
    }
}
