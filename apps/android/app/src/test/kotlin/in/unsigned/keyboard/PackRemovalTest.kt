package `in`.unsigned.keyboard

import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.registry.InputMethodFacts
import `in`.unsigned.keyboard.registry.PackFacts
import `in`.unsigned.keyboard.settings.PackKinds
import `in`.unsigned.keyboard.settings.PackNode
import `in`.unsigned.keyboard.settings.PackRemoval
import `in`.unsigned.keyboard.settings.PackTerm
import `in`.unsigned.keyboard.settings.StayingWay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackRemovalTest {
    private fun node(
        id: String,
        kind: String,
        language: String? = "hi",
        imported: Boolean = true,
        removable: Boolean = true,
        required: Set<String> = emptySet(),
        optional: Set<String> = emptySet(),
    ) = PackNode(
        PackInfo(
            id = id, kind = kind, version = "1.0.0", name = id, language = language, imported = imported,
            dependencies = (required + optional).toList(), removable = removable,
        ),
        required,
        optional,
    )

    // A downloaded Hindi setup on top of the bundled English-only keyboard
    private val qwerty = node("in.unsigned.layout.qwerty", "keyboard_layout", language = null, imported = false, removable = false)
    private val english = node("in.unsigned.dictionary.en", "dictionary", language = "en", imported = false)
    private val emoji = node("in.unsigned.emoji", "emoji", language = null, imported = false, removable = false)
    private val scheme = node("in.unsigned.transliteration.hi", "transliteration")
    private val dictionary = node("in.unsigned.dictionary.hi", "dictionary")
    private val wikipedia = node("in.unsigned.dictionary.hi.wikipedia", "dictionary", required = setOf(dictionary.id))
    private val latinDictionary = node("in.unsigned.dictionary.hi.latin", "dictionary")
    private val nativeLayout = node("in.unsigned.layout.hi.native", "keyboard_layout")
    private val phonetic = node(
        "in.unsigned.input.hi.phonetic", "input_method",
        required = setOf(qwerty.id, scheme.id), optional = setOf(dictionary.id),
    )
    private val native = node(
        "in.unsigned.input.hi.native", "input_method",
        required = setOf(nativeLayout.id), optional = setOf(dictionary.id),
    )
    private val latin = node(
        "in.unsigned.input.hi.latin", "input_method",
        required = setOf(qwerty.id), optional = setOf(latinDictionary.id, english.id),
    )
    private val emojiNames = node("in.unsigned.emoji.annotations.hi", "emoji_annotations", required = setOf(emoji.id))
    private val nodes = listOf(
        qwerty, english, emoji, scheme, dictionary, wikipedia, latinDictionary, nativeLayout, phonetic, native, latin, emojiNames,
    )

    @Test
    fun removing_a_typing_style_offers_the_packs_only_it_used() {
        val plan = PackRemoval.plan(setOf(phonetic.id), nodes)
        assertFalse(plan.blocked)
        assertEquals(emptyList<String>(), plan.dependents.map { it.id })
        // The dictionary stays: the native style still uses it. Bundled QWERTY is never offered.
        assertEquals(listOf(scheme.id), plan.leftovers.map { it.id })
        assertEquals(emptyList<String>(), plan.losesOptional.map { it.id })
    }

    @Test
    fun removing_the_last_style_using_a_dictionary_takes_its_add_on_too() {
        val withoutNative = nodes.filterNot { it.id == native.id || it.id == nativeLayout.id }
        val plan = PackRemoval.plan(setOf(phonetic.id), withoutNative)
        // No style uses the dictionary any more, so it and its Wikipedia add-on are offered together
        assertEquals(setOf(scheme.id, dictionary.id, wikipedia.id), plan.leftovers.map { it.id }.toSet())
        val order = plan.order(withLeftovers = true, nodes = withoutNative).map { it.id }
        assertTrue(order.indexOf(wikipedia.id) < order.indexOf(dictionary.id))
        assertEquals(listOf(phonetic.id), plan.order(withLeftovers = false, nodes = withoutNative).map { it.id })
    }

    @Test
    fun removing_a_dictionary_takes_add_ons_that_require_it_and_keeps_styles_working() {
        val plan = PackRemoval.plan(setOf(dictionary.id), nodes)
        assertEquals(listOf(wikipedia.id), plan.dependents.map { it.id })
        assertEquals(setOf(phonetic.id, native.id), plan.losesOptional.map { it.id }.toSet())
        assertEquals(emptyList<String>(), plan.leftovers.map { it.id })
        // The add-on goes before the list it requires
        assertEquals(listOf(wikipedia.id, dictionary.id), plan.order(withLeftovers = true, nodes = nodes).map { it.id })
    }

    @Test
    fun removing_a_layout_takes_the_styles_that_need_it() {
        val plan = PackRemoval.plan(setOf(nativeLayout.id), nodes)
        assertEquals(listOf(native.id), plan.dependents.map { it.id })
        assertEquals(listOf(native.id, nativeLayout.id), plan.order(withLeftovers = false, nodes = nodes).map { it.id })
    }

    @Test
    fun a_pack_the_keyboard_keeps_blocks_removal_of_what_it_requires() {
        assertEquals(emptyList<String>(), PackRemoval.plan(setOf(emoji.id), nodes).targets.map { it.id })
        val builtIn = node("in.unsigned.input.en", "input_method", language = "en", imported = false, removable = false,
            required = setOf(english.id))
        assertEquals(listOf(builtIn.id), PackRemoval.plan(setOf(english.id), nodes + builtIn).blockedBy.map { it.id })
    }

    @Test
    fun removing_a_language_deletes_every_added_pack_for_it_in_a_safe_order() {
        val targets = PackRemoval.addedPacksForLanguage("hi-IN", nodes)
        assertEquals(
            setOf(scheme.id, dictionary.id, wikipedia.id, latinDictionary.id, nativeLayout.id, phonetic.id, native.id, latin.id, emojiNames.id),
            targets,
        )
        val plan = PackRemoval.plan(targets, nodes)
        assertFalse(plan.blocked)
        // Bundled English dictionary stays even though the Latin style used it
        assertEquals(emptyList<String>(), plan.leftovers.map { it.id })
        assertEquals(emptyList<String>(), plan.losesOptional.map { it.id })

        val order = plan.order(withLeftovers = true, nodes = nodes).map { it.id }
        assertEquals(targets, order.toSet())
        for (n in nodes.filter { it.id in targets }) {
            for (req in n.required.filter { it in targets }) {
                assertTrue("${n.id} must go before $req", order.indexOf(n.id) < order.indexOf(req))
            }
        }
    }

    @Test
    fun removal_reads_requires_from_manifests_not_pack_ids() {
        // The same setup with IDs that say nothing: a way to type, its word list and an add-on
        val words = node("org.example.p", "dictionary")
        val addOn = node("org.example.r", "dictionary", required = setOf(words.id))
        val style = node("org.example.b", "input_method", required = setOf(qwerty.id), optional = setOf(words.id))
        val other = node("org.example.c", "input_method", required = setOf(qwerty.id))
        val all = listOf(qwerty, words, addOn, style, other)

        val plan = PackRemoval.plan(setOf(style.id), all)
        assertEquals(setOf(words.id, addOn.id), plan.leftovers.map { it.id }.toSet())
        val order = plan.order(withLeftovers = true, nodes = all).map { it.id }
        assertTrue(order.indexOf(addOn.id) < order.indexOf(words.id))
        // Deleting the add-on alone leaves the way to type and its word list
        val addOnOnly = PackRemoval.plan(setOf(addOn.id), all)
        assertEquals(emptyList<String>(), addOnOnly.dependents.map { it.id } + addOnOnly.leftovers.map { it.id })
    }

    @Test
    fun removal_names_leftovers_by_what_they_do_and_says_which_ways_to_type_keep_their_words() {
        // Two ways to type, each with its own word list; one has an add-on. IDs say nothing.
        val words = node("org.example.p", "dictionary")
        val otherWords = node("org.example.q", "dictionary")
        val addOn = node("org.example.r", "dictionary", required = setOf(words.id))
        val style = node("org.example.b", "input_method", required = setOf(qwerty.id), optional = setOf(words.id))
        val other = node("org.example.c", "input_method", required = setOf(qwerty.id), optional = setOf(otherWords.id))
        val all = listOf(qwerty, words, otherWords, addOn, style, other)
        val facts = mapOf(
            style.id to PackFacts(inputMethod = InputMethodFacts(layout = qwerty.id, dictionary = words.id)),
            other.id to PackFacts(inputMethod = InputMethodFacts(layout = qwerty.id, dictionary = otherWords.id)),
            addOn.id to PackFacts(extends = words.id),
        )
        val plan = PackRemoval.plan(setOf(style.id), all)
        assertEquals(
            setOf(PackTerm.WordSuggestions, PackTerm.MoreWords),
            PackRemoval.terms(plan.leftovers, facts, listOf(style.id)).toSet(),
        )
        assertEquals(
            listOf(StayingWay(other.info, wordSuggestions = true, losesWordSuggestions = false)),
            PackRemoval.staying(plan, all.map { it.info }, facts),
        )
        // Removing the other way's word list: that way stays, without word suggestions.
        val listPlan = PackRemoval.plan(setOf(otherWords.id), all)
        assertEquals(
            mapOf(other.id to true, style.id to false),
            PackRemoval.staying(listPlan, all.map { it.info }, facts).associate { it.pack.id to it.losesWordSuggestions },
        )
        assertEquals(listOf(PackTerm.Kind("dictionary")), PackRemoval.terms(listOf(otherWords.info), facts, emptyList()))
    }

    @Test
    fun removing_a_language_names_its_ways_to_type_first_and_not_their_layouts_or_rules() {
        // A phonetic way with its own rules and layout, and its word list; IDs say nothing.
        val rules = node("org.example.t", "transliteration")
        val keys = node("org.example.k", "keyboard_layout")
        val words = node("org.example.w", "dictionary")
        val way = node("org.example.m", "input_method", required = setOf(rules.id, keys.id), optional = setOf(words.id))
        val facts = mapOf(way.id to PackFacts(inputMethod = InputMethodFacts(layout = keys.id, transliteration = rules.id, dictionary = words.id)))
        val listed = listOf(words.info, rules.info, keys.info, way.info)
        assertEquals(
            listOf(PackTerm.WayToType(way.info), PackTerm.WordSuggestions),
            PackRemoval.terms(listed, facts, listOf(way.id)),
        )
        // Left behind by the way to type, its keys and rules are named by it.
        assertEquals(
            listOf(PackTerm.KeysOf(listOf(way.id)), PackTerm.RulesOf(listOf(way.id))),
            PackRemoval.terms(listOf(rules.info, keys.info), facts, listOf(way.id)),
        )
        // Rules no departing way to type uses keep their kind.
        assertEquals(listOf(PackTerm.Kind("transliteration")), PackRemoval.terms(listOf(rules.info), facts, emptyList()))
    }

    @Test
    fun leftover_rules_of_a_removed_way_to_type_are_named_by_it() {
        val qwerty = node("org.example.q", "keyboard_layout", imported = false, removable = false)
        val rules = node("org.example.t", "transliteration")
        val way = node("org.example.m", "input_method", required = setOf(rules.id, qwerty.id))
        val other = node("org.example.o", "input_method", required = setOf(qwerty.id))
        val all = listOf(qwerty, rules, way, other)
        val facts = mapOf(
            way.id to PackFacts(inputMethod = InputMethodFacts(layout = qwerty.id, transliteration = rules.id)),
            other.id to PackFacts(inputMethod = InputMethodFacts(layout = qwerty.id)),
        )
        val plan = PackRemoval.plan(setOf(way.id), all)
        assertEquals(listOf(rules.id), plan.leftovers.map { it.id })
        assertEquals(listOf(PackTerm.RulesOf(listOf(way.id))), PackRemoval.terms(plan.leftovers, facts, listOf(way.id)))
    }

    @Test
    fun every_pack_kind_in_the_format_has_its_own_name() {
        val source = java.io.File("../../../crates/resource-format/src/lib.rs").readText()
        val body = Regex("pub enum ResourceKind \\{([^}]*)\\}").find(source)!!.groupValues[1]
        val kinds = Regex("[A-Z][A-Za-z]+").findAll(body).map { m ->
            m.value.replace(Regex("(?<=[a-z])(?=[A-Z])"), "_").lowercase()
        }.toList()
        assertTrue(kinds.size >= 11)
        for (kind in kinds) assertTrue("No name for $kind", kind in PackKinds.LABELS)
        assertEquals(kinds.toSet(), PackKinds.LABELS.keys)
    }
}
