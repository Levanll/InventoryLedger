package cn.levanll.inventory.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePackageIdentityTest {
    private val name = "cn.levanll.inventory"
    private val installed = UpdatePackageIdentity(name, 6L)

    @Test
    fun exactPackageAndNewerVersionAreRequired() {
        assertTrue(isExpectedNewerUpdate(name, installed, UpdatePackageIdentity(name, 7L)))
        for (code in listOf(0L, 5L, 6L)) {
            assertFalse(isExpectedNewerUpdate(name, installed, UpdatePackageIdentity(name, code)))
        }
        assertFalse(isExpectedNewerUpdate(name, installed, UpdatePackageIdentity("other.app", 7L)))
        assertFalse(isExpectedNewerUpdate(name, installed, UpdatePackageIdentity("cn.levanll.inventory.next", 999L)))
        assertFalse(isExpectedNewerUpdate(name, UpdatePackageIdentity("cn.levanll.inventory.next", 6L),
            UpdatePackageIdentity(name, 7L)))
        assertFalse(isExpectedNewerUpdate(name, UpdatePackageIdentity("other.app", 6L),
            UpdatePackageIdentity(name, 7L)))
    }

    @Test
    fun originalCandidateRequiresOriginalPackageAndStrictlyNewerCode() {
        val candidate = UpdatePackageIdentity(name, 10L)
        for (old in listOf(6L, 8L)) {
            val current = UpdatePackageIdentity(name, old)
            assertTrue(isExpectedNewerUpdate(name, current, candidate))
            assertFalse(isExpectedNewerUpdate(name, current,
                UpdatePackageIdentity("cn.levanll.inventory.next", 10L)))
        }
        assertFalse(isExpectedNewerUpdate(name, UpdatePackageIdentity("cn.levanll.inventory.next", 9L), candidate))
        assertFalse(isExpectedNewerUpdate(name, candidate, candidate))
        assertFalse(isExpectedNewerUpdate(name, candidate, UpdatePackageIdentity(name, 8L)))
    }

    @Test
    fun missingMetadataFailsClosed() {
        val archive = UpdatePackageIdentity(name, 7L)
        assertFalse(isExpectedNewerUpdate(name, installed, null))
        assertFalse(isExpectedNewerUpdate(name, null, archive))
        assertFalse(isExpectedNewerUpdate(name, installed, UpdatePackageIdentity(null, 7L)))
        assertFalse(isExpectedNewerUpdate(name, UpdatePackageIdentity(name, 0L), archive))
    }

    @Test
    fun androidLongVersionCodesAreNotTruncatedToInts() {
        val current = UpdatePackageIdentity(name, 4_294_967_297L)
        val next = UpdatePackageIdentity(name, 4_294_967_298L)
        assertTrue(isExpectedNewerUpdate(name, current, next))
        assertFalse(isExpectedNewerUpdate(name, current, UpdatePackageIdentity(name, 2L)))
    }
}
