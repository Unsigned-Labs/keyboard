package `in`.unsigned.keyboard.settings

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.Engine
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.registry.PackFacts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/** True while a removal runs, so a second tap can't start another. */
private var removalRunning = false

/** Manifest fields of every installed pack, switched on or off. */
internal fun installedPackFacts(packs: List<PackInfo>): Map<String, PackFacts> = packs.filterNot { it.removed }.associate { pack ->
    pack.id to (runCatching { Engine.packJson(pack.id)?.let { PackFacts.parse(JSONObject(it)) } }.getOrNull() ?: PackFacts())
}

/** "a, b and c". */
internal fun Context.joinList(items: List<String>): String = when (items.size) {
    0 -> ""
    1 -> items[0]
    else -> getString(R.string.list_and, items.dropLast(1).joinToString(", "), items.last())
}

/**
 * Confirms and removes [targetIds], with every installed pack that requires them. Added packs
 * that nothing else uses afterwards are offered for deletion too (on by default). The removal
 * runs off the main thread behind a progress dialog, then [onDone] refreshes the page.
 */
internal fun Fragment.confirmPackRemoval(targetIds: Set<String>, title: String, onDone: () -> Unit) {
    val context = context ?: return
    if (removalRunning) return
    PackRepository.ensureLoaded(context)
    val packs = PackRepository.packs()
    val nodes = PackRemoval.installedNodes(packs)
    val plan = PackRemoval.plan(targetIds, nodes)
    val facts = installedPackFacts(packs)
    val departingWays = (plan.targets + plan.dependents).filter { it.kind == "input_method" }.map { it.id }
    val wayNames = (plan.targets + plan.dependents).associate { it.id to it.name }
    fun names(ways: List<String>) = context.joinList(ways.map { wayNames[it] ?: it })

    fun termText(term: PackTerm, possessive: Boolean): String = when (term) {
        is PackTerm.WayToType -> term.pack.name
        PackTerm.WordSuggestions -> getString(
            when {
                !possessive -> R.string.remove_term_words
                departingWays.size == 1 -> R.string.remove_term_its_words
                else -> R.string.remove_term_their_words
            },
        )
        PackTerm.MoreWords -> getString(R.string.remove_term_more_words)
        PackTerm.EmojiSearch -> getString(R.string.remove_term_emoji_search)
        is PackTerm.KeysOf -> getString(R.string.remove_term_keys_of, names(term.ways))
        is PackTerm.RulesOf -> getString(R.string.remove_term_rules_of, names(term.ways))
        is PackTerm.Kind -> getString(PackKinds.label(term.kind)).lowercase(Locale.getDefault())
    }
    fun describe(list: List<PackInfo>, possessive: Boolean = false): String =
        context.joinList(PackRemoval.terms(list, facts, departingWays).map { termText(it, possessive) })

    if (plan.targets.isEmpty()) {
        MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.settings_resource_remove_all_title, title))
            .setMessage(R.string.settings_resource_remove_language_none)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        return
    }
    if (plan.blocked) {
        MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.settings_resource_remove_blocked_title, title))
            .setMessage(getString(R.string.settings_resource_remove_blocked, describe(plan.blockedBy)))
            .setPositiveButton(android.R.string.ok, null)
            .show()
        return
    }

    val lines = ArrayList<String>()
    val targetTerms = PackRemoval.terms(plan.targets, facts, departingWays)
    if (targetTerms.size > 1) {
        // "Tamil · Phonetic and its word suggestions": the word list belongs to the way to type named.
        val possessive = targetTerms.any { it is PackTerm.WayToType }
        lines += getString(R.string.settings_resource_remove_list, describe(plan.targets, possessive))
    }
    if (plan.dependents.isNotEmpty()) lines += getString(R.string.settings_resource_remove_dependents, describe(plan.dependents))
    val staying = PackRemoval.staying(plan, packs, facts)
    for (way in staying) {
        lines += getString(
            when {
                way.wordSuggestions -> R.string.settings_resource_remove_keeps_words
                way.losesWordSuggestions -> R.string.settings_resource_remove_keeps_without_words
                else -> R.string.settings_resource_remove_keeps_working
            },
            way.pack.name,
        )
    }
    val stayingIds = staying.mapTo(HashSet()) { it.pack.id }
    val losesOther = plan.losesOptional.filter { it.id !in stayingIds }
    if (losesOther.isNotEmpty()) lines += getString(R.string.settings_resource_remove_loses_optional, describe(losesOther))
    val single = plan.targets.singleOrNull()
    if (single != null && plan.dependents.isEmpty()) {
        lines += getString(
            when {
                !single.imported -> R.string.settings_resource_remove_included
                single.replacesBundled -> R.string.settings_resource_remove_imported_override
                else -> R.string.settings_resource_remove_imported
            },
        )
    }

    val palette = SettingsPalette.of(context)
    val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(24), context.dp(8), context.dp(24), 0)
        addView(TextView(context).apply {
            text = lines.joinToString("\n\n")
            setTextColor(palette.ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setLineSpacing(0f, 1.3f)
        })
    }
    val leftoversBox = if (plan.leftovers.isEmpty()) null else CheckBox(context).apply {
        text = resources.getQuantityString(
            R.plurals.settings_resource_remove_leftovers,
            plan.leftovers.size,
            describe(plan.leftovers, possessive = true),
        )
        isChecked = true
        setTextColor(palette.ink)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = context.dp(12) }
    }.also(body::addView)

    MaterialAlertDialogBuilder(context)
        .setTitle(getString(R.string.settings_resource_remove_all_title, title))
        .setView(body)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.settings_resource_remove) { _, _ ->
            runRemoval(plan.order(withLeftovers = leftoversBox?.isChecked == true, nodes = nodes), title, onDone)
        }
        .show()
}

private fun Fragment.runRemoval(order: List<PackInfo>, title: String, onDone: () -> Unit) {
    val context = context ?: return
    // A second tap can reach the button before the dialog closes.
    if (removalRunning) return
    val appContext = context.applicationContext
    removalRunning = true
    val progress = removalProgressDialog(context, title)
    lifecycleScope.launch {
        val failure = try {
            withContext(Dispatchers.IO) {
                order.firstNotNullOfOrNull { pack -> PackRepository.remove(appContext, pack.id).exceptionOrNull() }
            }
        } finally {
            removalRunning = false
            progress.dismiss()
        }
        if (!isAdded) return@launch
        if (failure != null) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_resource_change_error)
                .setMessage(failure.message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        onDone()
    }
}

/** A dialog that can't be dismissed, so the page underneath takes no taps while packs are removed. */
private fun removalProgressDialog(context: Context, title: String): AlertDialog {
    val palette = SettingsPalette.of(context)
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(24), context.dp(24), context.dp(24), context.dp(24))
        addView(ProgressBar(context).apply { isIndeterminate = true }, LinearLayout.LayoutParams(context.dp(32), context.dp(32)))
        addView(TextView(context).apply {
            text = context.getString(R.string.settings_resource_removing, title)
            setTextColor(palette.ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = context.dp(16) })
    }
    return MaterialAlertDialogBuilder(context).setView(view).setCancelable(false).show()
}
