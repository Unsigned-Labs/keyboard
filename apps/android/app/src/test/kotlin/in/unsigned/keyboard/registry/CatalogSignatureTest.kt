package `in`.unsigned.keyboard.registry

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger

class CatalogSignatureTest {
    private fun hex(s: String, bytes: Int): ByteArray =
        CatalogSignature.decodeHex(s.lowercase(), bytes)!!

    @Test fun bip340_official_valid_vectors_pass() {
        // BIP-340 vector 0
        assertTrue(Bip340.verify(
            hex("F9308A019258C31049344F85F89D5229B531C845836F99B08601F113BCE036F9", 32),
            hex("0000000000000000000000000000000000000000000000000000000000000000", 32),
            hex("E907831F80848D1069A5371B402410364BDF1C5F8307B0084C55F1CE2DCA821525F66A4A85EA8B71E482A74F382D2CE5EBEEE8FDB2172F477DF4900D310536C0", 64),
        ))
        // BIP-340 vector 1
        assertTrue(Bip340.verify(
            hex("DFF1D77F2A671C5F36183726DB2341BE58FEAE1DA2DECED843240F7B502BA659", 32),
            hex("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89", 32),
            hex("6896BD60EEAE296DB48A229FF71DFE071BDE413E6D43F917DC8DCF8C78DE33418906D11AC976ABCCB20B091292BFF4EA897EFCB639EA871CFA95F6DE339E4B0A", 64),
        ))
        // BIP-340 vector 2
        assertTrue(Bip340.verify(
            hex("DD308AFEC5777E13121FA72B9CC1B7CC0139715309B086C960E18FD969774EB8", 32),
            hex("7E2D58D8B3BCDF1ABADEC7829054F90DDA9805AAB56C77333024B9D0A508B75C", 32),
            hex("5831AAEED7B44BB74E5EAB94BA9D4294C49BCF2A60728D8B4C200F50DD313C1BAB745879A5AD954A72C45A91C3A51D3C7ADEA98D82F8481E0E1E03674A6F3FB7", 64),
        ))
    }

    @Test fun bip340_official_invalid_vectors_fail() {
        // Vector 5: pubkey not on curve
        assertFalse(Bip340.verify(
            hex("EEFDEA4CDB677750A420FEE807EACF21EB9898AE79B9768766E4FAA04A2D4A34", 32),
            hex("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89", 32),
            hex("6CFF5C3BA86C69EA4B7376F31A9BCB4F74C1976089B2D9963DA2E5543E17776969E89B4C5564D00349106B8497785DD7D1D713A8AE82B32FA79D5F7FC407D39B", 64),
        ))
        // Vector 6: odd y(R)
        assertFalse(Bip340.verify(
            hex("DFF1D77F2A671C5F36183726DB2341BE58FEAE1DA2DECED843240F7B502BA659", 32),
            hex("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89", 32),
            hex("FFF97BD5755EEEA420453A14355235D382F6472F8568A18B2F057A14602975563CC27944640AC607CD107AE10923D9EF7A73C643E166BE5EBEAFA34B1AC553E2", 64),
        ))
        // Vector 11: s == n
        assertFalse(Bip340.verify(
            hex("DFF1D77F2A671C5F36183726DB2341BE58FEAE1DA2DECED843240F7B502BA659", 32),
            hex("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89", 32),
            hex("6896BD60EEAE296DB48A229FF71DFE071BDE413E6D43F917DC8DCF8C78DE3341FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 64),
        ))
    }

    @Test fun verifies_nostr_kind_30078_event_and_rejects_tamper_wrong_key_and_rollback() {
        val catalog = """{"schema_version":1,"packs":[]}""".toByteArray()
        val (pubkey, sigJson) = signTestCatalog(catalog, createdAt = 1_765_000_000L)

        val verified = CatalogSignature.verify(catalog, sigJson, pubkey, minCreatedAt = 1_765_000_000L)
        assertEquals(pubkey, verified.pubkey)
        assertEquals(1_765_000_000L, verified.createdAt)
        assertEquals(CatalogSignature.sha256Hex(catalog), verified.catalogSha256)

        assertThrows(IllegalArgumentException::class.java) {
            CatalogSignature.verify("""{"schema_version":1,"packs":[1]}""".toByteArray(), sigJson, pubkey, 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSignature.verify(catalog, sigJson, CatalogSignature.UNSIGNED_REGISTRY_PUBKEY, 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSignature.verify(catalog, sigJson, pubkey, minCreatedAt = 1_765_000_001L)
        }
    }

    companion object {
        private fun toFixed32(n: BigInteger): ByteArray {
            val raw = n.toByteArray()
            val out = ByteArray(32)
            val srcPos = if (raw.size > 32) raw.size - 32 else 0
            val len = minOf(raw.size, 32)
            System.arraycopy(raw, srcPos, out, 32 - len, len)
            return out
        }

        /** Test-only deterministic BIP-340 signer (secret key = 3) producing a valid kind 30078 event. */
        fun signTestCatalog(catalogBytes: ByteArray, createdAt: Long = 1_765_000_000L): Pair<String, String> {
            val dRaw = BigInteger.valueOf(3)
            val p = Bip340.mul(Bip340.G, dRaw)!!
            val d = if (p.y.testBit(0)) Bip340.N.subtract(dRaw) else dRaw
            val pBytes = toFixed32(p.x)
            val pubkeyHex = CatalogSignature.encodeHex(pBytes)

            val sha = CatalogSignature.sha256Hex(catalogBytes)
            val tags = JSONArray()
                .put(JSONArray().put("d").put(CatalogSignature.EVENT_D_TAG))
                .put(JSONArray().put("x").put(sha))
                .put(JSONArray().put("v").put("1"))
            val content = JSONObject()
                .put("catalog_sha256", sha)
                .put("schema_version", 1)
                .put("packs", 1)
                .toString()

            val canonical = CatalogSignature.nip01Serialize(pubkeyHex, createdAt, CatalogSignature.EVENT_KIND, tags, content)
            val msg = CatalogSignature.sha256(canonical.toByteArray(Charsets.UTF_8))
            val idHex = CatalogSignature.encodeHex(msg)

            val k0 = BigInteger(1, CatalogSignature.sha256(msg)).mod(Bip340.N)
            val rPt = Bip340.mul(Bip340.G, k0)!!
            val k = if (rPt.y.testBit(0)) Bip340.N.subtract(k0) else k0
            val rBytes = toFixed32(rPt.x)
            val e = BigInteger(1, Bip340.taggedHash("BIP0340/challenge", rBytes, pBytes, msg)).mod(Bip340.N)
            val s = k.add(e.multiply(d)).mod(Bip340.N)
            val sigBytes = rBytes + toFixed32(s)

            val event = JSONObject()
                .put("id", idHex)
                .put("pubkey", pubkeyHex)
                .put("created_at", createdAt)
                .put("kind", CatalogSignature.EVENT_KIND)
                .put("tags", tags)
                .put("content", content)
                .put("sig", CatalogSignature.encodeHex(sigBytes))
            return pubkeyHex to event.toString()
        }
    }
}
