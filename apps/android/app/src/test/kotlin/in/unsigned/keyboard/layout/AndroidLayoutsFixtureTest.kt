package `in`.unsigned.keyboard.layout

import android.text.InputType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Pins the symbols pages and editor layouts built in Kotlin today to
 * core/tests/fixtures/android-layouts.json, which the packs that replace them must reproduce.
 */
class AndroidLayoutsFixtureTest {
    private val fixture = JSONObject(File("../../../core/tests/fixtures/android-layouts.json").readText())

    /** Widths such as 3/5 are floats in Kotlin and doubles in the fixture. */
    private fun rounded(value: Double) = Math.round(value * 1000) / 1000.0

    private fun projection(layout: KeyboardLayout): Map<String, Any?> = mapOf(
        "name" to layout.name,
        "pages" to layout.pages.map { page ->
            mapOf("id" to page.id, "rows" to page.rows.map { row ->
                mapOf("offset" to row.offset.toDouble(), "keys" to row.keys.map { key ->
                    listOf(key.label, key.output, key.shiftLabel, key.shiftOutput, key.longPress,
                        rounded(key.width.toDouble()), key.action?.name?.lowercase(), key.target)
                })
            })
        }
    )

    private fun expected(id: String): Map<String, Any?> {
        val layout = fixture.getJSONObject(id)
        fun JSONObject.text(name: String): String? = if (isNull(name)) null else getString(name)
        return mapOf(
            "name" to layout.getString("name"),
            "pages" to (0 until layout.getJSONArray("pages").length()).map { p ->
                val page = layout.getJSONArray("pages").getJSONObject(p)
                mapOf("id" to page.getString("id"), "rows" to (0 until page.getJSONArray("rows").length()).map { r ->
                    val row = page.getJSONArray("rows").getJSONObject(r)
                    mapOf("offset" to row.getDouble("offset"), "keys" to (0 until row.getJSONArray("keys").length()).map { k ->
                        val key = row.getJSONArray("keys").getJSONObject(k)
                        val shift = key.optJSONObject("shift")
                        val alternatives = key.getJSONArray("long_press")
                        listOf(key.getString("label"), key.text("output"), shift?.getString("label"),
                            shift?.getString("output"), (0 until alternatives.length()).map(alternatives::getString),
                            rounded(key.getDouble("width")), key.text("action"), key.text("target"))
                    })
                })
            }
        )
    }

    @Test fun symbolPagesMatchTheFixture() {
        assertEquals(expected("in.unsigned.layout.symbols"), projection(SymbolPages.layout))
    }

    @Test fun editorLayoutsMatchTheFixture() {
        val text = InputType.TYPE_CLASS_TEXT
        val number = InputType.TYPE_CLASS_NUMBER
        for ((type, id) in listOf(
            number to "pad.numeric",
            (number or InputType.TYPE_NUMBER_VARIATION_PASSWORD) to "pad.numeric",
            (number or InputType.TYPE_NUMBER_FLAG_SIGNED) to "pad.numeric-signed",
            (number or InputType.TYPE_NUMBER_FLAG_DECIMAL) to "pad.decimal",
            (number or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL) to "pad.decimal-signed",
            InputType.TYPE_CLASS_PHONE to "pad.tel",
            (text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS) to "email",
            (text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS) to "email",
            (text or InputType.TYPE_TEXT_VARIATION_URI) to "url",
            (text or InputType.TYPE_TEXT_VARIATION_PASSWORD) to "password",
            (text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) to "password"
        )) {
            assertEquals(id, expected("in.unsigned.layout.$id"), projection(checkNotNull(EditorLayouts.forInputType(type))))
        }
    }
}
