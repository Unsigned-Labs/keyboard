package `in`.unsigned.keyboard.registry

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Settings-only static registry transport (GET-only: `/catalog.json`, `/catalog.json.sig`,
 * and `/objects/<sha256>.zip`). For a signed registry it verifies the BIP-340 Nostr kind 30078
 * catalog signature before returning any catalog pack metadata; an unsigned (local test)
 * registry serves `catalog.json` alone. Downloads are always checked for exact size and SHA-256.
 * No constructor request, POST body, redirects, cookies, credentials or retry timer.
 */
internal class RegistryClient(
    base: String,
    allowLocalHttp: Boolean,
    private val expectedPubkey: String = CatalogSignature.UNSIGNED_REGISTRY_PUBKEY,
    private val signedCatalog: Boolean = true,
    private val consent: () -> Boolean,
) {
    /** The catalog's packs and, from a signed registry, its verified signature. */
    data class Catalog(
        val packs: List<RegistryPack>,
        val signature: CatalogSignature.Verified?,
    )

    private val base = validateBase(base, allowLocalHttp)
    private val cancelled = AtomicBoolean(false)
    @Volatile private var active: HttpURLConnection? = null

    fun cancel() { cancelled.set(true); active?.disconnect() }
    private fun checkAllowed() {
        check(consent()) { "Registry access is off" }
        if (cancelled.get()) throw CancellationException("Cancelled")
    }

    fun getBytes(path: String, limit: Int = MAX_INDEX_BYTES): ByteArray = request(path, limit, null) {}

    fun getJson(path: String): String = getBytes(path, MAX_INDEX_BYTES).decodeToString(throwOnInvalidSequence = true)

    fun fetchCatalog(minCreatedAt: Long = 0L): Catalog {
        val catalogBytes = getBytes(CATALOG_PATH, MAX_INDEX_BYTES)
        val signature = if (signedCatalog) {
            val sigJson = getBytes(CATALOG_SIG_PATH, MAX_SIG_BYTES).decodeToString(throwOnInvalidSequence = true)
            CatalogSignature.verify(catalogBytes, sigJson, expectedPubkey, minCreatedAt)
        } else null
        val packs = RegistryPack.parseCatalog(catalogBytes.decodeToString(throwOnInvalidSequence = true))
        return Catalog(packs, signature)
    }

    fun download(hash: String, size: Int, progress: (Int) -> Unit): ByteArray {
        require(size in 1..MAX_BYTES && validHash(hash)) { "Invalid download metadata" }
        val bytes = request(objectPath(hash), size, size, progress = progress)
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(actual == hash) { "Download SHA-256 mismatch" }
        return bytes
    }

    /**
     * Stream a large pack (voice/translation model) to [target] without holding it in memory. The
     * file is synced and its exact size and SHA-256 checked; on any failure it is deleted.
     */
    fun downloadToFile(hash: String, size: Int, limit: Int, target: java.io.File, progress: (Int) -> Unit) {
        require(size in 1..limit && validHash(hash)) { "Invalid download metadata" }
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            java.io.FileOutputStream(target).use { file ->
                val sink = object : java.io.OutputStream() {
                    override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
                    override fun write(b: ByteArray, off: Int, len: Int) { digest.update(b, off, len); file.write(b, off, len) }
                }
                request(objectPath(hash), size, size, progress, sink)
                file.fd.sync()
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            require(actual == hash) { "Download SHA-256 mismatch" }
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
    }

    private fun request(path: String, limit: Int, exact: Int?, progress: (Int) -> Unit): ByteArray {
        val output = ByteArrayOutputStream()
        request(path, limit, exact, progress, output)
        return output.toByteArray()
    }

    private fun request(path: String, limit: Int, exact: Int?, progress: (Int) -> Unit, output: java.io.OutputStream) {
        checkAllowed()
        require(validStaticPath(path)) { "Invalid static registry path" }
        val connection = URI(base + path).toURL().openConnection() as HttpURLConnection
        active = connection
        try {
            checkAllowed()
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5000
            connection.readTimeout = 15000
            connection.useCaches = false
            connection.requestMethod = "GET"
            require(connection.responseCode == 200) { "Registry HTTP ${connection.responseCode}" }
            val length = connection.getHeaderFieldLong("Content-Length", -1)
            require(length <= limit && (exact == null || length == -1L || length == exact.toLong())) { "Unexpected download size" }
            var received = 0L
            connection.inputStream.use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkAllowed()
                    val count = stream.read(buffer)
                    if (count < 0) break
                    require(received + count <= limit) { "Response exceeds size limit" }
                    output.write(buffer, 0, count)
                    received += count
                    progress(received.toInt())
                }
            }
            checkAllowed()
            require(exact == null || received == exact.toLong()) { "Incomplete download" }
        } catch (error: Exception) {
            // Android's socket stream throws IOException when disconnect interrupts a read;
            // the host JDK can instead return EOF. Both are user cancellation, not Retry errors.
            if (cancelled.get()) throw CancellationException("Cancelled").also { it.initCause(error) }
            throw error
        } finally { active = null; connection.disconnect() }
    }

    companion object {
        const val DEFAULT_BASE = "https://registry.keyboard.unsigned.in"
        const val CATALOG_PATH = "/catalog.json"
        const val CATALOG_SIG_PATH = "/catalog.json.sig"
        const val MAX_INDEX_BYTES = 4 * 1024 * 1024
        const val MAX_SIG_BYTES = 16 * 1024
        const val MAX_BYTES = 32 * 1024 * 1024
        private val HASH_RE = Regex("^[0-9a-f]{64}$")
        private val OBJECT_PATH_RE = Regex("^/objects/[0-9a-f]{64}\\.zip$")

        fun validHash(hash: String) = HASH_RE.matches(hash)
        fun objectPath(hash: String): String {
            require(validHash(hash)) { "Invalid SHA-256" }
            return "/objects/$hash.zip"
        }
        fun validStaticPath(path: String) =
            path == CATALOG_PATH || path == CATALOG_SIG_PATH || OBJECT_PATH_RE.matches(path)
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
