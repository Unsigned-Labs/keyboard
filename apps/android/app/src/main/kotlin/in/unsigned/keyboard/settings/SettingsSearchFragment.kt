package `in`.unsigned.keyboard.settings

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.PREF_SECONDARY_LANGUAGE
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.ToolbarActions
import `in`.unsigned.keyboard.PREF_TOOLBAR_ACTIONS
import `in`.unsigned.keyboard.packs.PackRepository

/** Rebuild on entry from the current XML and installed packs, not a second static settings list. */
class SettingsSearchFragment : PreferenceFragmentCompat() {
    private var query = ""
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        query = savedInstanceState?.getString("query").orEmpty()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val list = super.onCreateView(inflater, container, savedInstanceState)
        return LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            addView(EditText(context).apply {
                setHint(R.string.settings_search)
                contentDescription = getString(R.string.settings_search)
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                if (android.os.Build.VERSION.SDK_INT >= 26) imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                setSingleLine()
                setText(query)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { query = s.toString(); render() }
                    override fun afterTextChanged(s: Editable?) {}
                })
            })
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    override fun onResume() { super.onResume(); render() }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("query", query); super.onSaveInstanceState(outState) }

    private fun entries(): List<SettingsSearchEntry> {
        val context = requireContext()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        PackRepository.ensureLoaded(context)
        val methods = PackRepository.typingMethods()
        val rows = mutableListOf<SettingsSearchEntry>()
        // Use the public resource parser; PreferenceManager's inflater is library-private.
        val xml = resources.getXml(R.xml.configure_preferences)
        xml.use {
            var event = xml.eventType
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (event == org.xmlpull.v1.XmlPullParser.START_TAG && xml.name !in setOf("PreferenceCategory", "PreferenceScreen")) {
                    val attrs = context.obtainStyledAttributes(android.util.Xml.asAttributeSet(xml), R.styleable.SearchPreference)
                    try {
                        val key = attrs.getString(R.styleable.SearchPreference_android_key)
                        if (key != null && key != "settings_search") {
                            val choices = when (key) {
                                "input_method", "enabled_input_methods", PREF_SECONDARY_LANGUAGE -> methods.joinToString(" ") { it.name + " " + it.language.orEmpty() }
                                else -> attrs.getTextArray(R.styleable.SearchPreference_android_entries)?.joinToString(" ").orEmpty()
                            }
                            rows += SettingsSearchEntry("configure", key, attrs.getString(R.styleable.SearchPreference_android_title).orEmpty(),
                                "${attrs.getString(R.styleable.SearchPreference_android_summary).orEmpty()} $choices ${prefs.all[key]?.toString().orEmpty()}")
                        }
                    } finally { attrs.recycle() }
                }
                event = xml.next()
            }
        }
        for (pack in PackRepository.packs()) {
            val name = resourceDisplayName(context, pack)
            rows += SettingsSearchEntry("resources", "pack:${pack.id}", name, "${getString(R.string.settings_resources)} ${pack.id} ${pack.kind} ${pack.version}")
            if (pack.removable && !pack.removed) rows += SettingsSearchEntry("resources", "pack_enabled:${pack.id}", getString(R.string.settings_resource_enabled, name), getString(R.string.settings_resources))
        }
        for (entry in ToolbarActions.parse(prefs.getString(PREF_TOOLBAR_ACTIONS, null))) {
            rows += SettingsSearchEntry("toolbar", entry.action.id, getString(entry.action.label), getString(R.string.settings_toolbar_actions))
        }
        return rows
    }

    private fun render() {
        if (!isAdded) return
        preferenceScreen.removeAll()
        for (entry in SettingsSearch.match(entries(), query)) {
            preferenceScreen.addPreference(Preference(requireContext()).apply {
                title = entry.title
                summary = entry.summary
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    (requireActivity() as SettingsActivity).showSearchTarget(entry.page, entry.key)
                    true
                }
            })
        }
        if (preferenceScreen.preferenceCount == 0) preferenceScreen.addPreference(Preference(requireContext()).apply {
            setTitle(if (query.isBlank()) R.string.settings_search_hint else R.string.settings_search_empty)
            isSelectable = false
            isIconSpaceReserved = false
        })
    }
}

/** A result scrolls to its real current row; opening it never toggles a setting. */
internal fun PreferenceFragmentCompat.scrollToSearchTarget() {
    val key = arguments?.getString("search_key") ?: return
    if (findPreference<Preference>(key) != null) scrollToPreference(key)
}
