package `in`.unsigned.keyboard.theme

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.zip.ZipInputStream

class ThemePackTest {
    @Test fun createsStandardZipWithHashedDtCgAndExplicitImageLicense() {
        val bytes = ThemePack.create("org.example.theme.test", "Ocean", false, mapOf("md.sys.color.primary" to 0xff123456.toInt()), 2, byteArrayOf(1, 2, 3), .6, "CC0-1.0", "Test photographer")
        val files = mutableMapOf<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; files[entry.name] = zip.readBytes() }
        }
        assertEquals(setOf("pack.json", "tokens.json", "background.png"), files.keys)
        val manifest = JSONObject(files.getValue("pack.json").decodeToString())
        assertEquals("CC0-1.0", manifest.getString("license"))
        assertEquals("org.example.theme.test", manifest.getString("id"))
        val tokens = JSONObject(files.getValue("tokens.json").decodeToString())
        assertEquals("srgb", tokens.getJSONObject("md").getJSONObject("sys").getJSONObject("color").getJSONObject("primary").getJSONObject("$"+"value").getString("colorSpace"))
        assertEquals(.6, tokens.getJSONObject("$"+"extensions").getJSONObject("in.unsigned.keyboard").getJSONObject("background").getDouble("brightness"), 0.0)
        val listed = manifest.getJSONArray("files")
        for (i in 0 until listed.length()) {
            val f = listed.getJSONObject(i);val data = files.getValue(f.getString("path"))
            assertEquals(data.size.toLong(), f.getLong("size"))
            assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }, f.getString("sha256"))
        }
    }
}
