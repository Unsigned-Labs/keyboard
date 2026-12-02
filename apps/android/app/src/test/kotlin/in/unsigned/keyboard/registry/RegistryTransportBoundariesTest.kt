package `in`.unsigned.keyboard.registry

import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

class RegistryTransportBoundariesTest {
    private val bytes = "verified fixture bytes".toByteArray()
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun response(header: String, body: ByteArray, consent: () -> Boolean = { true }, action: (RegistryClient) -> Unit) {
        val socket = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            try { socket.accept().use { connection ->
                val reader = connection.getInputStream().bufferedReader()
                while (!reader.readLine().isNullOrEmpty()) { /* request headers */ }
                connection.getOutputStream().write(("HTTP/1.1 $header\r\nConnection: close\r\n\r\n").toByteArray() + body)
            } } catch (_: java.net.SocketException) { /* test closed listener */ }
        }
        try { action(RegistryClient("http://127.0.0.1:${socket.localPort}", true, consent)) }
        finally { socket.close(); worker.join(2000); assertFalse("HTTP fixture worker still running", worker.isAlive) }
    }
    @Test fun refuses_an_oversized_response_before_returning_bytes() {
        response("200 OK\r\nContent-Length: ${bytes.size + 1}", bytes) { client ->
            assertThrows(IllegalArgumentException::class.java) { client.download("org.example.pack", "1.0.0", bytes.size, hash) {} }
        }
    }
    @Test fun refuses_a_truncated_response_before_returning_bytes() {
        response("200 OK\r\nContent-Length: ${bytes.size}", bytes.copyOf(bytes.size - 1)) { client ->
            assertThrows(IllegalArgumentException::class.java) { client.download("org.example.pack", "1.0.0", bytes.size, hash) {} }
        }
    }
    @Test fun refuses_unannounced_bytes_beyond_the_catalog_limit() {
        response("200 OK", bytes + byteArrayOf(1)) { client ->
            assertThrows(IllegalArgumentException::class.java) { client.download("org.example.pack", "1.0.0", bytes.size, hash) {} }
        }
    }
    @Test fun never_follows_a_redirect_to_another_origin() {
        response("302 Found\r\nLocation: http://127.0.0.1:1/private", byteArrayOf()) { client ->
            val error = assertThrows(IllegalArgumentException::class.java) { client.getJson("/v1/packs") }
            assertEquals("Registry HTTP 302", error.message)
        }
    }
    @Test fun cancellation_during_progress_never_returns_a_partial_pack() {
        response("200 OK\r\nContent-Length: ${bytes.size}", bytes) { client ->
            assertThrows(CancellationException::class.java) { client.download("org.example.pack", "1.0.0", bytes.size, hash) { client.cancel() } }
        }
    }
    @Test fun cancelling_a_blocked_socket_read_is_cancellation_not_a_retry_error() {
        val listener = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val release = java.util.concurrent.CountDownLatch(1)
        val progress = java.util.concurrent.CountDownLatch(1)
        val server = thread(isDaemon = true) { listener.accept().use { connection ->
            val reader = connection.getInputStream().bufferedReader()
            while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
            connection.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\nx".toByteArray())
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
        } }
        val client = RegistryClient("http://127.0.0.1:${listener.localPort}", true) { true }
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val download = thread(isDaemon = true) {
            try { client.download("org.example.pack", "1.0.0", bytes.size, hash) { progress.countDown() } }
            catch (error: Throwable) { failure.set(error) }
        }
        try {
            assertTrue("No first download byte", progress.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val deadline = System.nanoTime() + 5_000_000_000
            while (!download.stackTrace.any { it.className.contains("Socket") && it.methodName.contains("read", ignoreCase = true) }) {
                check(System.nanoTime() < deadline) { "Download never entered blocked socket read" }; Thread.yield()
            }
            client.cancel(); download.join(5000)
            assertFalse(download.isAlive)
            assertTrue("Expected cancellation, got ${failure.get()}", failure.get() is CancellationException)
        } finally { release.countDown(); listener.close(); server.join(2000); download.join(2000) }
    }
    @Test fun opt_out_during_progress_never_returns_a_pack() {
        var allowed = true
        response("200 OK\r\nContent-Length: ${bytes.size}", bytes, { allowed }) { client ->
            assertThrows(IllegalStateException::class.java) { client.download("org.example.pack", "1.0.0", bytes.size, hash) { allowed = false } }
        }
    }
}
