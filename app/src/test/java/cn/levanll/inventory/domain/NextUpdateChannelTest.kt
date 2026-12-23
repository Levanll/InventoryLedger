package cn.levanll.inventory.domain

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class NextUpdateChannelTest {
    @Test fun unconfiguredNextCannotEnableOrCheckForUpdates() = runBlocking {
        assertEquals("cn.levanll.inventory.next", NextUpdateChannel.EXPECTED_PACKAGE_NAME)
        val checker = UpdateChecker()
        assertFalse(NextUpdateChannel.available)
        assertFalse(checker.channelAvailable)
        assertEquals(false, checker.consentState())
        checker.setEnabled(true)
        assertFalse(checker.isEnabled())
        assertEquals(false, checker.consentState())
        assertNull(checker.check(force = false))
        assertNull(checker.check(force = true))
    }
}
