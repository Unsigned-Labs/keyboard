package `in`.unsigned.keyboard.theme

import `in`.unsigned.keyboard.packs.PackRepository

/**
 * Color scheme for the keyboard UI, inspired by Material Design 3.
 * Provides comprehensive theming support for all keyboard components.
 */
data class KeyboardColorScheme(
    // Background colors
    val keyboardBackground: Int,
    val keyboardSeparator: Int,

    // Key colors
    val keyNormal: Int,
    val keyFunctional: Int,
    val keyAction: Int,

    // Pressed states
    val keyNormalPressed: Int,
    val keyFunctionalPressed: Int,
    val keyActionPressed: Int,

    // Text colors
    val textPrimary: Int,
    val textSecondary: Int,
    val textHint: Int,
    val textOnPressed: Int,
    val textOnAction: Int,

    // Accent colors
    val accentPrimary: Int,
    val accentSecondary: Int,

    // Shadow and border
    val shadow: Int,
    val border: Int
) {
    companion object {
        /** Colours resolved by the core from the installed DTCG theme pack. */
        fun fromTokens(tokens: Map<String, Int>) = KeyboardColorScheme(
            keyboardBackground = tokens.getValue("md.sys.color.surface-container"),
            keyboardSeparator = tokens.getValue("keyboard.separator"),
            keyNormal = tokens.getValue("keyboard.key.normal"),
            keyFunctional = tokens.getValue("keyboard.key.functional"),
            keyAction = tokens.getValue("keyboard.key.action"),
            keyNormalPressed = tokens.getValue("keyboard.key.normal-pressed"),
            keyFunctionalPressed = tokens.getValue("keyboard.key.functional-pressed"),
            keyActionPressed = tokens.getValue("keyboard.key.action-pressed"),
            textPrimary = tokens.getValue("md.sys.color.on-surface"),
            textSecondary = tokens.getValue("md.sys.color.on-surface-variant"),
            textHint = tokens.getValue("keyboard.text.hint"),
            textOnPressed = tokens.getValue("keyboard.text.on-pressed"),
            textOnAction = tokens.getValue("md.sys.color.on-primary"),
            accentPrimary = tokens.getValue("md.sys.color.primary"),
            accentSecondary = tokens.getValue("md.sys.color.secondary"),
            shadow = tokens.getValue("md.sys.color.shadow"),
            border = tokens.getValue("md.sys.color.outline")
        )

        /** Safe built-in fallback if pack loading fails, preventing a crash loop on IME start. */
        fun fallback(dark: Boolean): KeyboardColorScheme = if (dark) KeyboardColorScheme(
            keyboardBackground = 0xFF141416.toInt(),
            keyboardSeparator = 0xFF2E2E34.toInt(),
            keyNormal = 0xFF26262B.toInt(),
            keyFunctional = 0xFF1E1E22.toInt(),
            keyAction = 0xFF3B82F6.toInt(),
            keyNormalPressed = 0xFF3A3A42.toInt(),
            keyFunctionalPressed = 0xFF303038.toInt(),
            keyActionPressed = 0xFF2563EB.toInt(),
            textPrimary = 0xFFF4F4F5.toInt(),
            textSecondary = 0xFFA1A1AA.toInt(),
            textHint = 0xFF71717A.toInt(),
            textOnPressed = 0xFFFFFFFF.toInt(),
            textOnAction = 0xFFFFFFFF.toInt(),
            accentPrimary = 0xFF3B82F6.toInt(),
            accentSecondary = 0xFF60A5FA.toInt(),
            shadow = 0x55000000,
            border = 0xFF3F3F46.toInt(),
        ) else KeyboardColorScheme(
            keyboardBackground = 0xFFE8EAED.toInt(),
            keyboardSeparator = 0xFFC7CBD1.toInt(),
            keyNormal = 0xFFFFFFFF.toInt(),
            keyFunctional = 0xFFD5D9DF.toInt(),
            keyAction = 0xFF1D4ED8.toInt(),
            keyNormalPressed = 0xFFD8DCE0.toInt(),
            keyFunctionalPressed = 0xFFBFC5CE.toInt(),
            keyActionPressed = 0xFF1E40AF.toInt(),
            textPrimary = 0xFF18181B.toInt(),
            textSecondary = 0xFF52525B.toInt(),
            textHint = 0xFF71717A.toInt(),
            textOnPressed = 0xFF09090B.toInt(),
            textOnAction = 0xFFFFFFFF.toInt(),
            accentPrimary = 0xFF1D4ED8.toInt(),
            accentSecondary = 0xFF2563EB.toInt(),
            shadow = 0x2E000000,
            border = 0xFFB8BEC7.toInt(),
        )
    }
}

/**
 * Available theme options
 */
enum class KeyboardTheme {
    DEFAULT_LIGHT,
    DEFAULT_DARK;

    fun getColorScheme(): KeyboardColorScheme {
        return when (this) {
            DEFAULT_LIGHT -> PackRepository.colorScheme(false) ?: KeyboardColorScheme.fallback(false)
            DEFAULT_DARK -> PackRepository.colorScheme(true) ?: KeyboardColorScheme.fallback(true)
        }
    }

    fun getDisplayName(): String {
        return when (this) {
            DEFAULT_LIGHT -> "Light"
            DEFAULT_DARK -> "Dark"
        }
    }
}
