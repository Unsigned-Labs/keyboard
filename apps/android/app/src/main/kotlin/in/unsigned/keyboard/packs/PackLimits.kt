package `in`.unsigned.keyboard.packs

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** The largest pack file (or ZIP of packs) the app reads. */
internal const val MAX_PACK_FILE_BYTES = 32 * 1024 * 1024

internal fun InputStream.readBounded(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        require(count <= limit - output.size()) { "The file is larger than ${limit / (1024 * 1024)} MiB" }
        output.write(buffer, 0, count)
    }
}
