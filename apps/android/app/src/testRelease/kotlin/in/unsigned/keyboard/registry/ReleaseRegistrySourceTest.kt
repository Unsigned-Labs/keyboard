package `in`.unsigned.keyboard.registry

import `in`.unsigned.keyboard.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs against the release BuildConfig (`:app:testReleaseUnitTest`). */
class ReleaseRegistrySourceTest {
    @Test fun the_release_build_has_no_test_registry_and_always_verifies_the_production_signature() {
        assertFalse(BuildConfig.DEBUG)
        assertEquals("", BuildConfig.REGISTRY_TEST_URL)
        assertEquals(RegistrySource.production, RegistrySource.current)
        assertTrue(RegistrySource.current.signed)
    }
}
