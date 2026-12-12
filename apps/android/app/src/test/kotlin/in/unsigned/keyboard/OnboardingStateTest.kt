package `in`.unsigned.keyboard

import `in`.unsigned.keyboard.packs.InputMethodInfo
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.registry.InputMethodFacts
import `in`.unsigned.keyboard.registry.PackFacts
import `in`.unsigned.keyboard.registry.RegistryCatalog
import `in`.unsigned.keyboard.registry.RegistryPack
import `in`.unsigned.keyboard.registry.TypingExample
import `in`.unsigned.keyboard.settings.InstalledLanguage
import `in`.unsigned.keyboard.settings.LanguageDisplay
import `in`.unsigned.keyboard.settings.LanguageSettings
import `in`.unsigned.keyboard.settings.LanguageSetups
import `in`.unsigned.keyboard.settings.MoreWordsState
import `in`.unsigned.keyboard.settings.OnboardingState
import `in`.unsigned.keyboard.settings.PackInstallStatus
import `in`.unsigned.keyboard.settings.PackRole
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class OnboardingStateTest {
    private val dummyHash = "a".repeat(64)

    private fun pack(
        id: String,
        version: String = "1.0.0",
        kind: String = "input_method",
        name: String = id,
        languages: List<String> = emptyList(),
        size: Int = 1024,
        install: List<Pair<String, String>> = listOf(id to version),
        dependencies: List<String> = emptyList(),
        facts: PackFacts = PackFacts(),
    ) = RegistryPack(
        id = id,
        version = version,
        kind = kind,
        name = name,
        languages = languages,
        dependencies = dependencies,
        size = size,
        hash = dummyHash,
        license = "MIT",
        attribution = "Unsigned Labs",
        install = install,
        facts = facts,
    )

    /** [packs] as a registry catalog, read by the core like a served `catalog.json`. */
    private fun catalogOf(packs: List<RegistryPack>): RegistryCatalog {
        val entries = packs.map { p ->
            JSONObject()
                .put("id", p.id).put("version", p.version).put("kind", p.kind).put("name", p.name)
                .put("languages", JSONArray(p.languages)).put("dependencies", JSONArray())
                .put("size", p.size).put("sha256", p.hash).put("license", p.license).put("attribution", p.attribution)
                .put("install", JSONArray(p.install.map { (id, v) -> JSONObject().put("id", id).put("version", v) }))
                .apply {
                    p.description?.let { put("description", it) }
                    p.script?.let { put("script", it) }
                    p.extends?.let { put("dictionary", JSONObject().put("extends", it)) }
                    p.inputMethod?.let { im ->
                        put("input_method", JSONObject().put("layout", im.layout).apply {
                            im.dictionary?.let { put("dictionary", it) }
                            im.example?.let { ex -> put("example", JSONObject().put("output", ex.output).apply { ex.input?.let { put("input", it) } }) }
                        })
                    }
                }
        }
        return RegistryCatalog.parse(JSONObject().put("schema_version", 1).put("packs", JSONArray(entries)).toString())
    }

    /** A way to type reading word list [dictionary] (none: no word suggestions). */
    private fun style(
        id: String,
        name: String,
        language: String = "hi",
        dictionary: String? = null,
        size: Int = 1000,
        install: List<Pair<String, String>> = listOf(id to "1.0.0"),
        example: TypingExample? = null,
    ) = pack(
        id, kind = "input_method", name = name, languages = listOf(language), size = size, install = install,
        facts = PackFacts(
            description = "$name description",
            inputMethod = InputMethodFacts(layout = "org.example.layout", dictionary = dictionary, example = example),
        ),
    )

    private fun wordList(id: String, language: String = "hi", extends: String? = null, size: Int = 500) = pack(
        id, kind = "dictionary", name = "Words $id", languages = listOf(language), size = size,
        install = listOfNotNull(extends?.let { it to "1.0.0" }, id to "1.0.0"),
        facts = PackFacts(extends = extends),
    )

    private fun installedPack(
        id: String,
        version: String = "1.0.0",
        kind: String = "input_method",
        removed: Boolean = false,
        language: String? = null,
        disabled: Boolean = false,
    ) = PackInfo(
        id = id,
        kind = kind,
        version = version,
        name = id,
        language = language,
        imported = !removed,
        removed = removed,
        disabled = disabled,
    )

    private fun method(
        id: String,
        name: String,
        language: String?,
        direct: Boolean = false,
        transliterationId: String? = null,
        fallback: Boolean = false,
    ) = InputMethodInfo(
        id = id,
        name = name,
        shortLabel = (language ?: "EN").uppercase(Locale.ROOT),
        layoutId = "qwerty",
        transliterationId = transliterationId,
        language = language,
        direct = direct,
        fallback = fallback,
    )

    @Test
    fun catalog_is_one_alphabetical_list_of_the_generated_languages() {
        val codes = OnboardingState.INDIAN_LANGUAGES.flatMap { it.allCodes }
        assertEquals(codes.size, codes.toSet().size)
        val eighthSchedule = setOf(
            "hi", "bn", "mr", "te", "ta", "gu", "ur", "kn", "or", "ml", "pa",
            "as", "mai", "sat", "ks", "ne", "sd", "kok", "doi", "mni", "brx", "sa",
        )
        assertTrue(codes.containsAll(eighthSchedule))
        for (lang in OnboardingState.INDIAN_LANGUAGES) {
            assertEquals(lang, OnboardingState.languageForCode(lang.code))
            assertEquals(lang.code, LanguageDisplay.normalizeCode(lang.code))
        }

        val names = OnboardingState.INDIAN_LANGUAGES.map { it.englishName }
        assertEquals(names.sortedBy { it.lowercase(Locale.ROOT) }, names)
        for (lang in OnboardingState.INDIAN_LANGUAGES) {
            assertTrue("Missing English name for ${lang.code}", lang.englishName.isNotBlank())
            assertTrue("Missing native name for ${lang.code}", lang.nativeName.isNotBlank())
        }
        assertEquals("Hindi · हिन्दी", OnboardingState.languageForCode("hi")!!.displayLabel)
        assertEquals("Ho", OnboardingState.languageForCode("hoc")!!.displayLabel)
    }

    @Test
    fun filter_languages_matches_english_native_code_and_search_aliases() {
        assertEquals(OnboardingState.INDIAN_LANGUAGES.size, OnboardingState.filterLanguages("   ").size)
        assertEquals(listOf("ta"), OnboardingState.filterLanguages("Tamil").map { it.code })
        assertEquals(listOf("ta"), OnboardingState.filterLanguages("தமிழ்").map { it.code })
        assertEquals(listOf("bn"), OnboardingState.filterLanguages("bangla").map { it.code })
        assertEquals(listOf("or"), OnboardingState.filterLanguages("oriya").map { it.code })
        assertEquals(listOf("or"), OnboardingState.filterLanguages("ory").map { it.code })
        assertEquals(listOf("sat"), OnboardingState.filterLanguages("ol chiki").map { it.code })
        assertEquals(listOf("mni"), OnboardingState.filterLanguages("meitei").map { it.code })
        assertEquals(listOf("kok"), OnboardingState.filterLanguages("gom").map { it.code })
        assertEquals(listOf("hi"), OnboardingState.filterLanguages("  HINDI  ").map { it.code })
        assertEquals(emptyList<String>(), OnboardingState.filterLanguages("klingon").map { it.code })
    }

    @Test
    fun filter_languages_finds_a_language_by_its_name_in_another_offered_language() {
        // CLDR's names, as the platform gives them: Tamil written in Hindi and in Bengali.
        assertEquals(listOf("ta"), OnboardingState.filterLanguages("तमिल").map { it.code })
        assertEquals(listOf("ta"), OnboardingState.filterLanguages("তামিল").map { it.code })
        assertEquals(listOf("bn"), OnboardingState.filterLanguages("बंगाली").map { it.code })
    }

    @Test
    fun install_count_counts_what_was_ticked_not_the_files_it_brings() {
        val setup = hindi()
        val ticked = setOf("org.example.a", "org.example.b")
        val setups = listOf(setup)
        // Two ways to type plus "More word suggestions", which brings two add-on word lists.
        assertEquals(4, OnboardingState.installSelection(setups, ticked, setOf("hi")).size)
        assertEquals(3, OnboardingState.pickedCount(setups, ticked, setOf("hi")))
        assertEquals(2, OnboardingState.pickedCount(setups, ticked, emptySet()))
        val installedAddOns = mapOf(
            "org.example.r" to installedPack("org.example.r", kind = "dictionary"),
            "org.example.s" to installedPack("org.example.s", kind = "dictionary"),
        )
        assertEquals(2, OnboardingState.pickedCount(listOf(hindi(installedAddOns)), ticked, setOf("hi")))
    }

    @Test
    fun language_for_code_normalizes_region_tags_and_legacy_iso_aliases() {
        assertEquals("hi", OnboardingState.languageForCode("hi-IN")?.code)
        assertEquals("or", OnboardingState.languageForCode("ory")?.code)
        assertEquals("pa", OnboardingState.languageForCode("PAN")?.code)
        assertEquals("kok", OnboardingState.languageForCode("gom-Latn")?.code)
        assertNull(OnboardingState.languageForCode("en"))
        assertNull(OnboardingState.languageForCode("   "))
    }

    @Test
    fun shows_onboarding_only_on_fresh_english_only_launch_without_deep_links() {
        val englishOnly = listOf(
            method("in.unsigned.input.en", "English", "en"),
            method("fallback.en", "Basic English", "en", fallback = true),
        )
        val withHindi = englishOnly + method("in.unsigned.input.hi.phonetic", "Hindi Phonetic", "hi", transliterationId = "hi")

        assertTrue(
            OnboardingState.shouldShowOnboarding(
                onboardingCompleted = false,
                installedMethods = englishOnly,
                isImportIntent = false,
                hasDeepLinkPage = false,
            ),
        )
        assertFalse(
            OnboardingState.shouldShowOnboarding(
                onboardingCompleted = true,
                installedMethods = englishOnly,
                isImportIntent = false,
                hasDeepLinkPage = false,
            ),
        )
        assertFalse(
            OnboardingState.shouldShowOnboarding(
                onboardingCompleted = false,
                installedMethods = withHindi,
                isImportIntent = false,
                hasDeepLinkPage = false,
            ),
        )
        assertFalse(
            OnboardingState.shouldShowOnboarding(
                onboardingCompleted = false,
                installedMethods = englishOnly,
                isImportIntent = true,
                hasDeepLinkPage = false,
            ),
        )
        assertFalse(
            OnboardingState.shouldShowOnboarding(
                onboardingCompleted = false,
                installedMethods = englishOnly,
                isImportIntent = false,
                hasDeepLinkPage = true,
            ),
        )
    }

    @Test
    fun has_non_english_language_ignores_fallback_methods_and_reports_installed_codes() {
        val methods = listOf(
            method("fallback.hi", "Fallback", "hi", fallback = true),
            method("in.unsigned.input.en", "English", "en"),
        )
        assertFalse(OnboardingState.hasNonEnglishLanguageInstalled(methods))
        assertEquals(setOf("en"), OnboardingState.installedLanguageCodes(methods))

        val withOdia = methods + method("in.unsigned.input.or.phonetic", "Odia Phonetic", "ory")
        assertTrue(OnboardingState.hasNonEnglishLanguageInstalled(withOdia))
        val odia = OnboardingState.languageForCode("or")!!
        assertTrue(OnboardingState.isLanguageInstalled(odia, OnboardingState.installedLanguageCodes(withOdia)))
    }

    // Hindi as the catalog describes it. IDs are deliberately meaningless: only data may decide.
    private val hindiCatalog = listOf(
        wordList("org.example.p", size = 700),
        wordList("org.example.q", size = 300),
        wordList("org.example.r", extends = "org.example.p", size = 2000),
        wordList("org.example.s", extends = "org.example.q", size = 900),
        wordList("org.example.t", extends = "org.example.unknown", size = 50),
        style(
            "org.example.b", "Phonetic", dictionary = "org.example.p", size = 400,
            install = listOf("org.example.p" to "1.0.0", "org.example.b" to "1.0.0"),
            example = TypingExample("namaste", "नमस्ते"),
        ),
        style(
            "org.example.a", "Hindi in English letters", dictionary = "org.example.q", size = 200,
            install = listOf("org.example.q" to "1.0.0", "org.example.a" to "1.0.0"),
        ),
        style("org.example.c", "InScript", size = 20),
        pack("org.example.e", kind = "emoji_annotations", name = "Emoji names", languages = listOf("hi"), size = 60),
        pack("org.example.v", kind = RegistryPack.SPEECH, name = "Voice", languages = listOf("hi")),
        pack("org.example.w", kind = RegistryPack.TRANSLATION, name = "Translate", languages = listOf("hi", "or")),
        pack("org.example.l", kind = "keyboard_layout", name = "Layout", languages = listOf("hi")),
    )

    private fun hindi(installed: Map<String, PackInfo> = emptyMap()) =
        OnboardingState.languageSetups(setOf("hi"), catalogOf(hindiCatalog), installed).single()

    @Test
    fun language_setup_groups_by_kind_and_manifest_fields_only() {
        val setup = hindi()
        // Ways to type by name; base word lists and layouts are never rows of their own
        assertEquals(listOf("Hindi in English letters", "InScript", "Phonetic"), setup.waysToType.map { it.pack.name })
        assertEquals(listOf(true, false, true), setup.waysToType.map { it.hasWordSuggestions })
        // Add-ons are word lists with `extends` naming a way to type's word list
        assertEquals(listOf("org.example.r", "org.example.s"), setup.addOns.map { it.pack.id })
        // Extras by role: emoji search, translation, voice
        assertEquals(listOf("org.example.e", "org.example.w", "org.example.v"), setup.extras.map { it.pack.id })
        assertEquals(
            listOf(PackRole.EMOJI_SEARCH, PackRole.TRANSLATION, PackRole.VOICE),
            setup.extras.map { it.role },
        )
        // Sizes count the pack and the parts it brings
        assertEquals(1100L, setup.waysToType.first { it.pack.id == "org.example.b" }.downloadBytes)
        assertEquals(TypingExample("namaste", "नमस्ते"), setup.waysToType.last().pack.inputMethod?.example)
    }

    @Test
    fun names_and_ids_that_look_like_roles_change_nothing() {
        val catalog = listOf(
            // Looks like a Wikipedia add-on by ID and name, but nothing says it extends anything
            pack("in.unsigned.dictionary.hi.wikipedia", kind = "dictionary", name = "Hindi Wikipedia", languages = listOf("hi")),
            // Looks like a Latin-letter style by ID, but its data says Devanagari with no word list
            style("in.unsigned.input.hi.latin", "Zebra").let { it.copy(facts = it.facts.copy(script = "Deva")) },
            // An add-on with an ID that says nothing
            wordList("x.y", extends = "z.w"),
            style("in.unsigned.input.hi.phonetic", "Alpha", dictionary = "z.w"),
        )
        val setup = OnboardingState.languageSetups(setOf("hi"), catalogOf(catalog)).single()
        assertEquals(listOf("Alpha", "Zebra"), setup.waysToType.map { it.pack.name })
        assertEquals(listOf("x.y"), setup.addOns.map { it.pack.id })
        assertEquals(PackRole.PART, PackRole.of(catalog[0].kind, catalog[0].facts))
        // Nothing is preselected
        assertEquals(emptySet<String>(), OnboardingState.installSelection(listOf(setup), emptySet(), emptySet()))
    }

    @Test
    fun a_language_without_a_way_to_type_offers_nothing() {
        val catalog = listOf(
            wordList("org.example.syl.words", language = "syl"),
            pack("org.example.syl.emoji", kind = "emoji_annotations", languages = listOf("syl")),
        ) + hindiCatalog
        val setups = OnboardingState.languageSetups(setOf("syl", "hi", "tcy"), catalogOf(catalog))
        assertEquals(listOf("hi", "syl", "tcy"), setups.map { it.language.code })
        for (setup in setups.drop(1)) {
            assertFalse(setup.canType)
            assertEquals(emptyList<String>(), setup.options.map { it.pack.id })
        }
        // Language aliases still match: ory is Odia
        val odia = OnboardingState.languageSetups(setOf("or"), catalogOf(listOf(style("org.example.o", "Odia", language = "ory")))).single()
        assertEquals(listOf("org.example.o"), odia.waysToType.map { it.pack.id })
    }

    @Test
    fun more_word_suggestions_follow_the_picked_and_installed_ways_to_type() {
        val setup = hindi()
        // Nothing picked: the switch would do nothing
        assertEquals(MoreWordsState.INACTIVE, setup.moreWordsState(emptySet()))
        assertEquals(emptySet<String>(), setup.installIds(emptySet(), moreWords = true))
        // A way to type without word suggestions doesn't help either
        assertEquals(MoreWordsState.INACTIVE, setup.moreWordsState(setOf("org.example.c")))
        // Phonetic picked: only the add-on for its word list
        assertEquals(MoreWordsState.AVAILABLE, setup.moreWordsState(setOf("org.example.b")))
        assertEquals(setOf("org.example.b"), setup.installIds(setOf("org.example.b"), moreWords = false))
        assertEquals(setOf("org.example.b", "org.example.r"), setup.installIds(setOf("org.example.b"), moreWords = true))
        // Both picked: both add-ons; the one extending an unknown list never appears
        assertEquals(
            setOf("org.example.a", "org.example.b", "org.example.r", "org.example.s"),
            setup.installIds(setOf("org.example.a", "org.example.b"), moreWords = true),
        )
        // An installed way to type counts too, and installed add-ons aren't installed again
        val installed = mapOf(
            "org.example.a" to installedPack("org.example.a"),
            "org.example.s" to installedPack("org.example.s", kind = "dictionary"),
        )
        val withInstalled = hindi(installed)
        assertEquals(MoreWordsState.INSTALLED, withInstalled.moreWordsState(emptySet()))
        assertEquals(MoreWordsState.AVAILABLE, withInstalled.moreWordsState(setOf("org.example.b")))
        assertEquals(setOf("org.example.b", "org.example.r"), withInstalled.installIds(setOf("org.example.b"), moreWords = true))
    }

    @Test
    fun more_word_suggestions_say_how_many_ways_to_type_they_add_words_to() {
        val setup = hindi()
        assertEquals(listOf("org.example.a", "org.example.b"), setup.moreWordsFor(setOf("org.example.a", "org.example.b")).map { it.pack.id })
        assertEquals(emptyList<String>(), setup.moreWordsFor(setOf("org.example.c")).map { it.pack.id })
        // The installed add-on for the installed way to type adds nothing new
        val withInstalled = hindi(
            mapOf(
                "org.example.a" to installedPack("org.example.a"),
                "org.example.s" to installedPack("org.example.s", kind = "dictionary"),
            ),
        )
        assertEquals(listOf("org.example.b"), withInstalled.moreWordsFor(setOf("org.example.b")).map { it.pack.id })
    }

    @Test
    fun updates_are_named_by_the_ways_to_type_and_extras_they_change() {
        val newerWords = pack("org.example.p", version = "1.1.0", kind = "dictionary", languages = listOf("hi"))
        val newerEmoji = pack("org.example.e", version = "1.1.0", kind = "emoji_annotations", name = "Emoji names", languages = listOf("hi"))
        val shared = pack("org.example.n", version = "2.0.0", kind = "cldr_data", name = "Number formats")
        val catalog = catalogOf(hindiCatalog + newerWords + newerEmoji + shared)
        val installed = listOf(
            installedPack("org.example.b"),
            installedPack("org.example.p", kind = "dictionary"),
            installedPack("org.example.e", kind = "emoji_annotations"),
            installedPack("org.example.n", kind = "cldr_data"),
        ).associateBy { it.id }
        val setups = OnboardingState.languageSetups(setOf("hi"), catalog, installed)
        val summary = LanguageSetups.updates(setOf("org.example.p", "org.example.e", "org.example.n"), setups, catalog)
        val hindiUpdates = summary.languages.single()
        // The word list update shows as the way to type that reads it; the uninstalled way doesn't appear
        assertEquals(listOf("org.example.b"), hindiUpdates.waysToType.map { it.pack.id })
        assertFalse(hindiUpdates.moreWords)
        assertEquals(listOf("org.example.e"), hindiUpdates.extras.map { it.pack.id })
        assertEquals(listOf("org.example.n"), summary.other.map { it.id })
        assertTrue(LanguageSetups.updates(emptySet(), setups, catalog).isEmpty)
    }

    @Test
    fun install_selection_skips_installed_options_and_sums_each_part_once() {
        val installed = mapOf("org.example.c" to installedPack("org.example.c"))
        val hindiCatalog = catalogOf(hindiCatalog)
        val setups = OnboardingState.languageSetups(setOf("hi"), hindiCatalog, installed)
        val setup = setups.single()
        assertTrue(setup.waysToType.first { it.pack.id == "org.example.c" }.installed)
        val ids = OnboardingState.installSelection(
            setups,
            selectedPackIds = setOf("org.example.b", "org.example.c", "org.example.e"),
            moreWordsLanguages = setOf("hi"),
        )
        assertEquals(setOf("org.example.b", "org.example.e", "org.example.r"), ids)
        // Phonetic 400 + its word list 700 + emoji 60 + add-on 2000 (its base counted once)
        assertEquals(3160L, OnboardingState.downloadBytes(ids, hindiCatalog, installed))
        val plan = OnboardingState.resolveInstallPlan(ids, hindiCatalog, installed)
        assertEquals(3160L, plan.totalDownloadBytes)
        val summary = setup.summary(ids, moreWords = true)
        assertEquals(1, summary.waysToType)
        assertTrue(summary.moreWords)
        assertTrue(summary.emojiSearch)
    }

    @Test
    fun pack_facts_parse_optional_manifest_fields_strictly() {
        val manifest = JSONObject(
            """{"id":"org.example.b","description":"Type how it sounds.","script":"Deva",
               "input_method":{"layout":"org.example.layout","transliteration":"org.example.t",
                 "dictionary":"org.example.p","secondary_dictionaries":["org.example.q"],
                 "example":{"input":"namaste","output":"नमस्ते"}},
               "dictionary":{"extends":"org.example.p","words":12}}""",
        )
        val facts = PackFacts.parse(manifest)
        assertEquals("Type how it sounds.", facts.description)
        assertEquals("Deva", facts.script)
        assertEquals("org.example.p", facts.inputMethod?.dictionary)
        assertEquals(listOf("org.example.q"), facts.inputMethod?.secondaryDictionaries)
        assertEquals(TypingExample("namaste", "नमस्ते"), facts.inputMethod?.example)
        assertEquals("org.example.p", facts.extends)
        assertEquals(PackFacts(), PackFacts.parse(JSONObject("""{"id":"org.example.b"}""")))
        assertThrows(IllegalArgumentException::class.java) { PackFacts.parse(JSONObject("""{"script":"latin"}""")) }
        assertThrows(IllegalArgumentException::class.java) {
            PackFacts.parse(JSONObject("""{"input_method":{"layout":"org.example.l","example":{"input":"a"}}}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PackFacts.parse(JSONObject("""{"description":"${"x".repeat(201)}"}"""))
        }
    }

    @Test
    fun registry_entries_carry_the_optional_fields_and_default_without_them() {
        fun entry(extra: String) = JSONObject(
            """{"id":"org.example.b","version":"1.0.0","kind":"input_method","name":"Phonetic","languages":["hi"],
               "dependencies":[],"size":10,"sha256":"${"a".repeat(64)}","license":"MIT","attribution":"",
               "install":[{"id":"org.example.b","version":"1.0.0"}]$extra}""",
        )
        val plain = RegistryPack.parse(entry(""))
        assertEquals(PackFacts(), plain.facts)
        val described = RegistryPack.parse(
            entry(""","description":"Type how it sounds.","script":"Latn","input_method":{"layout":"org.example.l","dictionary":"org.example.p","example":{"output":"नमस्ते"}}"""),
        )
        assertEquals("Type how it sounds.", described.description)
        assertEquals("Latn", described.script)
        assertEquals("org.example.p", described.inputMethod?.dictionary)
        assertEquals(TypingExample(null, "नमस्ते"), described.inputMethod?.example)
        assertThrows(IllegalArgumentException::class.java) {
            RegistryPack.parse(entry(""","dictionary":{"extends":"Not An Id"}"""))
        }
    }

    @Test
    fun installed_languages_show_ways_to_type_with_their_suggestions_and_extras() {
        val packs = listOf(
            installedPack("org.example.b", language = "hi"),
            installedPack("org.example.a", language = "hi-Latn"),
            installedPack("org.example.p", kind = "dictionary", language = "hi"),
            installedPack("org.example.q", kind = "dictionary", language = "hi", disabled = true),
            installedPack("org.example.r", kind = "dictionary", language = "hi"),
            installedPack("org.example.e", kind = "emoji_annotations", language = "hi"),
            installedPack("org.example.layout", kind = "keyboard_layout"),
            installedPack("org.example.gone", kind = "dictionary", language = "hi", removed = true),
        )
        val facts = mapOf(
            "org.example.b" to PackFacts(inputMethod = InputMethodFacts("org.example.layout", dictionary = "org.example.p")),
            "org.example.a" to PackFacts(inputMethod = InputMethodFacts("org.example.layout", dictionary = "org.example.q")),
            "org.example.r" to PackFacts(extends = "org.example.p"),
        )
        val languages = LanguageSetups.installed(packs, facts).associateBy { it.code }
        assertEquals(setOf("hi", InstalledLanguage.SHARED), languages.keys)
        val hi = languages.getValue("hi")
        assertEquals(listOf("org.example.a", "org.example.b"), hi.waysToType.map { it.pack.info.id })
        // The English-letter style's word list is switched off, so it has no suggestions right now
        assertEquals(listOf(false, true), hi.waysToType.map { it.wordSuggestions })
        assertEquals(listOf(false, true), hi.waysToType.map { it.moreWords })
        assertEquals(listOf("org.example.r"), hi.addOns.map { it.pack.info.id })
        assertEquals(listOf("org.example.b"), hi.addOns.single().extendsWaysToType.map { it.info.id })
        assertEquals(listOf("org.example.e"), hi.emojiSearch.map { it.info.id })
        // The file list keeps every installed pack of the language, base word lists included
        assertEquals(6, hi.files.size)
        assertEquals(listOf("org.example.layout"), languages.getValue(InstalledLanguage.SHARED).files.map { it.id })
    }

    @Test
    fun setup_options_distinguish_installed_updates_and_removed_bundled_versions() {
        val typing = pack("in.unsigned.input.hi.phonetic", "2.0.0", "input_method", "Hindi Phonetic", listOf("hi"))
        val model = pack("in.unsigned.translation.indic", "1.5.0", RegistryPack.TRANSLATION, "Indic Translate", listOf("hi"))
        val catalog = catalogOf(listOf(typing, model))
        fun status(installed: Map<String, PackInfo>, models: Map<String, String> = emptyMap()) =
            OnboardingState.languageSetups(setOf("hi"), catalog, installed, models).single().options
                .associate { it.pack.id to (it.status to it.installedVersion) }

        assertEquals(PackInstallStatus.NOT_INSTALLED to null, status(emptyMap())[typing.id])
        assertEquals(PackInstallStatus.INSTALLED_CURRENT to "2.0.0", status(mapOf(typing.id to installedPack(typing.id, "2.0.0")))[typing.id])
        assertEquals(PackInstallStatus.UPDATE_AVAILABLE to "1.0.0", status(mapOf(typing.id to installedPack(typing.id, "1.0.0")))[typing.id])
        assertEquals(
            PackInstallStatus.REMOVED_BUNDLED to "2.0.0",
            status(mapOf(typing.id to installedPack(typing.id, "2.0.0", removed = true)))[typing.id],
        )
        // Removed bundled pack of an older version must download the newer catalog version, not restore the old one
        assertEquals(
            PackInstallStatus.NOT_INSTALLED to null,
            status(mapOf(typing.id to installedPack(typing.id, "1.0.0", removed = true)))[typing.id],
        )
        assertEquals(PackInstallStatus.INSTALLED_CURRENT to "1.5.0", status(emptyMap(), mapOf(model.id to "1.5.0"))[model.id])
        assertEquals(PackInstallStatus.UPDATE_AVAILABLE to "1.0.0", status(emptyMap(), mapOf(model.id to "1.0.0"))[model.id])
    }

    @Test
    fun empty_pack_selection_produces_zero_work_and_zero_download_bytes() {
        val plan = OnboardingState.resolveInstallPlan(emptySet(), null)
        assertFalse(plan.hasWork)
        assertEquals(0, plan.totalPacksToDownload)
        assertEquals(0L, plan.totalDownloadBytes)
        assertEquals(emptyList<List<RegistryPack>>(), plan.typingBundles)
        assertEquals(emptyList<RegistryPack>(), plan.modelPacks)
        assertEquals(emptyList<String>(), plan.packsToRestore)
    }

    @Test
    fun resolve_install_plan_deduplicates_shared_dependencies_skips_installed_and_restores_removed_bundled() {
        val depTranslit = pack("in.unsigned.transliteration.hi", "1.0.0", "transliteration", size = 500)
        val depLayoutInstalled = pack("in.unsigned.layout.qwerty", "1.0.0", "keyboard_layout", size = 300)
        val depRemovedBundled = pack("in.unsigned.dictionary.hi", "1.0.0", "dictionary", size = 700)
        val styleA = pack(
            "in.unsigned.input.hi.phonetic",
            "1.0.0",
            "input_method",
            languages = listOf("hi"),
            size = 1000,
            install = listOf(
                depTranslit.id to depTranslit.version,
                depLayoutInstalled.id to depLayoutInstalled.version,
                depRemovedBundled.id to depRemovedBundled.version,
                "in.unsigned.input.hi.phonetic" to "1.0.0",
            ),
        )
        val styleB = pack(
            "in.unsigned.input.hi.latin",
            "1.0.0",
            "input_method",
            languages = listOf("hi"),
            size = 800,
            install = listOf(
                depTranslit.id to depTranslit.version,
                "in.unsigned.input.hi.latin" to "1.0.0",
            ),
        )
        val catalog = listOf(depTranslit, depLayoutInstalled, depRemovedBundled, styleA, styleB)
        val installed = mapOf(
            depLayoutInstalled.id to installedPack(depLayoutInstalled.id, "1.0.0", "keyboard_layout"),
            depRemovedBundled.id to installedPack(depRemovedBundled.id, "1.0.0", "dictionary", removed = true),
        )

        val plan = OnboardingState.resolveInstallPlan(
            selectedPackIds = setOf(styleA.id, styleB.id),
            catalog = catalogOf(catalog),
            installedPacks = installed,
        )

        assertTrue(plan.hasWork)
        assertEquals(1, plan.typingBundles.size)
        assertEquals(
            listOf(depTranslit.id, styleA.id, styleB.id),
            plan.typingBundles.single().map { it.id },
        )
        assertEquals(listOf(depRemovedBundled.id), plan.packsToRestore)
        assertEquals(setOf(styleA.id, styleB.id), plan.selectedActionableIds)
        assertEquals(1, plan.extraDependencyCount)
        assertEquals(500L + 1000L + 800L, plan.totalDownloadBytes)
        assertEquals(3, plan.totalPacksToDownload)
    }

    @Test
    fun resolve_install_plan_splits_bundles_at_max_bundle_bytes_and_separates_models() {
        val packA = pack("in.unsigned.input.hi.phonetic", "1.0.0", "input_method", size = 600)
        val packB = pack("in.unsigned.input.ta.phonetic", "1.0.0", "input_method", size = 600)
        val model = pack("in.unsigned.translation.indic", "1.0.0", RegistryPack.TRANSLATION, size = 50_000_000)
        val catalog = listOf(packA, packB, model)

        val plan = OnboardingState.resolveInstallPlan(
            selectedPackIds = setOf(packA.id, packB.id, model.id),
            catalog = catalogOf(catalog),
            maxBundleBytes = 1000L,
        )

        assertEquals(2, plan.typingBundles.size)
        assertEquals(listOf(packA.id), plan.typingBundles[0].map { it.id })
        assertEquals(listOf(packB.id), plan.typingBundles[1].map { it.id })
        assertEquals(listOf(model.id), plan.modelPacks.map { it.id })
        assertEquals(3, plan.totalPacksToDownload)
        assertEquals(50_001_200L, plan.totalDownloadBytes)
    }

    @Test
    fun resolve_install_plan_rejects_oversized_closure_missing_dep_and_model_with_external_deps() {
        val huge = pack("in.unsigned.dictionary.hi.huge", "1.0.0", "dictionary", size = 2000)
        assertThrows(IllegalArgumentException::class.java) {
            OnboardingState.resolveInstallPlan(setOf(huge.id), catalogOf(listOf(huge)), maxBundleBytes = 1000L)
        }

        val broken = pack(
            "in.unsigned.input.ta.phonetic",
            "1.0.0",
            "input_method",
            install = listOf("in.unsigned.missing.dep" to "1.0.0", "in.unsigned.input.ta.phonetic" to "1.0.0"),
        )
        assertThrows(IllegalArgumentException::class.java) {
            OnboardingState.resolveInstallPlan(setOf(broken.id), catalogOf(listOf(broken)))
        }

        val dep = pack("in.unsigned.dep", "1.0.0", "dictionary")
        val badModel = pack(
            "in.unsigned.translation.bad",
            "1.0.0",
            RegistryPack.TRANSLATION,
            install = listOf(dep.id to "1.0.0", "in.unsigned.translation.bad" to "1.0.0"),
        )
        assertThrows(IllegalArgumentException::class.java) {
            OnboardingState.resolveInstallPlan(setOf(badModel.id), catalogOf(listOf(dep, badModel)))
        }
    }

    @Test
    fun new_ways_to_type_join_the_globe_key_without_dropping_existing_or_adding_fallback() {
        val en = method("in.unsigned.input.en", "English", "en")
        val hi = method("in.unsigned.input.hi.phonetic", "Hindi Phonetic", "hi", transliterationId = "hi")
        val ta = method("in.unsigned.input.ta.phonetic", "Tamil Phonetic", "ta", transliterationId = "ta")
        val fb = method("fallback.en", "Basic English", "en", fallback = true)
        val available = listOf(en, hi, ta, fb)

        assertEquals(
            setOf(en.id, hi.id, ta.id),
            LanguageSettings.withNewInputMethods(setOf(en.id), available, setOf(hi.id, ta.id, fb.id, "unknown.id")),
        )
        assertNull(LanguageSettings.withNewInputMethods(setOf(en.id), available, setOf(fb.id, "unknown.id")))
        assertEquals(setOf(en.id, hi.id, ta.id), LanguageSettings.withNewInputMethods(null, available, setOf(ta.id)))
        // A way to type taken off the globe key stays off when something else is installed
        assertEquals(setOf(en.id, ta.id), LanguageSettings.withNewInputMethods(setOf(en.id), available, setOf(ta.id)))
    }

    @Test
    fun only_ways_to_type_that_were_not_on_the_device_count_as_new() {
        // The same install result from the registry page, file import or language setup
        val installed = listOf(
            installedPack("org.example.way.new"),
            installedPack("org.example.way.updated"),
            installedPack("org.example.words", kind = "dictionary"),
            installedPack("org.example.layout", kind = "keyboard_layout"),
        )
        assertEquals(
            setOf("org.example.way.new"),
            LanguageSettings.newInputMethodIds(setOf("org.example.way.updated", "org.example.words"), installed),
        )
        assertEquals(emptySet<String>(), LanguageSettings.newInputMethodIds(installed.mapTo(HashSet()) { it.id }, installed))
    }

    @Test
    fun language_display_supports_broad_indian_languages_and_keeps_locale_fallback() {
        assertEquals("Tamil", LanguageDisplay.displayNameForCode("ta"))
        assertEquals("தமிழ்", LanguageDisplay.nativeNameForCode("ta"))
        assertEquals("Odia", LanguageDisplay.displayNameForCode("ory"))
        assertEquals("ଓଡ଼ିଆ", LanguageDisplay.nativeNameForCode("ory"))
        assertEquals("Konkani", LanguageDisplay.displayNameForCode("gom"))
        assertEquals("कोंकणी", LanguageDisplay.nativeNameForCode("gom"))
        assertEquals("Santali", LanguageDisplay.displayNameForCode("sat"))
        assertEquals("ᱥᱟᱱᱛᱟᱲᱤ", LanguageDisplay.nativeNameForCode("sat"))
        assertEquals("Manipuri", LanguageDisplay.displayNameForCode("mni"))
        assertEquals("ꯃꯩꯇꯩꯂꯣꯟ", LanguageDisplay.nativeNameForCode("mni"))
        assertEquals("Western Punjabi", LanguageDisplay.displayNameForCode("pnb"))
        assertEquals("پنجابی", LanguageDisplay.nativeNameForCode("pnb"))
        assertEquals("French", LanguageDisplay.displayNameForCode("fr", Locale.ENGLISH))

        val tamilMethods = listOf(
            method("in.unsigned.input.ta.phonetic", "Tamil Phonetic", "ta", transliterationId = "ta_scheme"),
            method("in.unsigned.input.ta.native", "Tamil Native", "ta", direct = true),
        )
        val group = LanguageDisplay.groupMethods(tamilMethods, Locale.ENGLISH).single()
        assertEquals("Tamil", group.displayName)
        assertEquals("தமிழ்", group.nativeName)
        assertEquals(listOf("Tamil Phonetic", "Tamil Native"), group.styles.map { it.styleName })
        assertEquals(listOf(null, null), group.styles.map { it.example })
    }

    @Test
    fun format_size_formats_bytes_kilobytes_and_megabytes_at_boundaries() {
        assertEquals("0 B", OnboardingState.formatSize(0L))
        assertEquals("512 B", OnboardingState.formatSize(512L))
        assertEquals("1 KB", OnboardingState.formatSize(1024L))
        assertEquals("2 KB", OnboardingState.formatSize(1536L))
        assertEquals("1.0 MB", OnboardingState.formatSize(1024L * 1024L))
        assertEquals("10 MB", OnboardingState.formatSize(10L * 1024L * 1024L))
    }
}
