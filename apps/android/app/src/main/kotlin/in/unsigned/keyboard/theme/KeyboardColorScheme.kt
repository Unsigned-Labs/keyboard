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
            DEFAULT_LIGHT -> checkNotNull(PackRepository.colorScheme(false))
            DEFAULT_DARK -> checkNotNull(PackRepository.colorScheme(true))
        }
    }

    fun getDisplayName(): String {
        return when (this) {
            DEFAULT_LIGHT -> "Light"
            DEFAULT_DARK -> "Dark"
        }
    }
}
