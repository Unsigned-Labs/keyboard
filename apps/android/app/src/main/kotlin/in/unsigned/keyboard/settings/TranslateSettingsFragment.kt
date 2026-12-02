package `in`.unsigned.keyboard.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.registry.RegistryPack
import `in`.unsigned.keyboard.translate.TranslationModels
import `in`.unsigned.keyboard.translate.translateDirectionLabel

/** Translation: installed models (downloaded only through the registry page) and what they offer. */
class TranslateSettingsFragment : PreferenceFragmentCompat() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        wrapPreferenceScreenWithHeader(super.onCreateView(inflater, container, savedInstanceState), "Translate", "On-device translation models.")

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
        preferenceScreen.addPreference(row("Privacy", "Text is translated on this device by an offline model. It is never sent anywhere, stored or learned from. Translation is off in password fields."))
        val models = TranslationModels.installed(context)
        if (models.isEmpty()) {
            preferenceScreen.addPreference(row("No translation model installed", "Models are not included in the app. Download them from the pack registry (explicit opt-in)."))
        }
        for (model in models) {
            val directions = model.sourceLanguages.flatMap { s -> model.targetLanguages.filter { it != s }.map { t -> translateDirectionLabel(s, t) } }
            preferenceScreen.addPreference(row("${model.name} ${model.version}", "${directions.joinToString()}\n${model.license} · ${model.file.length() / (1024 * 1024)} MiB") {
                MaterialAlertDialogBuilder(context).setTitle(model.name)
                    .setMessage("${model.id} ${model.version}\n${directions.joinToString("\n")}\nSHA-256: ${model.sha256}\n\nLicence: ${model.license}\n${model.attribution}")
                    .setNeutralButton("Remove") { _, _ -> TranslationModels.remove(context, model.id); render() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            })
        }
        preferenceScreen.addPreference(row("Get translation models", "Opens the pack registry filtered to translation models. Nothing is downloaded until you confirm.") {
            (activity as? SettingsActivity)?.showRegistry(RegistryPack.TRANSLATION)
        })
    }
}
