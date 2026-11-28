package `in`.unsigned.keyboard.packs

import java.io.ByteArrayOutputStream
import java.io.InputStream

// The APK currently ships 21 packs (~5.3 MiB). Leave room for those plus a full
// 32 MiB import, while bounding decoded ZIP entries and every native rebuild.
// Count all staged entries, including an imported copy shadowing a factory ID.
internal const val MAX_PACK_FILE_BYTES = 32 * 1024 * 1024
internal const val MAX_STAGED_PACK_BYTES = 40 * 1024 * 1024
internal const val MAX_STAGED_PACK_COUNT = 128

internal class PackBudget {
    private var bytes = 0L
    private var count = 0

    fun add(size: Long) {
        require(size in 0L..MAX_PACK_FILE_BYTES.toLong()) { "Resource file exceeds 32 MiB or has unknown size" }
        require(count < MAX_STAGED_PACK_COUNT) { "At most 128 resource entries can be staged" }
        require(bytes + size <= MAX_STAGED_PACK_BYTES) { "Resources exceed the 40 MiB staging limit" }
        count++
        bytes += size
    }

    fun read(input: InputStream): ByteArray {
        require(count < MAX_STAGED_PACK_COUNT) { "At most 128 resource entries can be staged" }
        val data = input.readBounded(minOf(MAX_PACK_FILE_BYTES, MAX_STAGED_PACK_BYTES - bytes.toInt()))
        add(data.size.toLong())
        return data
    }
}

internal fun InputStream.readBounded(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        require(count <= limit - output.size()) { "Resource data exceeds the ${limit / 1024} KiB read budget" }
        output.write(buffer, 0, count)
    }
}

// Do not trust ZIP metadata alone: check for truncation and oversize streams without
// allocating a growable buffer or retaining a second full copy of the entry.
internal fun InputStream.readExactPack(size: Long): ByteArray {
    val data = ByteArray(size.toInt()) // caller has already charged the size to PackBudget
    var offset = 0
    while (offset < data.size) {
        val count = read(data, offset, data.size - offset)
        require(count > 0) { "Truncated resource entry" }
        offset += count
    }
    require(read() == -1) { "Resource entry exceeds declared size" }
    return data
}