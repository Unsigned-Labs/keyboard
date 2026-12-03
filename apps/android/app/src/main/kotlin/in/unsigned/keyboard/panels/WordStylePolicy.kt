package `in`.unsigned.keyboard.panels

import android.text.InputType

internal const val WORDSTYLE_MAX_CHARS = 80
internal const val WORDSTYLE_MIME_PNG = "image/png"

/**
 * Pure-JVM policy and preset metadata for offline WordStyles (styled text rendered locally as PNG).
 * No network calls, no remote fonts, no third-party stickers or GIFs.
 */
internal enum class WordStylePreset(
    val id: String,
    val label: String,
    val backgroundColor: Int,
    val foregroundColor: Int,
    val accentColor: Int,
    val borderColor: Int,
    val useThemeColors: Boolean = false,
) {
    INK(
        id = "ink",
        label = "Ink",
        backgroundColor = 0xFF111111.toInt(),
        foregroundColor = 0xFFFFFFFF.toInt(),
        accentColor = 0xFF555555.toInt(),
        borderColor = 0xFF333333.toInt(),
    ),
    PAPER(
        id = "paper",
        label = "Paper",
        backgroundColor = 0xFFFFFFFF.toInt(),
        foregroundColor = 0xFF111111.toInt(),
        accentColor = 0xFF111111.toInt(),
        borderColor = 0xFF111111.toInt(),
    ),
    EDITORIAL(
        id = "editorial",
        label = "Editorial",
        backgroundColor = 0xFFF5F2EA.toInt(),
        foregroundColor = 0xFF1A1A1A.toInt(),
        accentColor = 0xFF4A4A4A.toInt(),
        borderColor = 0xFFD4CFC2.toInt(),
    ),
    STAMP(
        id = "stamp",
        label = "Stamp",
        backgroundColor = 0xFFFAFAFA.toInt(),
        foregroundColor = 0xFF111111.toInt(),
        accentColor = 0xFF111111.toInt(),
        borderColor = 0xFF111111.toInt(),
    ),
    MONO(
        id = "mono",
        label = "Mono",
        backgroundColor = 0xFFEFEFEF.toInt(),
        foregroundColor = 0xFF141414.toInt(),
        accentColor = 0xFF666666.toInt(),
        borderColor = 0xFFB8B8B8.toInt(),
    ),
    BANNER(
        id = "banner",
        label = "Banner",
        backgroundColor = 0xFF1E222A.toInt(),
        foregroundColor = 0xFFF4F6FA.toInt(),
        accentColor = 0xFF8C96A8.toInt(),
        borderColor = 0xFF3A4150.toInt(),
    ),
    OUTLINE(
        id = "outline",
        label = "Outline",
        backgroundColor = 0xFFFFFFFF.toInt(),
        foregroundColor = 0xFF111111.toInt(),
        accentColor = 0xFF111111.toInt(),
        borderColor = 0xFF222222.toInt(),
    ),
    THEME(
        id = "theme",
        label = "Theme",
        backgroundColor = 0xFF222222.toInt(),
        foregroundColor = 0xFFFFFFFF.toInt(),
        accentColor = 0xFF888888.toInt(),
        borderColor = 0xFF444444.toInt(),
        useThemeColors = true,
    ),
}

internal object WordStylePolicy {
    /** True when the host editor advertises PNG or wildcard image commitContent support. */
    fun supportsImageMimeType(mimeTypes: Array<String>?): Boolean {
        if (mimeTypes.isNullOrEmpty()) return false
        return mimeTypes.any { raw ->
            val mime = raw.trim().lowercase()
            mime == WORDSTYLE_MIME_PNG || mime == "image/*" || mime == "*/*"
        }
    }

    /** True for password / sensitive fields where rich styled-image sharing must stay blocked. */
    fun isSensitiveInputType(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (cls) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /** Returns an honest user-facing reason if WordStyles cannot send images to the active field. */
    fun blockedReason(
        inputType: Int,
        mimeTypes: Array<String>?,
        hasSession: Boolean,
    ): String? {
        if (!hasSession) return "No text field is active"
        if (isSensitiveInputType(inputType)) return "Styled images are disabled in password fields"
        if (!supportsImageMimeType(mimeTypes)) return "This app doesn't accept styled images"
        return null
    }

    /** Trims, collapses repeated whitespace, and enforces [WORDSTYLE_MAX_CHARS]. */
    fun normalizeText(raw: String): String {
        val collapsed = raw.trim().replace(Regex("\\s+"), " ")
        return if (collapsed.length <= WORDSTYLE_MAX_CHARS) collapsed else collapsed.substring(0, WORDSTYLE_MAX_CHARS).trimEnd()
    }

    /** Picks a crisp display text size (in px for the 640px card) based on grapheme/character count. */
    fun textSizePx(length: Int): Float = when {
        length <= 8 -> 72f
        length <= 16 -> 60f
        length <= 28 -> 48f
        length <= 48 -> 40f
        else -> 34f
    }
}
