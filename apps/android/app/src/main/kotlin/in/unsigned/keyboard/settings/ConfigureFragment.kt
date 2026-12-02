package `in`.unsigned.keyboard.settings

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.app.AlertDialog
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SeekBarPreference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.BuildConfig
import `in`.unsigned.keyboard.PREF_BLOCKED_WORDS
import `in`.unsigned.keyboard.PREF_SECONDARY_LANGUAGE
import `in`.unsigned.keyboard.blockWords
import `in`.unsigned.keyboard.learnedWords
import `in`.unsigned.keyboard.LONG_PRESS_DELAY_STEP_MS
import `in`.unsigned.keyboard.PREF_LONG_PRESS_DELAY
import `in`.unsigned.keyboard.PREF_SOUND_VOLUME
import `in`.unsigned.keyboard.PREF_VIBRATION_MS
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.panels.clipboardStore
import `in`.unsigned.keyboard.packs.InputMethodInfo
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.theme.AppTheme
import java.util.Locale

internal interface RefreshableSettings {
    fun refresh()
}

class ConfigureFragment : PreferenceFragmentCompat(), RefreshableSettings {
    private val prefs get() = checkNotNull(preferenceManager.sharedPreferences)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.configure_preferences, rootKey)
        findPreference<Preference>("backup_restore")?.setOnPreferenceClickListener {
            (requireActivity() as SettingsActivity).showBackupRestore()
            true
        }
        findPreference<Preference>("keyboard_themes")?.setOnPreferenceClickListener {
            (requireActivity() as SettingsActivity).showThemes()
            true
        }
        findPreference<Preference>("settings_search")?.setOnPreferenceClickListener {
            (requireActivity() as SettingsActivity).showSettingsSearch()
            true
        }
        findPreference<Preference>("language_resources")?.setOnPreferenceClickListener {
            (requireActivity() as SettingsActivity).showLanguageResources()
            true
        }
        findPreference<Preference>("voice_page")?.setOnPreferenceClickListener {
            (requireActivity() as SettingsActivity).showVoice()
            true
        }
        findPreference<Preference>("translate_page")?.setOnPreferenceClickListener {
            (requireActivity() as SettingsActivity).showTranslate()
            true
        }
        findPreference<Preference>("toolbar_actions_page")?.setOnPreferenceClickListener {
            (requireActivity() as SettingsActivity).showToolbarActions()
            true
        }
        findPreference<Preference>("clipboard_erase")?.setOnPreferenceClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_clipboard_erase)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> runCatching { requireContext().clipboardStore().erase() } }
                .show()
            true
        }
        findPreference<Preference>("third_party_notices")?.setOnPreferenceClickListener {
            val text = resources.openRawResource(R.raw.third_party_notices).bufferedReader().use { it.readText() }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_notices)
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            true
        }
        findPreference<Preference>("personal_dictionary")?.setOnPreferenceClickListener {
            (requireActivity() as SettingsActivity).showPersonalDictionary()
            true
        }
        findPreference<Preference>("enable_keyboard")?.setOnPreferenceClickListener {
            val manager = requireContext().getSystemService(InputMethodManager::class.java)
            if (manager.hasKeyboardEnabled()) {
                manager.showInputMethodPicker()
            } else {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
            true
        }
        findPreference<ListPreference>(AppTheme.PREF_KEY)?.summaryProvider =
            Preference.SummaryProvider<ListPreference> { preference ->
                val value = AppTheme.selection(preference.value)
                val name = preference.entries[preference.findIndexOfValue(value)]
                getString(R.string.settings_theme_summary, name)
            }
        for (key in listOf("height_portrait", "height_landscape", "floating_width")) {
            showSeekValue(key) { getString(R.string.settings_percent, it) }
        }
        showSeekValue(PREF_LONG_PRESS_DELAY) { getString(R.string.settings_milliseconds, it * LONG_PRESS_DELAY_STEP_MS) }
        showSeekValue(PREF_VIBRATION_MS) {
            if (it == 0) getString(R.string.settings_system_default) else getString(R.string.settings_milliseconds, it)
        }
        showSeekValue(PREF_SOUND_VOLUME) {
            if (it == 0) getString(R.string.settings_system_default) else getString(R.string.settings_percent, it)
        }
        findPreference<Preference>("version")?.summary = getString(
            R.string.settings_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE
        )
        findPreference<EditTextPreference>(PREF_BLOCKED_WORDS)?.apply {
            setOnBindEditTextListener { input ->
                input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                input.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                input.filters = arrayOf(android.text.InputFilter.LengthFilter(8000))
            }
            setOnPreferenceChangeListener { _, submitted ->
                val blocked = blockWords(submitted as? String ?: "")
                val store = requireContext().learnedWords()
                runCatching { store.scopes().forEach { scope -> blocked.forEach { store.remove(scope, it) } } }.isSuccess
            }
        }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        scrollToSearchTarget()
    }

    override fun refresh() {
        val context = context ?: return
        PackRepository.ensureLoaded(context)
        val available = PackRepository.typingMethods()
        val usingFallback = available.singleOrNull()?.fallback == true
        val saved = prefs.getStringSet(LanguageSettings.PREF_ENABLED, null)
        val enabled = LanguageSettings.enabled(available, saved)
        val current = LanguageSettings.current(
            enabled, prefs.getString(LanguageSettings.PREF_CURRENT, null) ?: PackRepository.defaultInputMethod()
        )
        val labels = methodLabels(available)
        findPreference<ListPreference>(PREF_SECONDARY_LANGUAGE)?.apply {
            val choices = available.filter { it.language != current?.language && !it.direct &&
                (it.transliterationId != null || it.dictionaryId != null) }
            entries = (listOf(getString(R.string.pref_secondary_off)) + choices.map { labels.getValue(it.id) }).toTypedArray()
            entryValues = (listOf("") + choices.map { it.id }).toTypedArray()
            summaryProvider = Preference.SummaryProvider<ListPreference> { it.entry ?: getString(R.string.pref_secondary_off) }
        }
        findPreference<Preference>(LanguageSettings.PREF_CURRENT)?.apply {
            summary = if (usingFallback) getString(R.string.settings_style_basic_summary) else labels[current?.id]
            isSelectable = !usingFallback
            setOnPreferenceClickListener {
                val selected = enabled.indexOf(current)
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.settings_current_style)
                    .setSingleChoiceItems(enabled.map { labels.getValue(it.id) }.toTypedArray(), selected) { dialog, which ->
                        prefs.edit().putString(LanguageSettings.PREF_CURRENT, enabled[which].id).apply()
                        dialog.dismiss()
                        refresh()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                true
            }
        }
        findPreference<Preference>(LanguageSettings.PREF_ENABLED)?.apply {
            summary = if (usingFallback) getString(R.string.settings_style_basic_globe) else {
                resources.getQuantityString(R.plurals.settings_globe_summary, available.size, enabled.size, available.size)
            }
            isSelectable = !usingFallback
            setOnPreferenceClickListener {
                showGlobeChoices(available, enabled, labels)
                true
            }
        }
        val manager = context.getSystemService(InputMethodManager::class.java)
        findPreference<Preference>("enable_keyboard")?.setSummary(
            if (manager.hasKeyboardEnabled()) R.string.settings_keyboard_choose_summary else R.string.settings_keyboard_setup_summary
        )
    }

    private fun showGlobeChoices(
        available: List<InputMethodInfo>, enabled: List<InputMethodInfo>, labels: Map<String, String>
    ) {
        val chosen = enabled.mapTo(mutableSetOf()) { it.id }
        val shown = available.map { it.id }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_globe_styles)
            .setMultiChoiceItems(
                shown.map(labels::getValue).toTypedArray(),
                BooleanArray(shown.size) { shown[it] in chosen }
            ) { dialog, which, checked ->
                if (checked) chosen.add(shown[which]) else chosen.remove(shown[which])
                (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = chosen.isNotEmpty()
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val saved = prefs.getStringSet(LanguageSettings.PREF_ENABLED, null)
                val updated = LanguageSettings.updateEnabled(saved, shown.toSet(), chosen)
                if (updated != null) {
                    prefs.edit().putStringSet(LanguageSettings.PREF_ENABLED, updated).apply()
                    refresh()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSeekValue(key: String, label: (Int) -> String) {
        val preference = findPreference<SeekBarPreference>(key) ?: return
        preference.summary = label(preference.value)
        preference.setOnPreferenceChangeListener { _, value ->
            preference.summary = label(value as Int)
            true
        }
    }

    private fun methodLabels(methods: List<InputMethodInfo>): Map<String, String> {
        val locale = resources.configuration.locales[0]
        val groups = methods.groupBy { method ->
            if (method.fallback) return@groupBy getString(R.string.settings_style_basic_english)
            val language = method.language?.let { Locale.forLanguageTag(it).getDisplayLanguage(locale) }
                ?.takeIf { it.isNotBlank() } ?: method.name
            getString(when {
                method.direct -> R.string.settings_style_native
                method.transliterationId != null -> R.string.settings_style_phonetic
                else -> R.string.settings_style_latin
            }, language)
        }
        return groups.flatMap { (label, matching) ->
            matching.map { method -> method.id to if (matching.size == 1) label else {
                getString(R.string.settings_style_named, label, method.name)
            } }
        }.toMap()
    }

    private fun InputMethodManager.hasKeyboardEnabled(): Boolean =
        enabledInputMethodList.any { it.packageName == requireContext().packageName }
}
