package `in`.unsigned.keyboard.settings

import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.LanguageMemory
import `in`.unsigned.keyboard.LanguageMemoryEntry
import `in`.unsigned.keyboard.PREF_LANGUAGE_MEMORY
import `in`.unsigned.keyboard.PersonalDictionary
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.WordScope
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.learnedWords
import `in`.unsigned.keyboard.personalDictionary
import `in`.unsigned.keyboard.personalWordScope
import java.util.Locale

class PersonalDictionaryFragment : PreferenceFragmentCompat(), RefreshableSettings {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        refresh()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        wrapPreferenceScreenWithHeader(super.onCreateView(inflater, container, savedInstanceState), getString(R.string.settings_personal_dictionary), "Words to suggest in English and phonetic styles.")

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun refresh() {
        val context = context ?: return
        val dictionary = context.personalDictionary()
        val learned = context.learnedWords()
        PackRepository.ensureLoaded(context)
        val activeScopes = PackRepository.typingMethods().mapNotNull { it.personalWordScope }.toSet()
        val scopes = (activeScopes + dictionary.scopes() + learned.scopes()).sortedBy(::scopeLabel)
        preferenceScreen.apply {
            removeAll()
            addPreference(Preference(context).apply {
                setSummary(R.string.settings_personal_intro)
                isSelectable = false
                isIconSpaceReserved = false
            })
            addPreference(Preference(context).apply {
                setTitle(R.string.learned_clear)
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    MaterialAlertDialogBuilder(context).setTitle(R.string.learned_clear)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            runCatching { learned.clear() }.onFailure { storageError() }
                            refresh()
                        }.show()
                    true
                }
            })
            val memoryPrefs = PreferenceManager.getDefaultSharedPreferences(context)
            val memoryEntries = LanguageMemory.decode(memoryPrefs.getString(PREF_LANGUAGE_MEMORY, null))
            val memoryCategory = PreferenceCategory(context).apply {
                title = "Private language memory"
                isIconSpaceReserved = false
            }
            addPreference(memoryCategory)
            memoryCategory.addPreference(Preference(context).apply {
                title = "Add preferred spelling or term"
                summary = "Names, spellings, and shortcuts kept only on this device (ignored in incognito)."
                isIconSpaceReserved = false
                setOnPreferenceClickListener { addMemoryEntry(memoryPrefs); true }
            })
            for (entry in memoryEntries) {
                memoryCategory.addPreference(Preference(context).apply {
                    title = if (entry.trigger.equals(entry.preferred, ignoreCase = true)) {
                        entry.preferred
                    } else {
                        "${entry.trigger} → ${entry.preferred}"
                    }
                    summary = if (entry.scope == LanguageMemory.SCOPE_ALL) "All languages · tap to remove" else "${entry.scope} · tap to remove"
                    isIconSpaceReserved = false
                    setOnPreferenceClickListener { removeMemoryEntry(memoryPrefs, entry); true }
                })
            }
            for (scope in scopes) {
                val category = PreferenceCategory(context).apply {
                    title = scopeLabel(scope)
                    isIconSpaceReserved = false
                }
                addPreference(category)
                if (scope in activeScopes) {
                    category.addPreference(Preference(context).apply {
                        setTitle(R.string.settings_personal_add)
                        isIconSpaceReserved = false
                        setOnPreferenceClickListener { addWord(dictionary, scope); true }
                    })
                }
                val words = runCatching { dictionary.words(scope) }.getOrNull()
                if (words == null) {
                    category.addPreference(Preference(context).apply {
                        setSummary(R.string.settings_personal_storage_error)
                        isSelectable = false
                        isIconSpaceReserved = false
                    })
                    continue
                }
                val learnedOnly = runCatching { learned.words(scope) }.getOrDefault(emptyList()) - words.toSet()
                for (word in learnedOnly.sorted()) {
                    category.addPreference(Preference(context).apply {
                        title = word
                        setSummary(R.string.learned_word_summary)
                        isIconSpaceReserved = false
                        setOnPreferenceClickListener {
                            MaterialAlertDialogBuilder(context).setTitle(getString(R.string.settings_personal_remove, word))
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(R.string.settings_resource_remove) { _, _ ->
                                    runCatching { learned.remove(scope, word) }.onFailure { storageError() }
                                    refresh()
                                }.show()
                            true
                        }
                    })
                }
                for (word in words.sorted()) {
                    category.addPreference(Preference(context).apply {
                        title = word
                        setSummary(R.string.settings_personal_remove_summary)
                        isIconSpaceReserved = false
                        setOnPreferenceClickListener { removeWord(dictionary, scope, word); true }
                    })
                }
            }
        }
    }

    private fun storageError() {
        MaterialAlertDialogBuilder(requireContext()).setMessage(R.string.settings_personal_storage_error)
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private fun scopeLabel(scope: WordScope): String {
        val tag = Locale.forLanguageTag(scope.language)
        val locale = resources.configuration.locales[0]
        val display = tag.getDisplayName(locale).ifBlank { scope.language }
        return getString(R.string.settings_personal_scope, display, scope.script)
    }

    private fun addWord(dictionary: PersonalDictionary, scope: WordScope) {
        val input = EditText(requireContext()).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
            setHint(R.string.settings_personal_word)
            filters = arrayOf(InputFilter.LengthFilter(PersonalDictionary.MAX_WORD_LENGTH))
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_personal_add)
            .setMessage(scopeLabel(scope))
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.settings_personal_save, null)
            .create()
        dialog.setOnShowListener {
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.setOnClickListener {
                runCatching { dictionary.add(scope, input.text.toString()) }
                    .onSuccess { added ->
                        if (added) {
                            dialog.dismiss()
                            refresh()
                        } else input.error = getString(R.string.settings_personal_duplicate)
                    }
                    .onFailure { error ->
                        input.error = getString(if (error is IllegalArgumentException) {
                            R.string.settings_personal_invalid
                        } else R.string.settings_personal_storage_error)
                    }
            }
            input.setOnEditorActionListener { _, action, _ ->
                (action == EditorInfo.IME_ACTION_DONE).also { if (it) save.performClick() }
            }
        }
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
    }

    private fun addMemoryEntry(prefs: android.content.SharedPreferences) {
        val context = requireContext()
        val preferredInput = EditText(context).apply {
            setSingleLine(true)
            hint = "Preferred spelling (e.g. Unsigned, গুৱাহাটী)"
            filters = arrayOf(InputFilter.LengthFilter(LanguageMemory.MAX_FIELD_LEN))
        }
        val triggerInput = EditText(context).apply {
            setSingleLine(true)
            hint = "Trigger shortcut (optional, e.g. ghy)"
            filters = arrayOf(InputFilter.LengthFilter(LanguageMemory.MAX_FIELD_LEN))
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(preferredInput)
            addView(triggerInput)
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("Add preferred spelling")
            .setMessage("Saved only on this device. Ignored in incognito and private fields.")
            .setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.settings_personal_save, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                runCatching {
                    val updated = LanguageMemory.upsert(
                        prefs.getString(PREF_LANGUAGE_MEMORY, null),
                        LanguageMemory.SCOPE_ALL,
                        triggerInput.text.toString(),
                        preferredInput.text.toString(),
                    )
                    prefs.edit().putString(PREF_LANGUAGE_MEMORY, updated).apply()
                }.onSuccess {
                    dialog.dismiss()
                    refresh()
                }.onFailure { error ->
                    preferredInput.error = error.message ?: getString(R.string.settings_personal_invalid)
                }
            }
        }
        preferredInput.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
    }

    private fun removeMemoryEntry(prefs: android.content.SharedPreferences, entry: LanguageMemoryEntry) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Remove \"${entry.preferred}\"?")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.settings_resource_remove) { _, _ ->
                val updated = LanguageMemory.remove(prefs.getString(PREF_LANGUAGE_MEMORY, null), entry.scope, entry.trigger)
                prefs.edit().putString(PREF_LANGUAGE_MEMORY, updated).apply()
                refresh()
            }
            .show()
    }

    private fun removeWord(dictionary: PersonalDictionary, scope: WordScope, word: String) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.settings_personal_remove, word))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.settings_resource_remove) { _, _ ->
                runCatching { dictionary.remove(scope, word) }.onFailure {
                    MaterialAlertDialogBuilder(requireContext())
                        .setMessage(R.string.settings_personal_storage_error)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
                refresh()
            }
            .show()
    }
}
