package `in`.unsigned.keyboard.settings

import `in`.unsigned.keyboard.Engine
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.registry.PackFacts
import org.json.JSONObject
import java.util.Locale

/** An installed pack and the packs it names in `requires`, split into required and optional. */
internal data class PackNode(
    val info: PackInfo,
    val required: Set<String>,
    val optional: Set<String>,
) {
    val id: String get() = info.id
    val uses: Set<String> get() = required + optional
}

/**
 * What removing packs takes with it.
 *
 * [order] removes every pack before the packs it requires, so each step passes the core's own
 * check. [leftovers] are added packs that only the removed packs used; they are removed too when
 * the person keeps that option on.
 */
internal data class RemovalPlan(
    /** The packs asked for. */
    val targets: List<PackInfo>,
    /** Installed packs that require a target and go with it. */
    val dependents: List<PackInfo>,
    /** Added packs nothing else uses once the targets and dependents are gone. */
    val leftovers: List<PackInfo>,
    /** Packs that stay and keep working without an optional pack (a typing style losing its dictionary). */
    val losesOptional: List<PackInfo>,
    /** Packs that are part of the keyboard and require a target, so nothing can be removed. */
    val blockedBy: List<PackInfo>,
) {
    val blocked: Boolean get() = blockedBy.isNotEmpty()

    fun order(withLeftovers: Boolean, nodes: List<PackNode>): List<PackInfo> {
        val chosen = LinkedHashMap<String, PackInfo>()
        for (pack in targets + dependents + if (withLeftovers) leftovers else emptyList()) chosen[pack.id] = pack
        val requiredBy = nodes.associate { it.id to it.required }
        val ordered = ArrayList<PackInfo>()
        val remaining = chosen.keys.toMutableSet()
        while (remaining.isNotEmpty()) {
            // A pack can go once no other pack still waiting to go requires it.
            val next = remaining.filter { id -> remaining.none { other -> other != id && id in requiredBy[other].orEmpty() } }
                .ifEmpty { remaining.toList() }
                .sorted()
            for (id in next) {
                ordered += chosen.getValue(id)
                remaining -= id
            }
        }
        return ordered
    }
}

/** How a pack is named in a removal message: by what it does for typing, from its manifest. */
internal sealed interface PackTerm {
    /** A way to type, by its name. */
    data class WayToType(val pack: PackInfo) : PackTerm
    /** The word list a way to type names in `input_method.dictionary`. */
    object WordSuggestions : PackTerm
    /** A word list with `dictionary.extends`. */
    object MoreWords : PackTerm
    object EmojiSearch : PackTerm
    /** The keys (`input_method.layout`) of the ways to type in [ways]. */
    data class KeysOf(val ways: List<String>) : PackTerm
    /** The typing rules (`input_method.transliteration`) of the ways to type in [ways]. */
    data class RulesOf(val ways: List<String>) : PackTerm
    /** Anything else, by its kind. */
    data class Kind(val kind: String) : PackTerm
}

/** A way to type of the same language that stays, and whether it keeps its word suggestions. */
internal data class StayingWay(val pack: PackInfo, val wordSuggestions: Boolean, val losesWordSuggestions: Boolean)

internal object PackRemoval {
    /**
     * Terms for [packs], each said once. A word list is "word suggestions" when a way to type in
     * [ways] names it; [ways] are the ways to type going with it or using it. The keys and typing
     * rules of a way to type in [ways] are named by that way to type. Ways to type come first, then
     * what they bring.
     */
    fun terms(packs: List<PackInfo>, facts: Map<String, PackFacts>, ways: Collection<String>): List<PackTerm> {
        val dictionaries = ways.mapNotNullTo(HashSet()) { facts[it]?.inputMethod?.dictionary }
        // The layout and rules of a way to type in [packs] are part of it, not named on their own.
        val parts = packs.filter { it.kind == "input_method" }.flatMapTo(HashSet()) { way ->
            facts[way.id]?.inputMethod?.let { listOfNotNull(it.layout, it.transliteration) }.orEmpty()
        }
        val keysOf = HashMap<String, MutableList<String>>()
        val rulesOf = HashMap<String, MutableList<String>>()
        for (way in ways) {
            val method = facts[way]?.inputMethod ?: continue
            method.layout?.let { keysOf.getOrPut(it) { ArrayList() } += way }
            method.transliteration?.let { rulesOf.getOrPut(it) { ArrayList() } += way }
        }
        val keyWays = LinkedHashSet<String>()
        val ruleWays = LinkedHashSet<String>()
        val terms = packs.filterNot { it.id in parts }.mapNotNull { pack ->
            val packFacts = facts[pack.id] ?: PackFacts()
            when (PackRole.of(pack.kind, packFacts)) {
                PackRole.WAY_TO_TYPE -> PackTerm.WayToType(pack)
                PackRole.MORE_WORDS -> PackTerm.MoreWords
                PackRole.EMOJI_SEARCH -> PackTerm.EmojiSearch
                else -> when {
                    pack.kind == "dictionary" && pack.id in dictionaries -> PackTerm.WordSuggestions
                    pack.id in keysOf -> null.also { keyWays += keysOf.getValue(pack.id) }
                    pack.id in rulesOf -> null.also { ruleWays += rulesOf.getValue(pack.id) }
                    else -> PackTerm.Kind(pack.kind)
                }
            }
        }
        val parted = listOfNotNull(
            keyWays.takeIf { it.isNotEmpty() }?.let { PackTerm.KeysOf(it.sorted()) },
            ruleWays.takeIf { it.isNotEmpty() }?.let { PackTerm.RulesOf(it.sorted()) },
        )
        return (terms + parted).distinct().sortedBy { term ->
            when (term) {
                is PackTerm.WayToType -> 0
                PackTerm.WordSuggestions -> 1
                PackTerm.MoreWords -> 2
                PackTerm.EmojiSearch -> 3
                is PackTerm.KeysOf -> 4
                is PackTerm.RulesOf -> 5
                is PackTerm.Kind -> 6
            }
        }
    }

    /** Switched-on ways to type of the targets' languages that stay after [plan]. */
    fun staying(plan: RemovalPlan, packs: List<PackInfo>, facts: Map<String, PackFacts>): List<StayingWay> {
        val departing = plan.targets + plan.dependents
        val going = departing.mapTo(HashSet()) { it.id }
        val languages = departing.mapNotNullTo(HashSet()) { LanguageDisplay.normalizeCode(it.language) }
        val present = packs.filterNot { it.removed }.associateBy { it.id }
        return present.values
            .filter { it.kind == "input_method" && !it.disabled && it.id !in going && LanguageDisplay.normalizeCode(it.language) in languages }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
            .map { way ->
                val dictionary = facts[way.id]?.inputMethod?.dictionary
                val dictionaryOn = dictionary != null && present[dictionary]?.disabled == false
                StayingWay(
                    pack = way,
                    wordSuggestions = dictionaryOn && dictionary !in going,
                    losesWordSuggestions = dictionaryOn && dictionary in going,
                )
            }
    }

    /** Installed packs with their required and optional dependencies, read from each pack's manifest. */
    fun installedNodes(packs: List<PackInfo>): List<PackNode> = packs.filterNot { it.removed }.map { info ->
        val requires = runCatching { Engine.packJson(info.id)?.let { JSONObject(it).optJSONArray("requires") } }.getOrNull()
        if (requires == null) {
            // Manifest not loaded (a switched-off pack): count every link as optional use.
            PackNode(info, emptySet(), info.dependencies.toSet())
        } else {
            val required = LinkedHashSet<String>()
            val optional = LinkedHashSet<String>()
            for (i in 0 until requires.length()) {
                val entry = requires.getJSONObject(i)
                (if (entry.optBoolean("optional")) optional else required) += entry.getString("id")
            }
            PackNode(info, required, optional)
        }
    }

    fun plan(targetIds: Set<String>, nodes: List<PackNode>): RemovalPlan {
        val byId = nodes.associateBy { it.id }
        // Packs that are part of the keyboard can't be removed, so they're never targets.
        val targets = targetIds.mapNotNull { byId[it] }.filter { it.info.removable }

        // Everything installed that requires something being removed goes too.
        val going = targets.mapTo(LinkedHashSet()) { it.id }
        val dependents = ArrayList<PackNode>()
        val blockedBy = ArrayList<PackNode>()
        var changed = true
        while (changed) {
            changed = false
            for (node in nodes) {
                if (node.id in going || node.required.none { it in going }) continue
                if (!node.info.removable) {
                    if (blockedBy.none { it.id == node.id }) blockedBy += node
                    continue
                }
                going += node.id
                dependents += node
                changed = true
            }
        }

        // Added packs that only the departing packs used, plus add-ons (such as Wikipedia word
        // lists) that require those packs. Start wide, then keep anything a staying pack uses and
        // any add-on whose base stays.
        fun addable(node: PackNode) = node.id !in going && node.info.imported && node.info.removable
        val candidates = LinkedHashSet<String>()
        changed = true
        while (changed) {
            changed = false
            for (node in nodes) {
                if (!addable(node) || node.id in candidates) continue
                val usedByDeparting = (going + candidates).any { id -> node.id in byId[id]?.uses.orEmpty() }
                val addOnOfDeparting = node.required.any { it in candidates }
                if (usedByDeparting || addOnOfDeparting) {
                    candidates += node.id
                    changed = true
                }
            }
        }
        val initial = candidates.toSet()
        changed = true
        while (changed) {
            changed = false
            for (id in candidates.toList()) {
                val node = byId.getValue(id)
                val usedByStaying = nodes.any { other -> other.id !in going && other.id !in candidates && id in other.uses }
                val baseStays = node.required.any { it in initial && it !in candidates }
                if (usedByStaying || baseStays) {
                    candidates -= id
                    changed = true
                }
            }
        }
        val leftovers = nodes.filter { it.id in candidates }

        val losesOptional = nodes.filter { node ->
            node.id !in going && node.optional.any { it in going }
        }
        return RemovalPlan(
            targets = targets.map { it.info },
            dependents = dependents.map { it.info },
            leftovers = leftovers.map { it.info },
            losesOptional = losesOptional.map { it.info },
            blockedBy = blockedBy.map { it.info },
        )
    }

    /** Every added (downloaded or imported) pack for a language, matched on the primary subtag. */
    fun addedPacksForLanguage(code: String, nodes: List<PackNode>): Set<String> {
        val primary = code.lowercase(Locale.ROOT).substringBefore('-')
        return nodes.filter { node ->
            node.info.imported && node.info.removable &&
                node.info.language?.lowercase(Locale.ROOT)?.substringBefore('-') == primary
        }.mapTo(LinkedHashSet()) { it.id }
    }
}
