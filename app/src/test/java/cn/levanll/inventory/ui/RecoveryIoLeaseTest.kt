package cn.levanll.inventory.ui

import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class RecoveryIoLeaseTest {
    @Test fun cancelledNoncooperativeOwnerRetainsLeaseUntilActualExit() = runBlocking {
        withTimeout(5_000) {
            val lease = RecoveryIoLease()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var competing = 0
            val old = launch {
                lease.runOr("blocked") {
                    entered.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    "late"
                }
            }
            try {
                entered.await()
                assertTrue(lease.busy.value)
                old.cancel()
                assertTrue(lease.busy.value)
                assertEquals("blocked", lease.runOr("blocked") { competing++; "wrong" })
                assertEquals(0, competing)
                release.complete(Unit)
                old.join()
                assertFalse(lease.busy.value)
                assertEquals("fresh", lease.runOr("blocked") { competing++; "fresh" })
                assertEquals(1, competing)
            } finally {
                release.complete(Unit)
                old.cancelAndJoin()
            }
        }
    }

    @Test fun neverStartedCancelledLazyWorkerDoesNotClaimLease() = runBlocking {
        val lease = RecoveryIoLease()
        var starts = 0
        val lazy = launch(start = CoroutineStart.LAZY) {
            lease.runOr(Unit) { starts++ }
        }
        lazy.cancelAndJoin()
        assertEquals(0, starts)
        assertFalse(lease.busy.value)
        assertEquals("fresh", lease.runOr("blocked") { "fresh" })
    }

    @Test fun exceptionReleasesLeaseAndDoesNotQueueAnotherWorker() = runBlocking {
        val lease = RecoveryIoLease()
        try {
            lease.runOr(Unit) { error("synthetic") }
            fail("failure expected")
        } catch (_: IllegalStateException) {
            assertFalse(lease.busy.value)
        }
        assertEquals("fresh", lease.runOr("blocked") { "fresh" })
    }

    @Test fun readAndWriteCurrentGrantsAreBothRequiredWithoutFallback() {
        val calls = mutableListOf<Int>()
        assertTrue(hasRecoveryReadWriteGrant { mode -> calls.add(mode); PackageManager.PERMISSION_GRANTED })
        assertEquals(listOf(Intent.FLAG_GRANT_READ_URI_PERMISSION, Intent.FLAG_GRANT_WRITE_URI_PERMISSION), calls)
        calls.clear()
        assertFalse(hasRecoveryReadWriteGrant { mode ->
            calls.add(mode)
            if (mode == Intent.FLAG_GRANT_READ_URI_PERMISSION) PackageManager.PERMISSION_GRANTED
            else PackageManager.PERMISSION_DENIED
        })
        assertEquals(listOf(Intent.FLAG_GRANT_READ_URI_PERMISSION, Intent.FLAG_GRANT_WRITE_URI_PERMISSION), calls)
        calls.clear()
        assertFalse(hasRecoveryReadWriteGrant { mode -> calls.add(mode); PackageManager.PERMISSION_DENIED })
        assertEquals(listOf(Intent.FLAG_GRANT_READ_URI_PERMISSION), calls)
    }
}
