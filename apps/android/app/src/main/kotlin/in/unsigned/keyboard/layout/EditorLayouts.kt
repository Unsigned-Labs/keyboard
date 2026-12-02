package `in`.unsigned.keyboard.layout

import android.text.InputType
import `in`.unsigned.keyboard.packs.BasicEnglish

/** Transient layouts selected by the editor, never by the saved typing-style setting. */
internal object EditorLayouts {
    const val PAD_ID = "editor:pad"

    fun forInputType(type: Int): KeyboardLayout? {
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER -> {
                val pin = variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                val signed = !pin && type and InputType.TYPE_NUMBER_FLAG_SIGNED != 0
                val decimal = !pin && type and InputType.TYPE_NUMBER_FLAG_DECIMAL != 0
                pad(if (signed) "-" else "", if (decimal) "." else "")
            }
            InputType.TYPE_CLASS_PHONE -> pad("*", "#", phone = true)
            InputType.TYPE_CLASS_TEXT -> when (variation) {
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> literal("@", domains = true)
                InputType.TYPE_TEXT_VARIATION_URI -> literal("/", domains = true)
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> literal(",")
                else -> null
            }
            else -> null
        }
    }

    private fun text(value: String) = Key(value, output = value)
    private fun chars(value: String) = value.map { text(it.toString()) }
    private fun literal(shortcut: String, domains: Boolean = false): KeyboardLayout {
        val base = BasicEnglish.layout
        val letters = base.pages.first()
        val bottom = letters.rows.last().keys.flatMap { key ->
            when {
                key.action == KeyAction.SPACE -> listOf(key.copy(width = if (domains) 3f else 4f))
                key.output == "," -> listOf(text(shortcut))
                domains && key.output == "." -> listOf(key, domainKey)
                else -> listOf(key)
            }
        }
        val row = bottom.take(1) + Key("🌐", action = KeyAction.NEXT_INPUT_METHOD) + bottom.drop(1)
        return base.copy(pages = listOf(letters.copy(rows = letters.rows.dropLast(1) + KeyRow(row))))
    }

    private val domainKey = Key(".com", output = ".com", shiftLabel = ".com", shiftOutput = ".com",
        width = 1.5f, longPress = listOf(".org", ".net", ".edu", ".gov"))

    private fun pad(left: String, right: String, phone: Boolean = false): KeyboardLayout {
        val delete = Key("⌫", action = KeyAction.DELETE)
        val enter = Key("↵", action = KeyAction.ENTER)
        fun fullRow(keys: List<Key>) = KeyRow(keys.map { it.copy(width = 3f / keys.size) })
        val rows = listOf("123", "456", "789").map { KeyRow(chars(it)) } + if (phone) {
            listOf(KeyRow(listOf(text(left), text("0").copy(longPress = listOf("+")), text(right))),
                fullRow(listOf(delete, enter)))
        } else {
            listOf(fullRow(chars(left + "0" + right) + listOf(delete, enter)))
        }
        return KeyboardLayout(PAD_ID, "Number pad", LayoutInput.LATIN, emptySet(), listOf(LayoutPage("pad", rows)))
    }
}
