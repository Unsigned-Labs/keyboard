package `in`.unsigned.keyboard.layout

import android.text.InputType

/** The layout role an editor asks for, shown instead of the saved typing style; null for none. */
internal object EditorLayouts {
    fun roleForInputType(type: Int): LayoutRole? {
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER -> {
                val pin = variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                val signed = !pin && type and InputType.TYPE_NUMBER_FLAG_SIGNED != 0
                val decimal = !pin && type and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0
                when {
                    signed && decimal -> LayoutRole.DECIMAL_SIGNED
                    decimal -> LayoutRole.DECIMAL
                    signed -> LayoutRole.NUMERIC_SIGNED
                    else -> LayoutRole.NUMERIC
                }
            }
            InputType.TYPE_CLASS_PHONE -> LayoutRole.TEL
            InputType.TYPE_CLASS_TEXT -> when (variation) {
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> LayoutRole.EMAIL
                InputType.TYPE_TEXT_VARIATION_URI -> LayoutRole.URL
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> LayoutRole.PASSWORD
                else -> null
            }
            else -> null
        }
    }
}
