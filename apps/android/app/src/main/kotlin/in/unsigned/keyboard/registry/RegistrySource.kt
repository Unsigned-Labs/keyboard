package `in`.unsigned.keyboard.registry

import `in`.unsigned.keyboard.BuildConfig

/**
 * The registry this build reads. Release builds read the production registry and require its
 * catalog signed by the Unsigned Labs key. A debug build made with `-PregistryTestUrl=<origin>`
 * reads that local test registry instead: `catalog.json` only, no signature, loopback HTTP
 * allowed. Pack downloads are checked against the catalog's size and SHA-256 either way.
 */
internal data class RegistrySource(val origin: String, val signed: Boolean) {
    fun client(consent: () -> Boolean): RegistryClient =
        RegistryClient(origin, allowLocalHttp = !signed, signedCatalog = signed, consent = consent)

    companion object {
        val production = RegistrySource(RegistryClient.DEFAULT_BASE, signed = true)

        val current: RegistrySource by lazy { select(BuildConfig.DEBUG, BuildConfig.REGISTRY_TEST_URL) }

        fun select(debug: Boolean, testUrl: String): RegistrySource =
            if (debug && testUrl.isNotEmpty()) RegistrySource(testUrl, signed = false) else production
    }
}
