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
    @Test fun exact_version_queries_preserve_semver_build_metadata() {
        val socket = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val line = java.util.concurrent.atomic.AtomicReference<String>()
        val worker = thread(isDaemon = true) { socket.accept().use { connection ->
            val reader = connection.getInputStream().bufferedReader()
            line.set(reader.readLine())
            while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
            connection.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
        } }
        try {
            val client = RegistryClient("http://127.0.0.1:${socket.localPort}", true) { true }
            assertEquals("{}", client.packDetails("org.example.pack", "1.0.0+build"))
            assertEquals("GET /v1/packs/org.example.pack?version=1.0.0%2Bbuild HTTP/1.1", line.get())
        } finally { socket.close(); worker.join(2000) }
    }
    @Test fun explicit_consent_gates_verified_downloads() {
        val server = ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        val requests = AtomicInteger()
        val bytes = "standard pack bytes, parsed by Rust after transport".toByteArray()
        val worker = thread(isDaemon = true) {
            try { while (!server.isClosed) server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                check(reader.readLine() == "GET /v1/packs/org.example.pack/1.0.0/download HTTP/1.1")
                while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
                requests.incrementAndGet()
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes)
            } } catch (_: java.net.SocketException) { /* closed */ }
        }
        try {
            var consent = false
            val client = RegistryClient("http://127.0.0.1:${server.localPort}", true) { consent }
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertThrows(IllegalStateException::class.java) { client.download("org.example.pack", "1.0.0", bytes.size, hash) {} }
            assertEquals(0, requests.get())
            consent = true
            assertArrayEquals(bytes, client.download("org.example.pack", "1.0.0", bytes.size, hash) {})
            assertEquals(1, requests.get())
            assertThrows(IllegalArgumentException::class.java) { client.download("org.example.pack", "1.0.0", bytes.size, "0".repeat(64)) {} }
            assertThrows(IllegalArgumentException::class.java) { client.download("../escape", "1.0.0", bytes.size, hash) {} }
            assertEquals(2, requests.get())
            consent = false
            assertThrows(IllegalStateException::class.java) { client.getJson("/v1/packs") }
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
            client.downloadToFile("org.example.voice", "1.0.0", bytes.size, hash, 192 * 1024 * 1024, target) { progress = it }
            assertArrayEquals(bytes, target.readBytes())
            assertEquals(bytes.size, progress)
            corrupt.set(1)
            assertThrows(IllegalArgumentException::class.java) { client.downloadToFile("org.example.voice", "1.0.0", bytes.size, hash, 192 * 1024 * 1024, target) {} }
            assertFalse("corrupt download is deleted", target.exists())
            assertThrows(IllegalArgumentException::class.java) { client.downloadToFile("org.example.voice", "1.0.0", bytes.size, hash, bytes.size - 1, target) {} }
        } finally { server.close(); worker.join(2000); target.delete() }
    }
}
