package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.Engine
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.registry.PackFacts
import `in`.unsigned.keyboard.registry.RegistryCatalog
import `in`.unsigned.keyboard.registry.RegistryPack
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * What a pack is to the person setting up a language, decided only from its kind and manifest
 * fields, never from its ID or name. Catalog packs get theirs from the core's language setup.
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

        /** The core's catalog role name (`way_to_type`). */
        fun named(name: String): PackRole = valueOf(name.uppercase(Locale.ROOT))
    }
}

/** One catalog pack offered while adding a language. */
internal data class SetupOption(
    val pack: RegistryPack,
    val role: PackRole,
    val status: PackInstallStatus,
    val installedVersion: String?,
    /** Bytes still to download for this pack and the packs it brings that aren't installed yet. */
    val downloadBytes: Long,
    /** The word list of a way to type, or the one an add-on extends. */
    val wordList: String? = null,
    /** A way to type that brings word suggestions (it names a word list). */
    val hasWordSuggestions: Boolean = false,
) {
    /** Up to date on this device: shown checked, disabled and "Installed". */
    val installed: Boolean get() = status == PackInstallStatus.INSTALLED_CURRENT
    /** On the device in some version, so its word list counts for "More word suggestions". */
    val onDevice: Boolean get() = status == PackInstallStatus.INSTALLED_CURRENT || status == PackInstallStatus.UPDATE_AVAILABLE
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
    /** The core's language setup these options come from; the core answers what a choice means. */
    val json: String,
) {
    val canType: Boolean get() = waysToType.isNotEmpty()
    val options: List<SetupOption> get() = waysToType + addOns + extras

    private data class Choice(val moreWords: MoreWordsState, val applicableAddOns: Set<String>, val installIds: Set<String>)

    private fun choice(selectedIds: Set<String>, moreWords: Boolean): Choice {
        val raw = JSONObject(Engine.languageSetupChoice(json, JSONArray(selectedIds).toString(), moreWords))
        fun ids(field: String) = raw.getJSONArray(field).let { a -> (0 until a.length()).mapTo(LinkedHashSet()) { a.getString(it) } }
        return Choice(
            MoreWordsState.valueOf(raw.getString("more_words").uppercase(Locale.ROOT)),
            ids("applicable_add_ons"),
            ids("install_ids"),
        )
    }

    /** Add-ons that extend the word list of a way to type that is selected or on the device. */
    fun applicableAddOns(selectedIds: Set<String>): List<SetupOption> {
        val applicable = choice(selectedIds, moreWords = false).applicableAddOns
        return addOns.filter { it.pack.id in applicable }
    }

    /** Ways to type, picked or on the device, whose word list gains words from add-ons not yet installed. */
    fun moreWordsFor(selectedIds: Set<String>): List<SetupOption> {
        val bases = applicableAddOns(selectedIds).filterNot { it.installed }.mapNotNullTo(HashSet()) { it.wordList }
        return waysToType.filter { (it.pack.id in selectedIds || it.onDevice) && it.wordList in bases }
    }

    fun moreWordsState(selectedIds: Set<String>): MoreWordsState = choice(selectedIds, moreWords = false).moreWords

    /**
     * Pack IDs to install for this language: the selected ways to type and extras, plus, when
     * [moreWords] is on, every applicable add-on not yet installed.
     */
    fun installIds(selectedIds: Set<String>, moreWords: Boolean): Set<String> = choice(selectedIds, moreWords).installIds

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
    fun updates(updatedIds: Set<String>, setups: List<LanguageSetup>, catalog: RegistryCatalog): UpdateSummary {
        val covered = HashSet<String>()
        fun changes(option: SetupOption): Boolean {
            if (!option.onDevice) return false
            val closure = runCatching { catalog.closure(option.pack.id) }.getOrElse { listOf(option.pack) }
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
        val other = updatedIds.filterNot { it in covered }.mapNotNull { catalog.latestById[it] }
            .sortedWith(compareBy({ it.name.lowercase(Locale.ROOT) }, { it.id }))
        return UpdateSummary(languages, other)
    }

    /** The core's grouping of [language]'s catalog packs into ways to type, add-ons and extras. */
    fun forLanguage(
        language: IndianLanguage,
        catalog: RegistryCatalog,
        installedPacks: Map<String, PackInfo>,
        installedModels: Map<String, String>,
    ): LanguageSetup {
        val json = catalog.languageSetup(language.allCodes, OnboardingState.installedRefs(installedPacks, installedModels))
        val raw = JSONObject(json)
        // Removed bundled packs come back offline, so their bytes don't count.
        val anyRemoved = installedPacks.values.any { it.removed }
        fun options(field: String): List<SetupOption> {
            val items = raw.getJSONArray(field)
            return (0 until items.length()).map { i ->
                val item = items.getJSONObject(i)
                val pack = catalog.entry(item.getString("id"), item.getString("version"))
                val installedVersion = item.optString("installed_version").takeIf { item.has("installed_version") }
                val removed = installedPacks[pack.id]?.takeIf { it.removed && it.version == pack.version }
                val status = when {
                    removed != null -> PackInstallStatus.REMOVED_BUNDLED
                    else -> when (item.getString("status")) {
                        "installed" -> PackInstallStatus.INSTALLED_CURRENT
                        "update_available" -> PackInstallStatus.UPDATE_AVAILABLE
                        else -> PackInstallStatus.NOT_INSTALLED
                    }
                }
                SetupOption(
                    pack = pack,
                    role = PackRole.named(item.getString("role")),
                    status = status,
                    installedVersion = removed?.version ?: installedVersion,
                    downloadBytes = if (anyRemoved) {
                        OnboardingState.downloadBytes(setOf(pack.id), catalog, installedPacks, installedModels)
                    } else {
                        item.getLong("download_bytes")
                    },
                    wordList = item.optString("word_list").takeIf { item.has("word_list") },
                    hasWordSuggestions = item.getBoolean("word_suggestions"),
                )
            }
        }
        return LanguageSetup(language, options("ways_to_type"), options("add_ons"), options("extras"), json)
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
