package `in`.unsigned.keyboard.registry

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Collections
import kotlin.concurrent.thread

class RegistrySourceTest {
    private val packBytes = "pack zip bytes".toByteArray()
    private val packHash = sha256(packBytes)
    private val catalogBody = """{"schema_version":1,"packs":[{"id":"org.example.pack","version":"1.0.0","kind":"theme","name":"Example","languages":[],"dependencies":[],"size":${packBytes.size},"sha256":"$packHash","license":"MIT","attribution":"Test","install":[{"id":"org.example.pack","version":"1.0.0"}]}]}""".toByteArray()

    @Test fun release_builds_read_the_signed_production_registry_whatever_the_test_url() {
        for (url in listOf("", "http://127.0.0.1:8765")) {
            assertEquals(RegistrySource.production, RegistrySource.select(debug = false, testUrl = url))
        }
        assertEquals("https://registry.keyboard.unsigned.in", RegistrySource.production.origin)
        assertTrue(RegistrySource.production.signed)
    }

    @Test fun a_debug_build_without_a_test_url_reads_the_signed_production_registry() {
        assertEquals(RegistrySource.production, RegistrySource.select(debug = true, testUrl = ""))
    }

    @Test fun a_debug_test_url_is_an_unsigned_local_registry() {
        assertEquals(RegistrySource("http://127.0.0.1:8765", signed = false), RegistrySource.select(debug = true, testUrl = "http://127.0.0.1:8765"))
    }

    @Test fun a_local_test_registry_never_fetches_a_signature_but_still_checks_pack_hashes() {
        StaticServer(mapOf("/catalog.json" to catalogBody, "/catalog.json.sig" to "not a signature".toByteArray(), "/objects/$packHash.zip" to "tampered bytes".toByteArray())).use { server ->
            val client = RegistrySource.select(debug = true, testUrl = server.origin).client { true }
            val fetched = client.fetchCatalog(minCreatedAt = Long.MAX_VALUE)
            assertEquals(listOf("/catalog.json"), server.seen)
            assertNull(fetched.signature)
            val pack = fetched.catalog.packs.single()
            assertEquals("org.example.pack", pack.id)

            val mismatch = assertThrows(IllegalArgumentException::class.java) { client.download(pack.hash, pack.size) {} }
            assertEquals("Download SHA-256 mismatch", mismatch.message)
            assertEquals(listOf("/catalog.json", "/objects/$packHash.zip"), server.seen)
        }
    }

    @Test fun a_local_test_registry_serves_packs_that_match_the_catalog() {
        StaticServer(mapOf("/catalog.json" to catalogBody, "/objects/$packHash.zip" to packBytes)).use { server ->
            val client = RegistrySource.select(debug = true, testUrl = server.origin).client { true }
            val pack = client.fetchCatalog().catalog.packs.single()
            assertArrayEquals(packBytes, client.download(pack.hash, pack.size) {})
        }
    }

    @Test fun a_signed_registry_requires_a_valid_signature() {
        StaticServer(mapOf("/catalog.json" to catalogBody)).use { server ->
            val signed = RegistryClient(server.origin, allowLocalHttp = true) { true }
            val missing = assertThrows(IllegalArgumentException::class.java) { signed.fetchCatalog() }
            assertEquals("Registry HTTP 404", missing.message)
            assertEquals(listOf("/catalog.json", "/catalog.json.sig"), server.seen)
        }
        val (_, otherKeySig) = CatalogSignatureTest.signTestCatalog(catalogBody)
        StaticServer(mapOf("/catalog.json" to catalogBody, "/catalog.json.sig" to otherKeySig.toByteArray())).use { server ->
            val signed = RegistryClient(server.origin, allowLocalHttp = true) { true }
            assertThrows(IllegalArgumentException::class.java) { signed.fetchCatalog() }
        }
    }

    private class StaticServer(private val files: Map<String, ByteArray>) : AutoCloseable {
        private val socket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${socket.localPort}"
        val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val worker = thread(isDaemon = true) {
            try { while (!socket.isClosed) socket.accept().use { connection ->
                val reader = connection.getInputStream().bufferedReader()
                val path = reader.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                seen += path
                while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
                val body = files[path]
                val head = if (body != null) "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}" else "HTTP/1.1 404 Not Found\r\nContent-Length: 0"
                connection.getOutputStream().write("$head\r\nConnection: close\r\n\r\n".toByteArray() + (body ?: ByteArray(0)))
            } } catch (_: java.net.SocketException) { /* closed */ }
        }

        override fun close() { socket.close(); worker.join(2000) }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
