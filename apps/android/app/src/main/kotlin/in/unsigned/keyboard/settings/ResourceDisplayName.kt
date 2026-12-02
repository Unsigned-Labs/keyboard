package `in`.unsigned.keyboard.settings

import android.content.Context
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.packs.PackInfo
import java.util.Locale

internal fun resourceDisplayName(context: Context, pack: PackInfo): String {
    if (pack.imported || pack.kind !in setOf("dictionary", "transliteration")) return pack.name
    val tag = pack.language ?: return pack.name
    val language = Locale.forLanguageTag(tag).getDisplayLanguage(context.resources.configuration.locales[0])
    val labeledLanguage = if (pack.kind == "dictionary" && tag != "en" && pack.id.endsWith(".latin")) {
        "$language (Latin)"
    } else {
        language
    }
    val kind = if (pack.kind == "dictionary") R.string.settings_resource_kind_dictionary else R.string.settings_resource_kind_phonetic
    return context.getString(R.string.settings_resource_row_summary, labeledLanguage, context.getString(kind))
}
