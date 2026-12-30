package cn.levanll.inventory.domain.recovery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RecoveryLocalReviewTest {
    private fun fixture(): ByteArray {
        val path = "scripts/recovery_contract_fixture_v1.json"
        val cwd = File(System.getProperty("user.dir"))
        val matches = listOf(File(cwd, path), File(cwd.parentFile ?: cwd, path))
            .map { it.canonicalFile }.distinct().filter { it.isFile }
        assertEquals("Exactly one checked-in synthetic fixture required", 1, matches.size)
        return matches.single().readBytes()
    }

    private fun cleared(raw: ByteArray) = assertTrue("owned buffer cleared", raw.all { it == 0.toByte() })

    @Test fun strictCompleteCaptureReturnsOnlyExpectedCountsAndClearsOwnedBuffer() = runBlocking {
        val owned = fixture()
        val expected = RecoveryPreflightV1.inspect(owned.copyOf())
        var captures = 0
        val observed = observeLocalRecoveryCapture { captures++; owned } as RecoveryLocalObservation.Ready
        assertEquals(expected, observed.report)
        assertTrue(observed.report.blockers.isEmpty())
        assertEquals(mapOf(
            RecoveryPreflightFinding.OPAQUE_IMAGE_URI to 1,
            RecoveryPreflightFinding.STALE_BARCODE_MEMO_CATEGORY to 1,
            RecoveryPreflightFinding.STALE_CATEGORY_RULE_CATEGORY to 1,
            RecoveryPreflightFinding.STALE_ITEM_CATEGORY to 1,
            RecoveryPreflightFinding.STALE_LAST_CATEGORY to 1
        ), observed.report.warnings)
        assertFalse(observed.toString().contains("Synthetic"))
        assertFalse(observed.toString().contains("content://"))
        assertFalse(observed.toString().contains("9007199254740993"))
        assertEquals(1, captures)
        cleared(owned)
    }

    @Test fun validEmptyCountsAreDistinctFromUnavailable() = runBlocking {
        val model = RecoverySnapshotV1(
            createdAt = 0L, appVersion = "synthetic", sequences = RecoverySequences(0, 0, 0, 0, 0),
            categories = emptyList(), items = emptyList(), records = emptyList(),
            rules = emptyList(), barcodes = emptyList(),
            memos = listOf(RecoveryFormMemoRow("seed_version", "2", 0L))
        )
        val owned = model.encode()
        val result = observeLocalRecoveryCapture { owned } as RecoveryLocalObservation.Ready
        assertTrue(result.report.blockers.isEmpty())
        assertTrue(result.report.warnings.isEmpty())
        assertNotEquals(RecoveryLocalObservation.Unavailable, result)
        cleared(owned)
    }

    @Test fun malformedDigestUtf8AndOversizeNeverProducePartialCounts() = runBlocking {
        val corruptDigest = fixture()
        val digest = "11a8498ea9f168285bde42f80c6a2a33353936f3db198f4dd733dc9782a65aff"
        val text = corruptDigest.toString(Charsets.UTF_8)
        assertTrue(text.contains(digest))
        val changed = text.replace(digest, "0" + digest.drop(1)).toByteArray(Charsets.UTF_8)
        for (owned in listOf(byteArrayOf(), byteArrayOf(0xc3.toByte(), 0x28),
            ByteArray(RecoveryWire.MAX_BYTES + 1) { 7 }, changed)) {
            var captures = 0
            assertSame(RecoveryLocalObservation.Unavailable, observeLocalRecoveryCapture { captures++; owned })
            assertEquals(1, captures)
            cleared(owned)
        }
    }

    @Test fun captureExceptionReturnsGenericUnavailableWithoutRetryOrDetail() = runBlocking {
        var captures = 0
        val result = observeLocalRecoveryCapture {
            captures++
            throw IllegalStateException("synthetic-private-error")
        }
        assertSame(RecoveryLocalObservation.Unavailable, result)
        assertFalse(result.toString().contains("synthetic-private-error"))
        assertEquals(1, captures)
    }

    @Test fun localCancellationIsRethrownNotTurnedIntoUnavailable() = runBlocking {
        var captures = 0
        try {
            observeLocalRecoveryCapture { captures++; throw CancellationException("synthetic-cancel") }
            fail("expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, captures)
        }
    }

    @Test fun alreadyCancelledCoroutineDoesNotInvokeCapture() = runBlocking {
        var captures = 0
        var propagated = false
        val child = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext()[Job]!!.cancel()
            try {
                observeLocalRecoveryCapture { captures++; fixture() }
            } catch (_: CancellationException) { propagated = true }
        }
        child.join()
        assertTrue(propagated)
        assertEquals(0, captures)
    }

    @Test fun cancelledLateCaptureCannotPublishAndOwnedBufferIsCleared() = runBlocking {
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val owned = fixture()
            var result: RecoveryLocalObservation? = null
            var propagated = false
            var captures = 0
            val child = launch {
                try {
                    result = observeLocalRecoveryCapture {
                        captures++
                        entered.complete(Unit)
                        withContext(NonCancellable) { release.await() }
                        owned
                    }
                } catch (_: CancellationException) { propagated = true }
            }
            try {
                entered.await()
                child.cancel()
                assertTrue(release.complete(Unit))
                child.join()
                assertTrue(propagated)
                assertNull("cancelled owner must not receive counts", result)
                assertEquals(1, captures)
                cleared(owned)
            } finally { release.complete(Unit); child.cancel(); child.join() }
        }
    }

    @Test fun fatalErrorsAreNotConvertedToOrdinaryUnavailable() = runBlocking {
        val marker = AssertionError("synthetic fatal test marker")
        try {
            observeLocalRecoveryCapture { throw marker }
            fail("expected error to propagate")
        } catch (e: AssertionError) {
            assertSame(marker, e)
        }
    }
}
