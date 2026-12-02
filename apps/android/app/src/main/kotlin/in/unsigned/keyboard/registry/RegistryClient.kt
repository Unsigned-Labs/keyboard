package `in`.unsigned.keyboard.registry

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** Settings-only transport. No constructor request, redirects, cookies, credentials or retry timer. */
internal class RegistryClient(base: String, allowLocalHttp: Boolean, private val consent: () -> Boolean) {
    private val base = validateBase(base, allowLocalHttp)
    private val cancelled = AtomicBoolean(false)
    @Volatile private var active: HttpURLConnection? = null

    fun cancel() { cancelled.set(true); active?.disconnect() }
    private fun checkAllowed() {
        check(consent()) { "Registry access is off" }
        if (cancelled.get()) throw CancellationException("Cancelled")
    }

    fun getJson(path: String): String = request(path, 4 * 1024 * 1024, null) {}.decodeToString(throwOnInvalidSequence = true)

    fun packDetails(id: String, version: String): String {
        require(validId(id) && validVersion(version))
        return getJson("/v1/packs/$id?version=" + java.net.URLEncoder.encode(version, "UTF-8"))
    }

    fun checkUpdates(json: String): String {
        val bytes = json.toByteArray()
        require(bytes.size <= 65536)
        return request("/v1/updates", 4 * 1024 * 1024, null, bytes) {}.decodeToString(throwOnInvalidSequence = true)
    }

    fun download(id: String, version: String, size: Int, hash: String, progress: (Int) -> Unit): ByteArray {
        require(validId(id) && validVersion(version)) { "Invalid registry identifier/version" }
        require(size in 1..MAX_BYTES && hash.matches(Regex("[0-9a-f]{64}"))) { "Invalid download metadata" }
        val bytes = request("/v1/packs/$id/$version/download", size, size, progress = progress)
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(actual == hash) { "Download SHA-256 mismatch" }
        return bytes
    }

    private fun request(path: String, limit: Int, exact: Int?, body: ByteArray? = null, progress: (Int) -> Unit): ByteArray {
        checkAllowed()
        require(path.startsWith("/v1/") && !path.contains("..") && !path.contains('\\') && !path.contains('#'))
        val connection = URI(base + path).toURL().openConnection() as HttpURLConnection
        active = connection
        try {
            checkAllowed()
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5000
            connection.readTimeout = 15000
            connection.useCaches = false
            connection.requestMethod = if (body == null) "GET" else "POST"
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            require(connection.responseCode == 200) { "Registry HTTP ${connection.responseCode}" }
            val length = connection.getHeaderFieldLong("Content-Length", -1)
            require(length <= limit && (exact == null || length == -1L || length == exact.toLong())) { "Unexpected download size" }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { stream ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    checkAllowed()
                    val count = stream.read(buffer)
                    if (count < 0) break
                    require(output.size().toLong() + count <= limit) { "Response exceeds size limit" }
                    output.write(buffer, 0, count)
                    progress(output.size())
                }
            }
            checkAllowed()
            val bytes = output.toByteArray()
            require(exact == null || bytes.size == exact) { "Incomplete download" }
            return bytes
        } catch (error: Exception) {
            // Android's socket stream throws IOException when disconnect interrupts a read;
            // the host JDK can instead return EOF. Both are user cancellation, not Retry errors.
            if (cancelled.get()) throw CancellationException("Cancelled").also { it.initCause(error) }
            throw error
        } finally { active = null; connection.disconnect() }
    }

    companion object {
        const val DEFAULT_BASE = "https://registry.keyboard.unsigned.in"
        const val MAX_BYTES = 32 * 1024 * 1024
        fun validId(id: String) = id.length in 3..128 && id.matches(Regex("[a-z0-9_-]+(\\.[a-z0-9_-]+)+"))
        fun validVersion(version: String) = version.length in 5..128 && version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?"))
        fun validateBase(value: String, allowLocalHttp: Boolean): String {
            val url = URI(value)
            require(url.rawUserInfo == null && url.rawQuery == null && url.rawFragment == null && url.path.orEmpty() in listOf("", "/") && url.host != null) { "Expected registry origin without credentials or path" }
            val local = url.host == "localhost" || url.host == "127.0.0.1"
            require(url.scheme == "https" || (allowLocalHttp && local && url.scheme == "http")) { "HTTPS required (local HTTP is developer-only)" }
            return value.trimEnd('/')
        }
    }
}
