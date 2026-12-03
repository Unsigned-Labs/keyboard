package `in`.unsigned.keyboard.registry

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.MessageDigest

/**
 * Pure-JVM Nostr kind 30078 (NIP-78) BIP-340 Schnorr signature verifier for `/catalog.json.sig`.
 * Verifies against the pinned Unsigned Labs secp256k1 x-only public key without external crypto deps.
 */
internal object CatalogSignature {
    /** Unsigned Labs x-only secp256k1 pubkey (npub12ucpp6c0g070cffu9z2c9rfsha5nnvzk8p8ze3ny3aqqj6k2aa8q0c52sm). */
    const val UNSIGNED_REGISTRY_PUBKEY = "573010eb0f43fcfc253c2895828d30bf6939b056384e2cc6648f40096acaef4e"
    const val UNSIGNED_REGISTRY_NPUB_SHORT = "npub12ucpp6…c52sm"
    const val EVENT_KIND = 30078
    const val EVENT_D_TAG = "unsigned-keyboard-registry-catalog"

    data class Verified(
        val eventId: String,
        val pubkey: String,
        val createdAt: Long,
        val catalogSha256: String,
    )

    fun verify(
        catalogBytes: ByteArray,
        sigJson: String,
        expectedPubkeyHex: String = UNSIGNED_REGISTRY_PUBKEY,
        minCreatedAt: Long = 0L,
    ): Verified {
        val expectedPubkey = expectedPubkeyHex.trim().lowercase()
        val pubkeyBytes = decodeHex(expectedPubkey, 32)
            ?: throw IllegalArgumentException("Invalid expected registry pubkey")

        val obj = runCatching { JSONObject(sigJson) }
            .getOrElse { throw IllegalArgumentException("Invalid catalog signature JSON") }
        val id = obj.optString("id", "")
        val pubkey = obj.optString("pubkey", "")
        val createdAt = obj.optLong("created_at", -1L)
        val kind = obj.optInt("kind", -1)
        val tags = obj.optJSONArray("tags")
            ?: throw IllegalArgumentException("Catalog signature missing tags")
        val content = obj.optString("content", "")
        val sig = obj.optString("sig", "")

        require(kind == EVENT_KIND) { "Unexpected catalog signature event kind: $kind" }
        require(pubkey.lowercase() == expectedPubkey) { "Catalog signature pubkey does not match Unsigned Labs" }
        require(createdAt >= 0L && createdAt >= minCreatedAt) { "Catalog signature rollback rejected" }

        val catalogSha = sha256Hex(catalogBytes)
        var hasD = false
        var hasX = false
        for (i in 0 until tags.length()) {
            val tag = tags.optJSONArray(i) ?: continue
            if (tag.length() < 2) continue
            val k = tag.optString(0)
            val v = tag.optString(1)
            if (k == "d" && v == EVENT_D_TAG) hasD = true
            if (k == "x" && v.equals(catalogSha, ignoreCase = true)) hasX = true
        }
        require(hasD) { "Catalog signature missing $EVENT_D_TAG d-tag" }
        require(hasX) { "Catalog SHA-256 does not match signed event" }

        val contentObj = runCatching { JSONObject(content) }
            .getOrElse { throw IllegalArgumentException("Invalid catalog signature content JSON") }
        require(contentObj.optString("catalog_sha256").equals(catalogSha, ignoreCase = true)) {
            "Catalog SHA-256 does not match signature content"
        }

        val canonical = nip01Serialize(pubkey, createdAt, kind, tags, content)
        val computedId = sha256(canonical.toByteArray(Charsets.UTF_8))
        val claimedId = decodeHex(id, 32) ?: throw IllegalArgumentException("Invalid signature event id")
        require(computedId.contentEquals(claimedId)) { "Catalog signature event id mismatch" }

        val sigBytes = decodeHex(sig, 64) ?: throw IllegalArgumentException("Invalid BIP-340 signature hex")
        require(Bip340.verify(pubkeyBytes, computedId, sigBytes)) {
            "Invalid BIP-340 Schnorr signature on registry catalog"
        }

        return Verified(
            eventId = encodeHex(computedId),
            pubkey = expectedPubkey,
            createdAt = createdAt,
            catalogSha256 = catalogSha,
        )
    }

    /** NIP-01 canonical JSON serialization without forward-slash escaping: [0,pubkey,created_at,kind,tags,content]. */
    internal fun nip01Serialize(
        pubkey: String,
        createdAt: Long,
        kind: Int,
        tags: JSONArray,
        content: String,
    ): String {
        val sb = StringBuilder(256)
        sb.append("[0,")
        appendJsonString(sb, pubkey)
        sb.append(',').append(createdAt).append(',').append(kind).append(",[")
        for (i in 0 until tags.length()) {
            if (i > 0) sb.append(',')
            val tag = tags.getJSONArray(i)
            sb.append('[')
            for (j in 0 until tag.length()) {
                if (j > 0) sb.append(',')
                appendJsonString(sb, tag.getString(j))
            }
            sb.append(']')
        }
        sb.append("],")
        appendJsonString(sb, content)
        sb.append(']')
        return sb.toString()
    }

    private fun appendJsonString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format("\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    internal fun sha256Hex(bytes: ByteArray): String = encodeHex(sha256(bytes))

    internal fun encodeHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    internal fun decodeHex(hex: String, expectedBytes: Int): ByteArray? {
        if (hex.length != expectedBytes * 2) return null
        val out = ByteArray(expectedBytes)
        for (i in 0 until expectedBytes) {
            val hi = Character.digit(hex[2 * i], 16)
            val lo = Character.digit(hex[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}

/** Pure-JVM BIP-340 Schnorr signature verification over secp256k1. */
internal object Bip340 {
    val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
    val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
    private val P_PLUS_1_DIV_4 = P.add(BigInteger.ONE).shiftRight(2)
    private val SEVEN = BigInteger.valueOf(7)
    private val THREE = BigInteger.valueOf(3)
    private val TWO = BigInteger.valueOf(2)
    val GX = BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16)
    val GY = BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16)

    data class Point(val x: BigInteger, val y: BigInteger)

    val G = Point(GX, GY)

    fun verify(pubkey: ByteArray, msg: ByteArray, sig: ByteArray): Boolean {
        if (pubkey.size != 32 || msg.size != 32 || sig.size != 64) return false
        val px = BigInteger(1, pubkey)
        val p = liftX(px) ?: return false
        val rBytes = sig.copyOfRange(0, 32)
        val sBytes = sig.copyOfRange(32, 64)
        val r = BigInteger(1, rBytes)
        val s = BigInteger(1, sBytes)
        if (r >= P || s >= N) return false

        val eHash = taggedHash("BIP0340/challenge", rBytes, pubkey, msg)
        val e = BigInteger(1, eHash).mod(N)
        val negE = if (e == BigInteger.ZERO) BigInteger.ZERO else N.subtract(e)

        val rPoint = add(mul(G, s), mul(p, negE)) ?: return false
        if (rPoint.y.testBit(0)) return false
        return rPoint.x == r
    }

    internal fun liftX(x: BigInteger): Point? {
        if (x < BigInteger.ZERO || x >= P) return null
        val c = x.modPow(THREE, P).add(SEVEN).mod(P)
        val y = c.modPow(P_PLUS_1_DIV_4, P)
        if (y.modPow(TWO, P) != c) return null
        val evenY = if (y.testBit(0)) P.subtract(y) else y
        return Point(x, evenY)
    }

    internal fun taggedHash(tag: String, vararg parts: ByteArray): ByteArray {
        val tagHash = CatalogSignature.sha256(tag.toByteArray(Charsets.UTF_8))
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(tagHash)
        digest.update(tagHash)
        for (part in parts) digest.update(part)
        return digest.digest()
    }

    internal fun add(p1: Point?, p2: Point?): Point? {
        if (p1 == null) return p2
        if (p2 == null) return p1
        if (p1.x == p2.x) {
            if (p1.y != p2.y || p1.y == BigInteger.ZERO) return null
            val lam = THREE.multiply(p1.x).multiply(p1.x)
                .multiply(TWO.multiply(p1.y).modInverse(P)).mod(P)
            val x3 = lam.multiply(lam).subtract(TWO.multiply(p1.x)).mod(P)
            val y3 = lam.multiply(p1.x.subtract(x3)).subtract(p1.y).mod(P)
            return Point(x3, y3)
        }
        val lam = p2.y.subtract(p1.y).multiply(p2.x.subtract(p1.x).mod(P).modInverse(P)).mod(P)
        val x3 = lam.multiply(lam).subtract(p1.x).subtract(p2.x).mod(P)
        val y3 = lam.multiply(p1.x.subtract(x3)).subtract(p1.y).mod(P)
        return Point(x3, y3)
    }

    internal fun mul(point: Point, scalar: BigInteger): Point? {
        if (scalar.signum() <= 0) return null
        var acc: Point? = null
        var addend: Point? = point
        var k = scalar
        while (k.signum() > 0) {
            if (k.testBit(0)) acc = add(acc, addend)
            addend = add(addend, addend)
            k = k.shiftRight(1)
        }
        return acc
    }
}
