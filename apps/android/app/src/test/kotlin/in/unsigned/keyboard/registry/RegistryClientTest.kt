package `in`.unsigned.keyboard.registry

import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class RegistryClientTest {
    @Test fun cleartext_is_only_allowed_for_explicit_loopback_qa() {
        assertEquals("https://registry.keyboard.unsigned.in", RegistryClient.validateBase(RegistryClient.DEFAULT_BASE, false))
        assertEquals("http://127.0.0.1:8765", RegistryClient.validateBase("http://127.0.0.1:8765", true))
        for ((url, dev) in listOf("http://127.0.0.1:8765" to false, "http://192.168.evil.test" to true, "http://10.evil.test" to true, "https://user:pass@example.org" to false, "https://example.org/path" to false, "https://example.org?query=1" to false)) {
            assertThrows(url, IllegalArgumentException::class.java) { RegistryClient.validateBase(url, dev) }
        }
    }

    @Test fun fetches_and_verifies_signed_static_catalog_json() {
        val socket = ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val catalogBody = """{"schema_version":1,"packs":[{"id":"org.example.pack","version":"1.0.0","kind":"theme","name":"Example","languages":[],"dependencies":[],"size":12,"sha256":"${"a".repeat(64)}","license":"MIT","attribution":"Test","install":[{"id":"org.example.pack","version":"1.0.0"}]}]}""".toByteArray()
        val (pubkey, sigJson) = CatalogSignatureTest.signTestCatalog(catalogBody, createdAt = 1_765_000_000L)
        val sigBody = sigJson.toByteArray()
        val worker = thread(isDaemon = true) {
            try { while (!socket.isClosed) socket.accept().use { connection ->
                val reader = connection.getInputStream().bufferedReader()
                val req = reader.readLine() ?: return@use
                seen += req
                while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
                val body = when (req) {
                    "GET /catalog.json HTTP/1.1" -> catalogBody
                    "GET /catalog.json.sig HTTP/1.1" -> sigBody
                    else -> null
                }
                if (body != null) {
                    connection.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                } else {
                    connection.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            } } catch (_: java.net.SocketException) { /* closed */ }
        }
        try {
            val client = RegistryClient("http://127.0.0.1:${socket.localPort}", true, expectedPubkey = pubkey) { true }
            val verified = client.fetchCatalog()
            assertEquals(listOf("GET /catalog.json HTTP/1.1", "GET /catalog.json.sig HTTP/1.1"), seen)
            assertEquals(1, verified.catalog.packs.size)
            assertEquals("org.example.pack", verified.catalog.packs[0].id)
            assertEquals(1_765_000_000L, verified.signature?.createdAt)

            // Wrong pinned pubkey rejects the catalog
            val wrongKey = RegistryClient("http://127.0.0.1:${socket.localPort}", true, expectedPubkey = CatalogSignature.UNSIGNED_REGISTRY_PUBKEY) { true }
            assertThrows(IllegalArgumentException::class.java) { wrongKey.fetchCatalog() }

            // Rollback timestamp rejects the catalog
            assertThrows(IllegalArgumentException::class.java) { client.fetchCatalog(minCreatedAt = 1_765_000_001L) }
        } finally { socket.close(); worker.join(2000) }
    }

    @Test fun explicit_consent_gates_verified_static_object_downloads() {
        val server = ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        val requests = AtomicInteger()
        val bytes = "standard pack bytes, parsed by Rust after transport".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val worker = thread(isDaemon = true) {
            try { while (!server.isClosed) server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                val reqLine = reader.readLine()
                check(reqLine == "GET /objects/$hash.zip HTTP/1.1" || reqLine == "GET /objects/${"0".repeat(64)}.zip HTTP/1.1") { "unexpected: $reqLine" }
                while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
                requests.incrementAndGet()
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes)
            } } catch (_: java.net.SocketException) { /* closed */ }
        }
        try {
            var consent = false
            val client = RegistryClient("http://127.0.0.1:${server.localPort}", true) { consent }
            assertThrows(IllegalStateException::class.java) { client.download(hash, bytes.size) {} }
            assertEquals(0, requests.get())
            consent = true
            assertArrayEquals(bytes, client.download(hash, bytes.size) {})
            assertEquals(1, requests.get())
            assertThrows(IllegalArgumentException::class.java) { client.download("0".repeat(64), bytes.size) {} }
            assertThrows(IllegalArgumentException::class.java) { client.download("../escape", bytes.size) {} }
            assertEquals(2, requests.get())
            consent = false
            assertThrows(IllegalStateException::class.java) { client.fetchCatalog() }
            assertEquals(2, requests.get())
        } finally { server.close(); worker.join(2000) }
    }

    @Test fun large_downloads_stream_to_a_file_and_bad_bytes_leave_nothing() {
        val server = ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        val bytes = ByteArray(3 * 1024 * 1024 + 17) { (it * 31).toByte() }
        val corrupt = AtomicInteger()
        val worker = thread(isDaemon = true) {
            try { while (!server.isClosed) server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                reader.readLine()
                while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
                val body = if (corrupt.get() == 1) bytes.copyOf().also { it[5] = 0 } else bytes
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
            } } catch (_: java.net.SocketException) { /* closed */ }
        }
        val target = java.io.File.createTempFile("voice-model", ".part")
        try {
            val client = RegistryClient("http://127.0.0.1:${server.localPort}", true) { true }
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            var progress = 0
            client.downloadToFile(hash, bytes.size, 192 * 1024 * 1024, target) { progress = it }
            assertArrayEquals(bytes, target.readBytes())
            assertEquals(bytes.size, progress)
            corrupt.set(1)
            assertThrows(IllegalArgumentException::class.java) { client.downloadToFile(hash, bytes.size, 192 * 1024 * 1024, target) {} }
            assertFalse("corrupt download is deleted", target.exists())
            assertThrows(IllegalArgumentException::class.java) { client.downloadToFile(hash, bytes.size, bytes.size - 1, target) {} }
        } finally { server.close(); worker.join(2000); target.delete() }
    }
}
