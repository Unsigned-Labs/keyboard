package `in`.unsigned.keyboard.theme

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Author standard ZIP+DTCG content, then validate/install through the shared core as any import. */
object ThemePack {
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun create(id: String, name: String, dark: Boolean, colors: Map<String, Int>, border: Int,
               image: ByteArray?, brightness: Double, license: String, attribution: String): ByteArray {
        require(name.isNotBlank() && name.length <= 80)
        require(border in 0..8 && brightness.isFinite() && brightness in 0.0..1.0)
        require(license.isNotBlank() && attribution.isNotBlank())
        require(image == null || image.size <= 8 * 1024 * 1024)
        val tokens = JSONObject()
        fun token(path: String, value: JSONObject) {
            val parts = path.split('.')
            var group = tokens
            for (part in parts.dropLast(1)) {
                if (!group.has(part)) group.put(part, JSONObject())
                group = group.getJSONObject(part)
            }
            group.put(parts.last(), value)
        }
        for ((path, argb) in colors) {
            val value = JSONObject().put("colorSpace", "srgb").put("components", JSONArray(listOf(
                (argb ushr 16 and 255) / 255.0, (argb ushr 8 and 255) / 255.0, (argb and 255) / 255.0
            ))).put("alpha", (argb ushr 24 and 255) / 255.0)
            token(path, JSONObject().put("$"+"type", "color").put("$"+"value", value))
        }
        token("keyboard.border.width", JSONObject().put("$"+"type", "dimension").put("$"+"value", JSONObject().put("value", border).put("unit", "px")))
        if (image != null) tokens.put("$"+"extensions", JSONObject().put("in.unsigned.keyboard", JSONObject().put("background",
            JSONObject().put("image", "background.png").put("brightness", brightness))))
        val files = linkedMapOf("tokens.json" to tokens.toString().encodeToByteArray())
        if (image != null) files["background.png"] = image
        val manifest = JSONObject().put("format_version", 2).put("id", id).put("kind", "theme").put("version", "1.0.0")
            .put("name", name.trim()).put("license", license.trim()).put("attribution", "Based on Unsigned Labs MIT theme. ${attribution.trim()}")
            .put("engine", JSONObject().put("abi", 1)).put("theme", JSONObject().put("appearance", if (dark) "dark" else "light"))
            .put("files", JSONArray(files.map { (path, bytes) -> JSONObject().put("path", path).put("sha256", sha256(bytes)).put("size", bytes.size) }))
        return ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                for ((path, bytes) in linkedMapOf("pack.json" to manifest.toString().encodeToByteArray()) + files) {
                    zip.putNextEntry(ZipEntry(path).apply { time = 0 });zip.write(bytes);zip.closeEntry()
                }
            }
        }.toByteArray()
    }
}
