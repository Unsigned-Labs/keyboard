package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.packs.InputMethodInfo
import `in`.unsigned.keyboard.packs.PackInfo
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

    private val SELECTABLE_KINDS = setOf(
        "input_method",
        "dictionary",
        "emoji_annotations",
        RegistryPack.TRANSLATION,
        RegistryPack.SPEECH,
    )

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

    fun matchesLanguage(language: IndianLanguage, packLanguages: List<String>): Boolean =
        packLanguages.any { raw ->
            val normalized = LanguageDisplay.normalizeCode(raw) ?: return@any false
            normalized in language.allCodes
        }

    fun packStatus(
        pack: RegistryPack,
        installedPacks: Map<String, PackInfo>,
        installedModels: Map<String, String>,
    ): Pair<PackInstallStatus, String?> {
        if (pack.modelPack) {
            val installedVer = installedModels[pack.id] ?: return PackInstallStatus.NOT_INSTALLED to null
            val status = if (RegistryPack.compareSemver(pack.version, installedVer) > 0) {
                PackInstallStatus.UPDATE_AVAILABLE
            } else {
                PackInstallStatus.INSTALLED_CURRENT
            }
            return status to installedVer
        }
        val current = installedPacks[pack.id] ?: return PackInstallStatus.NOT_INSTALLED to null
        if (current.removed) {
            return if (current.version == pack.version) {
                PackInstallStatus.REMOVED_BUNDLED to current.version
            } else {
                PackInstallStatus.NOT_INSTALLED to null
            }
        }
        val status = if (RegistryPack.compareSemver(pack.version, current.version) > 0) {
            PackInstallStatus.UPDATE_AVAILABLE
        } else {
            PackInstallStatus.INSTALLED_CURRENT
        }
        return status to current.version
    }

    /**
     * What each selected language offers: its ways to type, add-on word lists and extras, in
     * INDIAN_LANGUAGES order (unknown codes after, by code). Only catalog data decides the grouping.
     */
    fun languageSetups(
        selectedLanguageCodes: Set<String>,
        allCatalogPacks: List<RegistryPack>,
        installedPacks: Map<String, PackInfo> = emptyMap(),
        installedModels: Map<String, String> = emptyMap(),
    ): List<LanguageSetup> {
        val latest = RegistryPack.latestStable(allCatalogPacks).filter { it.kind in SELECTABLE_KINDS }
        val orderedLanguages = INDIAN_LANGUAGES.filter { it.code in selectedLanguageCodes } +
            selectedLanguageCodes.filter { languageForCode(it) == null }.sorted().map { code ->
                IndianLanguage(
                    code = code,
                    englishName = LanguageDisplay.displayNameForCode(code),
                    nativeName = LanguageDisplay.nativeNameForCode(code),
                )
            }
        return orderedLanguages.map { language ->
            LanguageSetups.forLanguage(language, latest, allCatalogPacks, installedPacks, installedModels)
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
        allCatalogPacks: List<RegistryPack>,
        installedPacks: Map<String, PackInfo> = emptyMap(),
        installedModels: Map<String, String> = emptyMap(),
    ): Long {
        val latestById = RegistryPack.latestStable(allCatalogPacks).associateBy { it.id }
        val counted = HashMap<String, Long>()
        for (id in packIds) {
            val pack = latestById[id] ?: continue
            if (pack.modelPack) {
                if (packStatus(pack, installedPacks, installedModels).first != PackInstallStatus.INSTALLED_CURRENT) {
                    counted[pack.id] = pack.size.toLong()
                }
                continue
            }
            val closure = runCatching { RegistryPack.resolveInstallPlan(pack, allCatalogPacks) }.getOrElse { listOf(pack) }
            for (dep in closure) {
                val existing = installedPacks[dep.id]
                if (existing != null && existing.version == dep.version) continue
                counted[dep.id] = dep.size.toLong()
            }
        }
        return counted.values.sum()
    }

    /**
     * Resolve selected packs into dependency-closed download bundles (<= MAX_BUNDLE_BYTES each),
     * streamed model packs, and offline-restorable bundled packs.
     */
    fun resolveInstallPlan(
        selectedPackIds: Set<String>,
        allCatalogPacks: List<RegistryPack>,
        installedPacks: Map<String, PackInfo> = emptyMap(),
        installedModels: Map<String, String> = emptyMap(),
        maxBundleBytes: Long = MAX_BUNDLE_BYTES,
    ): OnboardingInstallPlan {
        if (selectedPackIds.isEmpty()) {
            return OnboardingInstallPlan(emptyList(), emptyList(), emptyList(), emptySet(), 0, 0L)
        }
        val latestById = RegistryPack.latestStable(allCatalogPacks).associateBy { it.id }
        val selectedPacks = selectedPackIds.mapNotNull { latestById[it] }

        val modelPacks = mutableListOf<RegistryPack>()
        val restoreIds = LinkedHashSet<String>()
        val actionableIds = LinkedHashSet<String>()
        val typingClosures = mutableListOf<List<RegistryPack>>()

        for (pack in selectedPacks) {
            if (pack.modelPack) {
                val (status, _) = packStatus(pack, installedPacks, installedModels)
                if (status != PackInstallStatus.INSTALLED_CURRENT) {
                    require(pack.install == listOf(pack.id to pack.version)) {
                        "Model pack ${pack.id} must not declare external dependencies"
                    }
                    modelPacks += pack
                    actionableIds += pack.id
                }
                continue
            }
            val (topStatus, _) = packStatus(pack, installedPacks, installedModels)
            if (topStatus == PackInstallStatus.INSTALLED_CURRENT) continue

            val closure = RegistryPack.resolveInstallPlan(pack, allCatalogPacks)
            val neededForPack = mutableListOf<RegistryPack>()
            var packHasAction = false
            for (dep in closure) {
                val existing = installedPacks[dep.id]
                when {
                    existing != null && existing.removed && existing.version == dep.version -> {
                        restoreIds += dep.id
                        packHasAction = true
                    }
                    existing != null && !existing.removed && existing.version == dep.version -> {
                        // Already installed and active at exact required version; skip download.
                    }
                    else -> {
                        neededForPack += dep
                        packHasAction = true
                    }
                }
            }
            if (packHasAction) actionableIds += pack.id
            if (neededForPack.isNotEmpty()) {
                val singleSize = neededForPack.sumOf { it.size.toLong() }
                require(singleSize <= maxBundleBytes) {
                    "Selected pack ${pack.name} exceeds maximum bundle size"
                }
                typingClosures += neededForPack
            }
        }

        // Deduplicate packs across closures (keeping highest version if same ID appears twice),
        // then pack closures into dependency-closed bundles <= maxBundleBytes.
        val chosenById = LinkedHashMap<String, RegistryPack>()
        for (closure in typingClosures) {
            for (dep in closure) {
                val prev = chosenById[dep.id]
                if (prev == null || RegistryPack.compareSemver(dep.version, prev.version) > 0) {
                    chosenById[dep.id] = dep
                }
            }
        }
        val bundles = mutableListOf<List<RegistryPack>>()
        val scheduledIds = HashSet<String>()
        var currentBundle = LinkedHashMap<String, RegistryPack>()
        var currentBytes = 0L

        for (closure in typingClosures) {
            val remaining = closure
                .map { chosenById.getValue(it.id) }
                .distinctBy { it.id }
                .filter { it.id !in scheduledIds && it.id !in currentBundle }
            if (remaining.isEmpty()) continue
            val addedBytes = remaining.sumOf { it.size.toLong() }
            if (currentBundle.isNotEmpty() && currentBytes + addedBytes > maxBundleBytes) {
                bundles += currentBundle.values.toList()
                scheduledIds += currentBundle.keys
                currentBundle = LinkedHashMap()
                currentBytes = 0L
            }
            // Re-filter against newly committed scheduledIds
            val toAdd = remaining.filter { it.id !in scheduledIds && it.id !in currentBundle }
            for (dep in toAdd) {
                currentBundle[dep.id] = dep
                currentBytes += dep.size.toLong()
            }
        }
        if (currentBundle.isNotEmpty()) {
            bundles += currentBundle.values.toList()
        }

        val allDownloadedTypingIds = bundles.flatten().map { it.id }.toSet()
        val extraDeps = allDownloadedTypingIds.count { it !in actionableIds }
        val totalBytes = bundles.flatten().sumOf { it.size.toLong() } + modelPacks.sumOf { it.size.toLong() }

        return OnboardingInstallPlan(
            typingBundles = bundles,
            modelPacks = modelPacks.distinctBy { it.id },
            packsToRestore = restoreIds.toList(),
            selectedActionableIds = actionableIds,
            extraDependencyCount = extraDeps,
            totalDownloadBytes = totalBytes,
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
