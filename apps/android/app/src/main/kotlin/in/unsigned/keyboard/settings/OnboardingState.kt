package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.packs.InputMethodInfo
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.registry.RegistryCatalog
import `in`.unsigned.keyboard.registry.RegistryClient
import `in`.unsigned.keyboard.registry.RegistryPack
import java.util.Locale

internal data class IndianLanguage(
    val code: String,
    val englishName: String,
    val nativeName: String,
    val codeAliases: Set<String> = emptySet(),
    val searchAliases: List<String> = emptyList(),
) {
    val allCodes: Set<String> get() = setOf(code) + codeAliases
    val displayLabel: String get() =
        if (nativeName.isNotEmpty() && nativeName != englishName) "$englishName · $nativeName" else englishName
}

internal enum class PackInstallStatus {
    NOT_INSTALLED,
    INSTALLED_CURRENT,
    UPDATE_AVAILABLE,
    REMOVED_BUNDLED,
}

internal data class OnboardingInstallPlan(
    /** Dependency-closed typing/dictionary/emoji pack bundles to download and install atomically. */
    val typingBundles: List<List<RegistryPack>>,
    /** Large model packs (translation / voice) streamed directly to app-private model storage. */
    val modelPacks: List<RegistryPack>,
    /** Removed bundled packs that match the required version and can be restored offline. */
    val packsToRestore: List<String>,
    /** Pack IDs explicitly selected by the user that will be downloaded or restored. */
    val selectedActionableIds: Set<String>,
    /** Extra required dependency packs downloaded automatically alongside selected packs. */
    val extraDependencyCount: Int,
    /** Total bytes to download over the network (typing bundles + model packs). */
    val totalDownloadBytes: Long,
) {
    val totalPacksToDownload: Int get() = typingBundles.sumOf { it.size } + modelPacks.size
    val hasWork: Boolean get() = totalPacksToDownload > 0 || packsToRestore.isNotEmpty()
}

/** Pure JVM-testable onboarding rules, Indian language catalog, pack matching and install planning. */
internal object OnboardingState {
    const val PREF_ONBOARDING_COMPLETED = "onboarding_completed"
    const val MAX_BUNDLE_BYTES: Long = RegistryClient.MAX_BYTES.toLong() - 65536L

    /** Indian languages offered in onboarding, generated from tools/data/indian/languages.json. */
    val INDIAN_LANGUAGES: List<IndianLanguage> = IndianLanguageData.languages

    private val byCode: Map<String, IndianLanguage> = buildMap {
        for (lang in INDIAN_LANGUAGES) {
            for (c in lang.allCodes) put(c, lang)
        }
    }

    fun languageForCode(code: String): IndianLanguage? {
        val normalized = LanguageDisplay.normalizeCode(code) ?: return null
        return byCode[normalized]
    }

    /** True if the user already has at least one non-English, non-fallback typing style installed. */
    fun hasNonEnglishLanguageInstalled(installedMethods: List<InputMethodInfo>): Boolean =
        installedMethods.any { method ->
            !method.fallback && LanguageDisplay.normalizeCode(method.language)?.let { it != "en" } == true
        }

    /**
     * Whether SettingsActivity should open onboarding on cold start instead of Home.
     * Returns false when onboarding was already completed, when a non-English language is already
     * installed, or when launched via an import or page deep link.
     */
    fun shouldShowOnboarding(
        onboardingCompleted: Boolean,
        installedMethods: List<InputMethodInfo>,
        isImportIntent: Boolean,
        hasDeepLinkPage: Boolean,
    ): Boolean {
        if (onboardingCompleted || isImportIntent || hasDeepLinkPage) return false
        if (hasNonEnglishLanguageInstalled(installedMethods)) return false
        return true
    }

    /** Returns normalized primary codes of languages currently installed (excluding fallback). */
    fun installedLanguageCodes(installedMethods: List<InputMethodInfo>): Set<String> =
        installedMethods.asSequence()
            .filterNot { it.fallback }
            .mapNotNull { LanguageDisplay.normalizeCode(it.language) }
            .toSet()

    fun isLanguageInstalled(language: IndianLanguage, installedCodes: Set<String>): Boolean =
        language.allCodes.any { it in installedCodes }

    /** Case-insensitive search across codes and every name in [LanguageNames]. */
    fun filterLanguages(
        query: String,
        languages: List<IndianLanguage> = INDIAN_LANGUAGES,
    ): List<IndianLanguage> {
        if (query.isBlank()) return languages
        return languages.filter { LanguageNames.matches(it, query) }
    }

    /** Installed packs that aren't removed, and installed models, as the catalog compares them. */
    fun installedRefs(
        installedPacks: Map<String, PackInfo>,
        installedModels: Map<String, String>,
    ): List<RegistryCatalog.Installed> =
        installedPacks.values.filterNot { it.removed }.map { RegistryCatalog.Installed(it.id, it.version) } +
            installedModels.map { (id, version) -> RegistryCatalog.Installed(id, version) }

    /** A planned pack that is a removed bundled pack of the same version, so it is restored offline. */
    private fun restorable(pack: RegistryPack, installedPacks: Map<String, PackInfo>): Boolean =
        installedPacks[pack.id]?.let { it.removed && it.version == pack.version } == true

    /**
     * What each selected language offers: its ways to type, add-on word lists and extras, in
     * INDIAN_LANGUAGES order (unknown codes after, by code). The core groups the catalog.
     */
    fun languageSetups(
        selectedLanguageCodes: Set<String>,
        catalog: RegistryCatalog,
        installedPacks: Map<String, PackInfo> = emptyMap(),
        installedModels: Map<String, String> = emptyMap(),
    ): List<LanguageSetup> {
        val orderedLanguages = INDIAN_LANGUAGES.filter { it.code in selectedLanguageCodes } +
            selectedLanguageCodes.filter { languageForCode(it) == null }.sorted().map { code ->
                IndianLanguage(
                    code = code,
                    englishName = LanguageDisplay.displayNameForCode(code),
                    nativeName = LanguageDisplay.nativeNameForCode(code),
                )
            }
        return orderedLanguages.map { language ->
            LanguageSetups.forLanguage(language, catalog, installedPacks, installedModels)
        }
    }

    /** Pack IDs to install for the whole selection: see [LanguageSetup.installIds]. */
    fun installSelection(
        setups: List<LanguageSetup>,
        selectedPackIds: Set<String>,
        moreWordsLanguages: Set<String>,
    ): Set<String> = setups.flatMapTo(LinkedHashSet()) { setup ->
        setup.installIds(selectedPackIds, setup.language.code in moreWordsLanguages)
    }

    /** Items the person ticked across [setups], for the Install button: see [LanguageSetup.pickedCount]. */
    fun pickedCount(
        setups: List<LanguageSetup>,
        selectedPackIds: Set<String>,
        moreWordsLanguages: Set<String>,
    ): Int = setups.sumOf { it.pickedCount(selectedPackIds, it.language.code in moreWordsLanguages) }

    /**
     * Bytes to download for [packIds] and every pack they bring, counting each pack once and
     * skipping packs already installed at the required version or restorable offline.
     */
    fun downloadBytes(
        packIds: Collection<String>,
        catalog: RegistryCatalog,
        installedPacks: Map<String, PackInfo> = emptyMap(),
        installedModels: Map<String, String> = emptyMap(),
    ): Long = catalog.installPlan(packIds.filter { it in catalog.latestById }, installedRefs(installedPacks, installedModels))
        .filterNot { restorable(it, installedPacks) }
        .sumOf { it.size.toLong() }

    /**
     * Splits the core's install plan for the selected packs into dependency-closed download
     * bundles (<= MAX_BUNDLE_BYTES each), streamed model packs and offline-restorable bundled packs.
     */
    fun resolveInstallPlan(
        selectedPackIds: Set<String>,
        catalog: RegistryCatalog?,
        installedPacks: Map<String, PackInfo> = emptyMap(),
        installedModels: Map<String, String> = emptyMap(),
        maxBundleBytes: Long = MAX_BUNDLE_BYTES,
    ): OnboardingInstallPlan {
        val selected = selectedPackIds.filter { catalog != null && it in catalog.latestById }
        if (catalog == null || selected.isEmpty()) {
            return OnboardingInstallPlan(emptyList(), emptyList(), emptyList(), emptySet(), 0, 0L)
        }
        val installed = installedRefs(installedPacks, installedModels)
        val plan = catalog.installPlan(selected, installed).associateBy { it.id }
        val modelPacks = plan.values.filter { it.modelPack }
        for (model in modelPacks) {
            require(model.install == listOf(model.id to model.version)) {
                "Model pack ${model.id} must not declare external dependencies"
            }
        }
        val restoreIds = plan.values.filter { !it.modelPack && restorable(it, installedPacks) }.map { it.id }
        val actionableIds = LinkedHashSet<String>()
        val bundles = mutableListOf<List<RegistryPack>>()
        val scheduled = HashSet<String>()
        var currentBundle = LinkedHashMap<String, RegistryPack>()
        var currentBytes = 0L
        for (id in selected) {
            // This pack's own closure in its install order, at the versions the merged plan chose.
            val order = catalog.latestById.getValue(id).install.map { it.first }
            val closure = catalog.installPlan(listOf(id), installed).mapNotNull { plan[it.id] }.sortedBy { order.indexOf(it.id) }
            if (closure.isNotEmpty()) actionableIds += id
            val needed = closure.filter { !it.modelPack && it.id !in restoreIds }
            require(needed.sumOf { it.size.toLong() } <= maxBundleBytes) {
                "Selected pack ${catalog.latestById.getValue(id).name} exceeds maximum bundle size"
            }
            val remaining = needed.filter { it.id !in scheduled && it.id !in currentBundle }
            if (remaining.isEmpty()) continue
            val addedBytes = remaining.sumOf { it.size.toLong() }
            if (currentBundle.isNotEmpty() && currentBytes + addedBytes > maxBundleBytes) {
                bundles += currentBundle.values.toList()
                scheduled += currentBundle.keys
                currentBundle = LinkedHashMap()
                currentBytes = 0L
            }
            for (dep in remaining) {
                currentBundle[dep.id] = dep
                currentBytes += dep.size.toLong()
            }
        }
        if (currentBundle.isNotEmpty()) bundles += currentBundle.values.toList()

        val typing = bundles.flatten()
        return OnboardingInstallPlan(
            typingBundles = bundles,
            modelPacks = modelPacks,
            packsToRestore = restoreIds,
            selectedActionableIds = actionableIds,
            extraDependencyCount = typing.count { it.id !in actionableIds },
            totalDownloadBytes = typing.sumOf { it.size.toLong() } + modelPacks.sumOf { it.size.toLong() },
        )
    }

    /** Human-readable byte size formatting for pack badges and summary bars. */
    fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${(bytes + 512L) / 1024L} KB"
        bytes < 10L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        else -> "${(bytes + 512L * 1024L) / (1024L * 1024L)} MB"
    }
}
