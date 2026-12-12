package `in`.unsigned.keyboard.settings

import android.content.Context
import android.content.SharedPreferences
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.registry.RegistryClient
import `in`.unsigned.keyboard.registry.RegistryPack
import `in`.unsigned.keyboard.registry.RegistrySource
import `in`.unsigned.keyboard.translate.TranslationModels
import `in`.unsigned.keyboard.voice.VoiceModels
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Shared registry transport and pack-installation helper used by both RegistryFragment and
 * OnboardingFragment so catalog signature verification (signed registries), anti-rollback
 * timestamps, SHA-256 verification, and atomic bundle installation follow one path.
 */
internal object RegistryInstaller {
    const val PREF_CONSENT = "registry_access"

    private const val PREF_LAST_VERIFIED_CREATED_AT = "registry_last_verified_created_at"

    val source: RegistrySource get() = RegistrySource.current

    fun createClient(consent: () -> Boolean): RegistryClient = source.client(consent)

    /** Fetches the catalog; a signed one must be newer than the last verified signature. */
    fun fetchCatalog(
        prefs: SharedPreferences,
        client: RegistryClient,
    ): RegistryClient.Catalog {
        val catalog = client.fetchCatalog(prefs.getLong(PREF_LAST_VERIFIED_CREATED_AT, 0L))
        catalog.signature?.let { prefs.edit().putLong(PREF_LAST_VERIFIED_CREATED_AT, it.createdAt).apply() }
        return catalog
    }

    fun installedModels(context: Context): Map<String, String> =
        VoiceModels.installed(context).associate { it.id to it.version } +
            TranslationModels.installed(context).associate { it.id to it.version }

    /**
     * Downloads every pack in [bundle] (verifying exact size and SHA-256), packages them into
     * a bundle ZIP, validates exact (id, version) identity with PackRepository.planImport, and
     * installs atomically via PackRepository.install.
     */
    fun downloadAndInstallBundle(
        appContext: Context,
        client: RegistryClient,
        bundle: List<RegistryPack>,
        indexOffset: Int,
        totalDownloads: Int,
        onDownloadProgress: (currentIndex: Int, total: Int, pack: RegistryPack, percent: Int) -> Unit,
        onVerifying: () -> Unit,
        ensureAllowed: () -> Unit,
    ): List<PackInfo> {
        val errMismatch = appContext.getString(R.string.onboarding_err_identity_mismatch)
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((i, pack) in bundle.withIndex()) {
                var lastPercent = -1
                val currentNumber = indexOffset + i + 1
                onDownloadProgress(currentNumber, totalDownloads, pack, 0)
                val bytes = client.download(pack.hash, pack.size) { done ->
                    val next = ((done.toLong() * 100L) / pack.size.coerceAtLeast(1)).toInt().coerceIn(0, 100)
                    if (next != lastPercent) {
                        lastPercent = next
                        onDownloadProgress(currentNumber, totalDownloads, pack, next)
                    }
                }
                zip.putNextEntry(ZipEntry("${pack.id}.zip"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        ensureAllowed()
        onVerifying()
        val proposed = PackRepository.planImport(appContext, output.toByteArray())
        require(proposed.packs.map { it.id to it.version }.toSet() == bundle.map { it.id to it.version }.toSet()) {
            errMismatch
        }
        ensureAllowed()
        return PackInstalls.install(appContext, proposed, confirmed = true).getOrThrow()
    }

    /** What an install is doing, for its progress line. */
    interface Progress {
        fun restoring(name: String)
        fun downloading(number: Int, total: Int, pack: RegistryPack, percent: Int)
        fun verifying()
    }

    /**
     * Carries out [plan] for language setup and the registry page alike: restores included packs,
     * then downloads and installs each bundle and model. [checkActive] throws once the person
     * cancels. Returns how many packs were installed or restored.
     */
    fun installPlan(
        appContext: Context,
        prefs: SharedPreferences,
        client: RegistryClient,
        plan: OnboardingInstallPlan,
        progress: Progress,
        checkActive: () -> Unit,
    ): Int {
        val errOff = appContext.getString(R.string.registry_err_off)
        val ensureAllowed = { check(prefs.getBoolean(PREF_CONSENT, false)) { errOff } }
        var count = 0
        for (id in plan.packsToRestore) {
            checkActive()
            progress.restoring(PackRepository.packs().firstOrNull { it.id == id }?.name ?: id)
            PackInstalls.restore(appContext, id).getOrThrow()
            count++
        }
        val total = plan.totalPacksToDownload
        var offset = 0
        for (bundle in plan.typingBundles) {
            checkActive()
            count += downloadAndInstallBundle(
                appContext, client, bundle, offset, total, progress::downloading, progress::verifying, ensureAllowed,
            ).size
            offset += bundle.size
        }
        for (model in plan.modelPacks) {
            checkActive()
            downloadAndInstallModel(
                appContext, prefs, client, model, offset + 1, total, progress::downloading, progress::verifying, ensureAllowed,
            )
            count++
            offset++
        }
        return count
    }

    /** Streams a voice or translation model pack to app-private storage and verifies it in Rust. */
    fun downloadAndInstallModel(
        appContext: Context,
        prefs: SharedPreferences,
        client: RegistryClient,
        pack: RegistryPack,
        currentNumber: Int,
        totalDownloads: Int,
        onDownloadProgress: (currentIndex: Int, total: Int, pack: RegistryPack, percent: Int) -> Unit,
        onVerifying: () -> Unit,
        ensureAllowed: () -> Unit,
    ): Pair<String, String> {
        val voice = pack.voiceModel
        if (voice) VoiceModels.clearTemp(appContext) else TranslationModels.clearTemp(appContext)
        val target = if (voice) VoiceModels.tempFile(appContext) else TranslationModels.tempFile(appContext)
        var lastPercent = -1
        onDownloadProgress(currentNumber, totalDownloads, pack, 0)
        client.downloadToFile(pack.hash, pack.size, RegistryPack.maxBytes(pack.kind), target) { done ->
            val next = ((done.toLong() * 100L) / pack.size.coerceAtLeast(1)).toInt().coerceIn(0, 100)
            if (next != lastPercent) {
                lastPercent = next
                onDownloadProgress(currentNumber, totalDownloads, pack, next)
            }
        }
        ensureAllowed()
        onVerifying()
        val installed = if (voice) {
            VoiceModels.install(appContext, target, pack.id, pack.version).let { it.id to "${it.name} ${it.version}" }
        } else {
            TranslationModels.install(appContext, target, pack.id, pack.version).let { it.id to "${it.name} ${it.version}" }
        }
        if (voice && prefs.getString(VoiceModels.PREF_MODEL, null) == null) {
            prefs.edit().putString(VoiceModels.PREF_MODEL, installed.first).apply()
        }
        return installed
    }
}
