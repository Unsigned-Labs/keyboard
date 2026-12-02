package `in`.unsigned.keyboard

import android.os.Build
import android.service.textservice.SpellCheckerService
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.packs.PackRepository
import org.json.JSONObject

/** Optional Android system checker. It never learns; unsupported text is not marked as a typo. */
class UnsignedSpellCheckerService : SpellCheckerService() {
    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(this) }

    override fun createSession(): Session = object : Session() {
        override fun onCreate() = Unit

        override fun onGetSuggestions(textInfo: TextInfo?, suggestionsLimit: Int): SuggestionsInfo {
            val text = textInfo?.text ?: return neutral()
            val sessionLocale = locale.orEmpty()
            if (prefs.getBoolean(PREF_INCOGNITO, false)) return neutral()
            PackRepository.ensureLoaded(this@UnsignedSpellCheckerService)
            val result = JSONObject(Engine.spell(sessionLocale, text, suggestionsLimit))
            val attribute = when (result.getString("status")) {
                "in_dictionary" -> SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY
                "typo" -> SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
                else -> return neutral()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportedAttributes and attribute == 0) return neutral()
            val suggestions = result.getJSONArray("suggestions")
            return SuggestionsInfo(attribute, (0 until suggestions.length()).map(suggestions::getString).toTypedArray())
        }
    }

    private fun neutral() = SuggestionsInfo(0, null)
}
