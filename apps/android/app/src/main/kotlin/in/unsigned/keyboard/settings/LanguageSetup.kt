package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.registry.PackFacts
import `in`.unsigned.keyboard.registry.RegistryPack
import java.util.Locale

/**
 * What a pack is to the person setting up a language, decided only from its kind and manifest
 * or catalog fields, never from its ID or name.
 */
internal enum class PackRole {
    /** An `input_method`: one way to type the language, bringing its own word list. */
    WAY_TO_TYPE,
    /** A word list with `dictionary.extends`: extra words for the word list it extends. */
    MORE_WORDS,
    /** `emoji_annotations`: find emoji by their names in the language. */
    EMOJI_SEARCH,
    TRANSLATION,
    VOICE,
    /** Anything else (base word lists, layouts, rules): installed with the ways to type that name it. */
    PART,
    ;

    companion object {
        fun of(kind: String, facts: PackFacts): PackRole = when (kind) {
            "input_method" -> WAY_TO_TYPE
            "dictionary" -> if (facts.extends != null) MORE_WORDS else PART
            "emoji_annotations" -> EMOJI_SEARCH
            RegistryPack.TRANSLATION -> TRANSLATION
            RegistryPack.SPEECH -> VOICE
            else -> PART
        }

        fun of(pack: RegistryPack): PackRole = of(pack.kind, pack.facts)
    }
}

/** One catalog pack offered while adding a language. */
internal data class SetupOption(
    val pack: RegistryPack,
    val status: PackInstallStatus,
    val installedVersion: String?,
    /** Bytes still to download for this pack and the packs it brings that aren't installed yet. */
    val downloadBytes: Long,
) {
    val role: PackRole get() = PackRole.of(pack)
    /** Up to date on this device: shown checked, disabled and "Installed". */
    val installed: Boolean get() = status == PackInstallStatus.INSTALLED_CURRENT
    /** On the device in some version, so its word list counts for "More word suggestions". */
    val onDevice: Boolean get() = status == PackInstallStatus.INSTALLED_CURRENT || status == PackInstallStatus.UPDATE_AVAILABLE
    val hasWordSuggestions: Boolean get() = pack.inputMethod?.dictionary != null
}

/** State of a language's "More word suggestions" switch. */
internal enum class MoreWordsState {
    /** No add-on word list in the catalog extends a word list of this language's ways to type. */
    NONE,
    /** No selected or installed way to type has word suggestions, so the add-ons would do nothing. */
    INACTIVE,
    /** Every add-on for the selected and installed ways to type is already installed. */
    INSTALLED,
    AVAILABLE,
}

/** Everything offered for one language: ways to type, add-on word lists and extras. */
internal data class LanguageSetup(
    val language: IndianLanguage,
    /** Ways to type, by name. Empty means the language can't be typed yet. */
    val waysToType: List<SetupOption>,
    /** Add-on word lists extending the word list of one of [waysToType]. */
    val addOns: List<SetupOption>,
    /** Emoji search, translation and voice packs, by role then name. */
    val extras: List<SetupOption>,
) {
    val canType: Boolean get() = waysToType.isNotEmpty()
    val options: List<SetupOption> get() = waysToType + addOns + extras

    /** Add-ons that extend the word list of a way to type that is selected or on the device. */
    fun applicableAddOns(selectedIds: Set<String>): List<SetupOption> {
        val bases = waysToType
            .filter { it.pack.id in selectedIds || it.onDevice }
            .mapNotNullTo(HashSet()) { it.pack.inputMethod?.dictionary }
        return addOns.filter { it.pack.extends in bases }
    }

    /** Ways to type, picked or on the device, whose word list gains words from add-ons not yet installed. */
    fun moreWordsFor(selectedIds: Set<String>): List<SetupOption> {
        val bases = applicableAddOns(selectedIds).filterNot { it.installed }.mapNotNullTo(HashSet()) { it.pack.extends }
        return waysToType.filter { (it.pack.id in selectedIds || it.onDevice) && it.pack.inputMethod?.dictionary in bases }
    }

    fun moreWordsState(selectedIds: Set<String>): MoreWordsState {
        if (addOns.isEmpty()) return MoreWordsState.NONE
        val applicable = applicableAddOns(selectedIds)
        return when {
            applicable.isEmpty() -> MoreWordsState.INACTIVE
            applicable.all { it.installed } -> MoreWordsState.INSTALLED
            else -> MoreWordsState.AVAILABLE
        }
    }

    /**
     * Pack IDs to install for this language: the selected ways to type and extras, plus, when
     * [moreWords] is on, every applicable add-on not yet installed.
     */
    fun installIds(selectedIds: Set<String>, moreWords: Boolean): Set<String> {
        val ids = LinkedHashSet<String>()
        (waysToType + extras).filter { it.pack.id in selectedIds && !it.installed }.mapTo(ids) { it.pack.id }
        if (moreWords) applicableAddOns(selectedIds).filterNot { it.installed }.mapTo(ids) { it.pack.id }
        return ids
    }

    /** Items ticked for install: each way to type and extra, and the "More word suggestions" switch as one. */
    fun pickedCount(selectedIds: Set<String>, moreWords: Boolean): Int {
        val packs = (waysToType + extras).count { it.pack.id in selectedIds && !it.installed }
        val addOns = if (moreWords && applicableAddOns(selectedIds).any { !it.installed }) 1 else 0
        return packs + addOns
    }

    fun summary(selectedIds: Set<String>, moreWords: Boolean): LanguageSelectionSummary {
        val chosen = installIds(selectedIds, moreWords)
        return LanguageSelectionSummary(
            language = language,
            waysToType = waysToType.count { it.pack.id in chosen },
            moreWords = addOns.any { it.pack.id in chosen },
            emojiSearch = extras.any { it.role == PackRole.EMOJI_SEARCH && it.pack.id in chosen },
            otherExtras = extras.filter { it.role != PackRole.EMOJI_SEARCH && it.pack.id in chosen }.map { it.pack.name },
        )
    }
}

internal data class LanguageSelectionSummary(
    val language: IndianLanguage,
    val waysToType: Int,
    val moreWords: Boolean,
    val emojiSearch: Boolean,
    val otherExtras: List<String>,
) {
    val isEmpty: Boolean get() = waysToType == 0 && !moreWords && !emojiSearch && otherExtras.isEmpty()
}

/** An installed pack with the facts read from its manifest. */
internal data class InstalledPackFacts(val info: PackInfo, val facts: PackFacts) {
    val role: PackRole get() = PackRole.of(info.kind, facts)
}

/** An installed way to type and what it currently brings. */
internal data class InstalledWayToType(
    val pack: InstalledPackFacts,
    /** Its word list is installed and switched on. */
    val wordSuggestions: Boolean,
    /** An installed, switched-on add-on extends its word list. */
    val moreWords: Boolean,
)

/** An installed add-on word list and the ways to type whose word list it extends. */
internal data class InstalledAddOn(val pack: InstalledPackFacts, val extendsWaysToType: List<InstalledPackFacts>)

/** One language on the Packs page, shaped like language setup from installed manifests. */
internal data class InstalledLanguage(
    /** Primary language subtag, or [SHARED] for packs without a language. */
    val code: String,
    val waysToType: List<InstalledWayToType>,
    val addOns: List<InstalledAddOn>,
    val emojiSearch: List<InstalledPackFacts>,
    /** Every installed pack of the language, for the expert file list. */
    val files: List<PackInfo>,
) {
    companion object {
        const val SHARED = "shared"
    }
}

/** What updates change for one language, named as in language setup. */
internal data class LanguageUpdates(
    val language: IndianLanguage,
    val waysToType: List<SetupOption>,
    /** An add-on word list of the language gets an update. */
    val moreWords: Boolean,
    val extras: List<SetupOption>,
)

/** An update check, in the words of language setup. */
internal data class UpdateSummary(
    val languages: List<LanguageUpdates>,
    /** Updated packs that belong to no language's ways to type or extras. */
    val other: List<RegistryPack>,
) {
    val isEmpty: Boolean get() = languages.isEmpty() && other.isEmpty()
}

internal object LanguageSetups {
    /**
     * Groups [updatedIds] by what they change: each way to type or extra on the device whose
     * packs include an update, per language. Packs outside all of them are listed on their own.
     */
    fun updates(updatedIds: Set<String>, setups: List<LanguageSetup>, allCatalogPacks: List<RegistryPack>): UpdateSummary {
        val covered = HashSet<String>()
        fun changes(option: SetupOption): Boolean {
            if (!option.onDevice) return false
            val closure = runCatching { RegistryPack.resolveInstallPlan(option.pack, allCatalogPacks) }.getOrElse { listOf(option.pack) }
            val hit = closure.map { it.id }.filter { it in updatedIds }
            covered += hit
            return hit.isNotEmpty()
        }
        val languages = setups.mapNotNull { setup ->
            val ways = setup.waysToType.filter(::changes)
            val moreWords = setup.addOns.map(::changes).any { it }
            val extras = setup.extras.filter(::changes)
            if (ways.isEmpty() && !moreWords && extras.isEmpty()) null
            else LanguageUpdates(setup.language, ways, moreWords, extras)
        }
        val latestById = RegistryPack.latestStable(allCatalogPacks).associateBy { it.id }
        val other = updatedIds.filterNot { it in covered }.mapNotNull { latestById[it] }
            .sortedWith(compareBy({ it.name.lowercase(Locale.ROOT) }, { it.id }))
        return UpdateSummary(languages, other)
    }

    /** Groups selectable catalog packs of [language] into ways to type, add-ons and extras. */
    fun forLanguage(
        language: IndianLanguage,
        latestCatalog: List<RegistryPack>,
        allCatalogPacks: List<RegistryPack>,
        installedPacks: Map<String, PackInfo>,
        installedModels: Map<String, String>,
    ): LanguageSetup {
        val matched = latestCatalog.filter { OnboardingState.matchesLanguage(language, it.languages) }
        fun option(pack: RegistryPack): SetupOption {
            val (status, version) = OnboardingState.packStatus(pack, installedPacks, installedModels)
            val bytes = OnboardingState.downloadBytes(setOf(pack.id), allCatalogPacks, installedPacks, installedModels)
            return SetupOption(pack, status, version, bytes)
        }
        val byName = compareBy<RegistryPack>({ it.name.lowercase(Locale.ROOT) }, { it.id })
        val ways = matched.filter { PackRole.of(it) == PackRole.WAY_TO_TYPE }.sortedWith(byName)
        if (ways.isEmpty()) return LanguageSetup(language, emptyList(), emptyList(), emptyList())
        val bases = ways.mapNotNullTo(HashSet()) { it.inputMethod?.dictionary }
        val addOns = matched.filter { PackRole.of(it) == PackRole.MORE_WORDS && it.extends in bases }.sortedWith(byName)
        val extraRoles = listOf(PackRole.EMOJI_SEARCH, PackRole.TRANSLATION, PackRole.VOICE)
        val extras = matched.filter { PackRole.of(it) in extraRoles }
            .sortedWith(compareBy<RegistryPack> { extraRoles.indexOf(PackRole.of(it)) }.then(byName))
        return LanguageSetup(language, ways.map(::option), addOns.map(::option), extras.map(::option))
    }

    /**
     * Groups installed packs by language for the Packs page. [facts] holds each pack's manifest
     * fields; a pack without them (not loaded) counts as a plain part of its language.
     */
    fun installed(packs: List<PackInfo>, facts: Map<String, PackFacts>): List<InstalledLanguage> {
        val present = packs.filterNot { it.removed }
        val withFacts = present.map { InstalledPackFacts(it, facts[it.id] ?: PackFacts()) }
        val byId = withFacts.associateBy { it.info.id }
        fun active(id: String?): Boolean = id != null && byId[id]?.info?.let { !it.disabled } == true
        val groups = withFacts.groupBy { pack ->
            pack.info.language?.lowercase(Locale.ROOT)?.substringBefore('-')?.takeIf { it.isNotBlank() }
                ?: InstalledLanguage.SHARED
        }
        return groups.map { (code, members) ->
            if (code == InstalledLanguage.SHARED) {
                return@map InstalledLanguage(code, emptyList(), emptyList(), emptyList(), members.map { it.info })
            }
            val byName = compareBy<InstalledPackFacts>({ it.info.name.lowercase(Locale.ROOT) }, { it.info.id })
            val ways = members.filter { it.role == PackRole.WAY_TO_TYPE }.sortedWith(byName)
            val addOnPacks = members.filter { it.role == PackRole.MORE_WORDS }.sortedWith(byName)
            val activeAddOnBases = addOnPacks.filter { !it.info.disabled }.mapNotNullTo(HashSet()) { it.facts.extends }
            InstalledLanguage(
                code = code,
                waysToType = ways.map { way ->
                    val dictionary = way.facts.inputMethod?.dictionary
                    InstalledWayToType(
                        pack = way,
                        wordSuggestions = active(dictionary),
                        moreWords = active(dictionary) && dictionary in activeAddOnBases,
                    )
                },
                addOns = addOnPacks.map { addOn ->
                    InstalledAddOn(addOn, ways.filter { it.facts.inputMethod?.dictionary == addOn.facts.extends })
                },
                emojiSearch = members.filter { it.role == PackRole.EMOJI_SEARCH }.sortedWith(byName),
                files = members.map { it.info },
            )
        }
    }
}
