package `in`.unsigned.keyboard.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.BuildConfig
import `in`.unsigned.keyboard.packs.PackRepository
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Network belongs to explicit settings actions, never to the IME service or a worker. */
class RegistryFragment : PreferenceFragmentCompat() {
    private val prefs get() = preferenceManager.sharedPreferences!!
    private var client: RegistryClient? = null
    private var job: Job? = null
    private var packs = emptyList<RegistryPack>()
    private var filter = ""
    private var status = "Offline until you choose to connect. No automatic checks."
    private val enabled get() = prefs.getBoolean(CONSENT, false)
    private val origin get() = BuildConfig.REGISTRY_TEST_URL.ifEmpty { RegistryClient.DEFAULT_BASE }
    /** Voice and translation settings open this page for their model kind only. */
    private val kindFilter get() = arguments?.getString(ARG_KIND)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        wrapPreferenceScreenWithHeader(super.onCreateView(inflater, container, savedInstanceState), "Pack registry", "Optional downloads and update checks.")

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        PackRepository.ensureLoaded(requireContext())
        render()
    }

    private fun row(titleText: String, description: String = "", action: (() -> Unit)? = null): Preference = Preference(requireContext()).apply {
        title = titleText; summary = description; isIconSpaceReserved = false
        isSelectable = action != null
        if (action != null) setOnPreferenceClickListener { action(); true }
    }

    private fun render() {
        if (context == null) return
        preferenceScreen.removeAll()
        preferenceScreen.addPreference(SwitchPreferenceCompat(requireContext()).apply {
            key = CONSENT; title = "Allow pack registry access"
            summary = "Off by default. Only Browse, details, downloads and Check updates use the network. Update checks send pack IDs and versions only. No typing data or accounts. Turning off cancels requests; installed packs keep working offline."
            isIconSpaceReserved = false
            setOnPreferenceChangeListener { _, value ->
                prefs.edit().putBoolean(CONSENT, value as Boolean).apply()
                if (!value) { cancel(); packs = emptyList(); status = "Registry access off. Installed packs are unchanged." }
                render(); false
            }
            isChecked = enabled
        })
        preferenceScreen.addPreference(row("Registry", origin + "\nSHA-256 detects corruption, not publisher identity. Review licences and provenance."))
        preferenceScreen.addPreference(row("Status", status).apply { key = "registry_progress" })
        if (!enabled) return
        if (job?.isActive == true) {
            preferenceScreen.addPreference(row("Cancel", "Stop this request; do not install partial downloads") { cancel(); status = "Cancelled. Tap Browse or Check updates to retry."; render() })
            return
        }
        preferenceScreen.addPreference(row("Browse packs", "Fetch catalog now") { browse() })
        preferenceScreen.addPreference(row("Check updates", "Explicit check for installed pack IDs and versions") { updates() })
        preferenceScreen.addPreference(EditTextPreference(requireContext()).apply {
            key = "registry_filter"; title = "Search catalog"; dialogTitle = "Search catalog"; summary = filter.ifEmpty { "Filter downloaded catalog locally by name, ID or language" }
            isPersistent = false; text = filter; isIconSpaceReserved = false
            setOnPreferenceChangeListener { _, value -> filter = value.toString().take(128); render(); true }
        })
        val installed = PackRepository.packs().associateBy { it.id }
        val models = installedModels()
        for (pack in packs.filter { (kindFilter == null || it.kind == kindFilter) && (filter.isBlank() || (it.id + it.name + it.languages.joinToString()).contains(filter, true)) }) {
            if (pack.modelPack) {
                val version = models[pack.id]
                val state = when {
                    version == null -> "Available"
                    version == pack.version -> "Current version ${pack.version}"
                    else -> "Installed $version · registry ${pack.version}"
                }
                preferenceScreen.addPreference(row(pack.name, "$state · ${modelLabel(pack)} · ${pack.languages.joinToString()}\n${pack.license} · ${pack.size / (1024 * 1024)} MiB") { details(pack) })
                continue
            }
            val current = installed[pack.id]
            val state = when {
                current == null -> "Available"
                current.removed -> "Removed locally · restore in Language resources"
                current.version == pack.version -> "Current version ${pack.version}"
                else -> "Installed ${current.version} · registry ${pack.version}"
            } + if (current?.disabled == true) " · disabled" else ""
            preferenceScreen.addPreference(row(pack.name, "$state · ${pack.kind}\n${pack.license} · ${pack.size} bytes") { details(pack) })
        }
    }

    private fun cancel() {
        val transport = client
        job?.cancel(); job = null; client = null
        transport?.cancel()
    }
    override fun onStop() { cancel(); super.onStop() }
    override fun onResume() { super.onResume(); render() }

    private fun <T> request(work: (RegistryClient) -> T, success: (T) -> Unit, retry: () -> Unit) {
        cancel()
        val transport = RegistryClient(origin, BuildConfig.DEBUG && BuildConfig.REGISTRY_TEST_URL.isNotEmpty()) { enabled }
        client = transport
        job = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { work(transport) }
                ensureActive(); check(enabled) { "Registry access is off" }
                status = "Request complete. No background checks."
                job = null; client = null
                success(result)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                status = "Request failed: ${error.message}"
                job = null; client = null
                render()
                if (isAdded && enabled) MaterialAlertDialogBuilder(requireContext()).setTitle("Registry request failed")
                    .setMessage(error.message ?: "Unavailable")
                    .setNegativeButton(android.R.string.cancel, null).setPositiveButton("Retry") { _, _ -> retry() }.show()
            }
            finally { if (client === transport) { client = null; job = null } }
        }
        status = "Connecting…"; render()
    }

    private fun browse() = request({ transport ->
        val result = mutableListOf<RegistryPack>()
        var total: Int
        do {
            val json = JSONObject(transport.getJson("/v1/packs?offset=${result.size}&limit=128" + (kindFilter?.let { "&kind=$it" } ?: "")))
            total = json.getInt("total"); require(total in 0..512)
            val items = json.getJSONArray("packs"); require(items.length() <= 128)
            require(items.length() > 0 || result.size == total) { "Incomplete catalog" }
            for (i in 0 until items.length()) result += RegistryPack.parse(items.getJSONObject(i))
        } while (result.size < total)
        require(result.size == total && result.map { it.id }.distinct().size == total)
        result.toList()
    }, { packs = it; status = "${it.size} catalog packs. Search filters locally."; render() }, ::browse)

    private fun updates() {
        val installed = PackRepository.packs().filterNot { it.removed }.map { Installed(it.id, it.version) } +
            installedModels().map { (id, version) -> Installed(id, version) }
        request({ transport ->
            val found = mutableListOf<RegistryPack>()
            val statuses = mutableMapOf<String, Int>()
            for (batch in installed.chunked(128)) {
                val resources = JSONArray()
                batch.forEach { resources.put(JSONObject().put("id", it.id).put("version", it.version)) }
                val results = JSONObject(transport.checkUpdates(JSONObject().put("resources", resources).toString())).getJSONArray("results")
                require(results.length() == batch.size)
                for (i in batch.indices) {
                    val result = results.getJSONObject(i)
                    require(result.getString("id") == batch[i].id && result.getString("installed_version") == batch[i].version)
                    val value = result.getString("status"); require(value in setOf("current", "update_available", "newer_installed", "not_found"))
                    statuses[value] = (statuses[value] ?: 0) + 1
                    if (!result.isNull("pack")) found += RegistryPack.parse(result.getJSONObject("pack"))
                }
            }
            found.toList() to statuses.entries.sortedBy { it.key }.joinToString { "${it.value} ${it.key.replace('_', ' ')}" }
        }, { (found, message) -> packs = found; status = "Update check: $message. Tap a pack for an explicit download."; render() }, ::updates)
    }

    private data class Installed(val id: String, val version: String)

    private fun details(pack: RegistryPack): Unit = if (pack.modelPack) modelDetails(pack) else request({ transport ->
        RegistryPack.parse(JSONObject(transport.packDetails(pack.id, pack.version))).also {
            require(it.id == pack.id && it.version == pack.version) { "Registry detail identity mismatch" }
        }
    }, { detail ->
        render()
        val current = PackRepository.packs().firstOrNull { it.id == detail.id }
        val message = "${detail.id}\nVersion ${detail.version} · ${detail.kind}\nLanguages: ${detail.languages.joinToString().ifEmpty { "neutral" }}\n${detail.size} bytes\nSHA-256: ${detail.hash}\n\nLicence: ${detail.license}\n${detail.attribution}\n\nDependencies:\n${detail.dependencies.joinToString("\n").ifEmpty { "None" }}\n\nInstalled: ${current?.version ?: "not installed"}. Enable/disable remains in Language resources."
        val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(detail.name).setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
        if (current?.removed == true) {
            dialog.setPositiveButton("Restore included pack") { _, _ ->
                PackRepository.restore(requireContext(), detail.id).onSuccess { status = "Restored included ${current.name} ${current.version}. Check updates explicitly for newer versions." }
                    .onFailure { status = it.message.orEmpty() }
                render()
            }
        } else dialog.setPositiveButton("Download / install") { _, _ -> prepare(detail) }
        if (current?.removable == true && !current.removed) dialog.setNeutralButton("Remove") { _, _ ->
            PackRepository.remove(requireContext(), detail.id).onFailure { error -> status = error.message.orEmpty() }
            render()
        }
        dialog.show()
    }, { details(pack) })

    private fun prepare(pack: RegistryPack): Unit = request({ transport ->
        val installed = PackRepository.packs().associateBy { it.id }
        pack.install.map { (id, version) ->
            RegistryPack.parse(JSONObject(transport.packDetails(id, version))).also {
                require(it.id == id && it.version == version)
                check(installed[id]?.let { old -> old.removed && old.version == version } != true) { "Restore $id in Language resources before installing this group" }
            }
        }.filter { it.id == pack.id || installed[it.id]?.let { old -> old.removed || old.version != it.version } != false }
            .also { require(it.sumOf { p -> p.size.toLong() } <= RegistryClient.MAX_BYTES - 65536) { "Pack group exceeds 32 MiB; install dependencies separately" } }
    }, { plan ->
        render()
        MaterialAlertDialogBuilder(requireContext()).setTitle("Confirm pack download")
            .setMessage(plan.joinToString("\n\n") { "${it.name}\n${it.id} ${it.version} · ${it.size} bytes\n${it.license}\n${it.attribution}" } + "\n\nInstall these packs together, including dependencies. This may replace installed content, including changed content with the same version. Disabled packs stay disabled. SHA-256 is integrity, not authenticated authorship.")
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton("Download and install") { _, _ -> download(plan) }.show()
    }, { prepare(pack) })

    private fun download(plan: List<RegistryPack>): Unit = request({ transport ->
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((index, pack) in plan.withIndex()) {
                var percent = -1
                val bytes = transport.download(pack.id, pack.version, pack.size, pack.hash) { done ->
                    val next = (done.toLong() * 100 / pack.size).toInt()
                    if (next != percent) {
                        percent = next
                        activity?.runOnUiThread { if (client === transport) { status = "Downloading ${index + 1}/${plan.size}: ${pack.name} $next%"; findPreference<Preference>("registry_progress")?.summary = status } }
                    }
                }
                zip.putNextEntry(ZipEntry("${pack.id}.zip")); zip.write(bytes); zip.closeEntry()
            }
        }
        PackRepository.planImport(requireContext(), output.toByteArray()).also { proposed ->
            require(proposed.packs.map { it.id to it.version }.toSet() == plan.map { it.id to it.version }.toSet()) { "Downloaded pack identity/version differs from catalog" }
        }
    }, { import ->
        // The verified whole group is validated before the durable, rollback-capable install.
        check(enabled)
        PackRepository.install(requireContext(), import, confirmed = true).getOrThrow()
        status = "Installed ${import.packs.joinToString { it.name + " " + it.version }}. Packs work offline."
        render()
    }, { download(plan) })

    /** Installed voice and translation models: id -> version. */
    private fun installedModels(): Map<String, String> {
        val context = requireContext()
        return VoiceModels.installed(context).associate { it.id to it.version } +
            TranslationModels.installed(context).associate { it.id to it.version }
    }

    private fun modelLabel(pack: RegistryPack) = if (pack.voiceModel) "voice model" else "translation model"

    private fun modelDetails(pack: RegistryPack): Unit = request({ transport ->
        RegistryPack.parse(JSONObject(transport.packDetails(pack.id, pack.version))).also {
            require(it.id == pack.id && it.version == pack.version && it.kind == pack.kind && it.modelPack) { "Registry detail identity mismatch" }
            require(it.install == listOf(it.id to it.version)) { "Models cannot depend on other packs" }
        }
    }, { detail ->
        render()
        val current = installedModels()[detail.id]
        val privacy = if (detail.voiceModel) "Speech is recognised on this device; audio is never uploaded."
            else "Text is translated on this device; it is never uploaded."
        val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(detail.name)
            .setMessage("${detail.id}\nVersion ${detail.version} · ${modelLabel(detail)}\nLanguages: ${detail.languages.joinToString()}\n${detail.size / (1024 * 1024)} MiB (${detail.size} bytes)\nSHA-256: ${detail.hash}\n\nLicence: ${detail.license}\n${detail.attribution}\n\nInstalled: ${current ?: "not installed"}. $privacy")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Download ${detail.size / (1024 * 1024)} MiB") { _, _ -> downloadModel(detail) }
        if (current != null) dialog.setNeutralButton("Remove") { _, _ ->
            if (detail.voiceModel) VoiceModels.remove(requireContext(), detail.id) else TranslationModels.remove(requireContext(), detail.id)
            render()
        }
        dialog.show()
    }, { modelDetails(pack) })

    /** Streams the model to app-private storage, then the Rust verifier checks it before it is used. */
    private fun downloadModel(pack: RegistryPack) {
        val context = requireContext().applicationContext
        val voice = pack.voiceModel
        request({ transport ->
            if (voice) VoiceModels.clearTemp(context) else TranslationModels.clearTemp(context)
            val target = if (voice) VoiceModels.tempFile(context) else TranslationModels.tempFile(context)
            var percent = -1
            transport.downloadToFile(pack.id, pack.version, pack.size, pack.hash, RegistryPack.maxBytes(pack.kind), target) { done ->
                val next = (done.toLong() * 100 / pack.size).toInt()
                if (next != percent) {
                    percent = next
                    activity?.runOnUiThread { if (client === transport) { status = "Downloading ${pack.name} $next%"; findPreference<Preference>("registry_progress")?.summary = status } }
                }
            }
            check(enabled) { "Registry access is off" }
            if (voice) {
                VoiceModels.install(context, target, pack.id, pack.version).let { it.id to "${it.name} ${it.version}" }
            } else {
                TranslationModels.install(context, target, pack.id, pack.version).let { it.id to "${it.name} ${it.version}" }
            }
        }, { (id, label) ->
            if (voice && prefs.getString(VoiceModels.PREF_MODEL, null) == null) prefs.edit().putString(VoiceModels.PREF_MODEL, id).apply()
            status = "Installed ${modelLabel(pack)} $label. Works offline."
            render()
        }, { downloadModel(pack) })
    }

    companion object {
        private const val CONSENT = "registry_access"
        const val ARG_KIND = "kind"
    }
}
