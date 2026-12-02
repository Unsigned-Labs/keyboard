package `in`.unsigned.keyboard.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.voice.DEFAULT_SILENCE_MS
import `in`.unsigned.keyboard.voice.PREF_VOICE_LANGUAGE
import `in`.unsigned.keyboard.voice.PREF_VOICE_SILENCE_MS
import `in`.unsigned.keyboard.voice.VOICE_LANGUAGE_AUTO
import `in`.unsigned.keyboard.voice.VoiceModels
import java.util.Locale

/** Voice typing: installed models (downloaded only through the registry page), language, auto-stop. */
class VoiceSettingsFragment : PreferenceFragmentCompat() {
    private val prefs get() = preferenceManager.sharedPreferences!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        wrapPreferenceScreenWithHeader(super.onCreateView(inflater, container, savedInstanceState), "Voice typing", "Offline speech recognition on this device.")

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        render()
    }

    override fun onResume() { super.onResume(); render() }

    private fun row(title: String, summary: String, action: (() -> Unit)? = null) = Preference(requireContext()).apply {
        this.title = title; this.summary = summary; isIconSpaceReserved = false; isPersistent = false
        isSelectable = action != null
        if (action != null) setOnPreferenceClickListener { action(); true }
    }

    private fun render() {
        if (context == null) return
        val context = requireContext()
        preferenceScreen.removeAll()
        preferenceScreen.addPreference(row("Privacy", "Speech is recognised on this device by an offline Whisper model. Audio is never stored or sent. Recording stops when you leave the field or hide the keyboard; it is off in password and incognito fields."))
        val models = VoiceModels.installed(context)
        val selected = VoiceModels.selected(context, prefs.getString(VoiceModels.PREF_MODEL, null))
        if (models.isEmpty()) {
            preferenceScreen.addPreference(row("No voice model installed", "Models are not included in the app. Download one from the pack registry (explicit opt-in)."))
        }
        for (model in models) {
            val mark = if (model.id == selected?.id) "In use · " else ""
            preferenceScreen.addPreference(row("${model.name} ${model.version}",
                "$mark${model.languages.joinToString { language(it) }}\n${model.license} · ${model.file.length() / (1024 * 1024)} MiB") {
                MaterialAlertDialogBuilder(context).setTitle(model.name)
                    .setMessage("${model.id} ${model.version}\nLanguages: ${model.languages.joinToString { language(it) }}\nSHA-256: ${model.sha256}\n\nLicence: ${model.license}\n${model.attribution}")
                    .setPositiveButton("Use this model") { _, _ -> prefs.edit().putString(VoiceModels.PREF_MODEL, model.id).apply(); render() }
                    .setNeutralButton("Remove") { _, _ ->
                        VoiceModels.remove(context, model.id)
                        if (prefs.getString(VoiceModels.PREF_MODEL, null) == model.id) prefs.edit().remove(VoiceModels.PREF_MODEL).apply()
                        render()
                    }
                    .setNegativeButton(android.R.string.cancel, null).show()
            })
        }
        preferenceScreen.addPreference(row("Get voice models", "Opens the pack registry filtered to voice models. Nothing is downloaded until you confirm.") {
            (activity as? SettingsActivity)?.showRegistry(VOICE_KIND)
        })
        val languages = selected?.languages.orEmpty()
        preferenceScreen.addPreference(ListPreference(context).apply {
            key = PREF_VOICE_LANGUAGE; title = "Voice language"; isIconSpaceReserved = false
            entries = (listOf("Match typing language") + languages.map { language(it) }).toTypedArray()
            entryValues = (listOf(VOICE_LANGUAGE_AUTO) + languages).toTypedArray()
            setDefaultValue(VOICE_LANGUAGE_AUTO)
            if (prefs.getString(PREF_VOICE_LANGUAGE, VOICE_LANGUAGE_AUTO) !in entryValues) value = VOICE_LANGUAGE_AUTO
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            isEnabled = languages.isNotEmpty()
        })
        preferenceScreen.addPreference(ListPreference(context).apply {
            key = PREF_VOICE_SILENCE_MS; title = "Stop after silence"; isIconSpaceReserved = false
            entries = arrayOf("Off (tap Stop)", "1 second", "2 seconds", "3 seconds", "5 seconds")
            entryValues = arrayOf("0", "1000", "2000", "3000", "5000")
            setDefaultValue(DEFAULT_SILENCE_MS.toString())
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        })
    }

    private fun language(tag: String) = Locale.forLanguageTag(tag).getDisplayName(Locale.getDefault()).ifEmpty { tag } + " ($tag)"

    companion object { const val VOICE_KIND = "speech_to_text" }
}
