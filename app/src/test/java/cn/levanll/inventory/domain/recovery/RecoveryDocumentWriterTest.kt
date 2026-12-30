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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RecoveryDocumentWriterTest {
    private fun fixture(): ByteArray {
        val path = "scripts/recovery_contract_fixture_v1.json"
        val cwd = File(System.getProperty("user.dir"))
        val matches = listOf(File(cwd, path), File(cwd.parentFile ?: cwd, path))
            .map { it.canonicalFile }.distinct().filter { it.isFile }
        assertEquals("Exactly one checked-in synthetic fixture required", 1, matches.size)
        return matches.single().readBytes()
    }

    private fun cleared(raw: ByteArray) = assertTrue("owned capture cleared", raw.all { it == 0.toByte() })

    private enum class Fault {
        NONE, OPEN_OUTPUT_NULL, OPEN_OUTPUT_THROW, WRITE, FLUSH, OUTPUT_CLOSE,
        MUTATE_WRITE, OPEN_INPUT_NULL, OPEN_INPUT_THROW, TRUNCATE, ALTER, EXTRA, STALL,
        MUTATE_READ, INPUT_CLOSE
    }

    private class SyntheticTarget(
        private val fault: Fault = Fault.NONE,
        private val beforeWrite: () -> Unit = {},
        private val mutateAfterWrite: Boolean = false
    ) : RecoveryDocumentTarget {
        val events = mutableListOf<String>()
        private val saved = ByteArrayOutputStream()
        val writeSizes = mutableListOf<Int>()
        val writeBuffers = mutableListOf<ByteArray>()
        val readBuffers = mutableListOf<ByteArray>()
        var observedBytes = 0
            private set
        fun contents(): ByteArray = saved.toByteArray()
        private fun fail(): Nothing = throw IOException("synthetic-private-provider-detail")

        override fun openForWrite(): OutputStream? {
            events.add("output")
            if (fault == Fault.OPEN_OUTPUT_NULL) return null
            if (fault == Fault.OPEN_OUTPUT_THROW) fail()
            return object : OutputStream() {
                override fun write(b: Int) = error("bulk write required")
                override fun write(b: ByteArray, off: Int, len: Int) {
                    events.add("write")
                    writeSizes.add(len)
                    writeBuffers.add(b)
                    beforeWrite()
                    if (fault == Fault.WRITE) {
                        saved.write(b, off, minOf(len, 2))
                        fail()
                    }
                    if (fault == Fault.MUTATE_WRITE) b[off] = (b[off].toInt() xor 1).toByte()
                    saved.write(b, off, len)
                    if (mutateAfterWrite) b.fill(0x5a.toByte())
                }
                override fun flush() {
                    events.add("flush")
                    if (fault == Fault.FLUSH) fail()
                }
                override fun close() {
                    events.add("output-close")
                    if (fault == Fault.OUTPUT_CLOSE) fail()
                }
            }
        }

        override fun openForReadback(): InputStream? {
            events.add("input")
            check(events.count { it == "output-close" } == 1)
            if (fault == Fault.OPEN_INPUT_NULL) return null
            if (fault == Fault.OPEN_INPUT_THROW) fail()
            val exact = saved.toByteArray()
            val observed = when (fault) {
                Fault.TRUNCATE -> exact.copyOf(exact.size - 1)
                Fault.ALTER -> exact.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
                Fault.EXTRA -> exact + 0.toByte()
                else -> exact
            }
            val underlying = ByteArrayInputStream(observed)
            return object : InputStream() {
                override fun read(): Int = underlying.read().also { if (it != -1) observedBytes++ }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    readBuffers.add(b)
                    if (fault == Fault.STALL) return 0
                    val n = underlying.read(b, off, minOf(11, len))
                    if (n > 0) {
                        observedBytes += n
                        if (fault == Fault.MUTATE_READ) b[off] = (b[off].toInt() xor 1).toByte()
                    }
                    return n
                }
                override fun close() {
                    events.add("input-close")
                    underlying.close()
                    if (fault == Fault.INPUT_CLOSE) fail()
                }
            }
        }
    }

    @Test fun wholeSyntheticDocumentPreservedAndVerifiedAfterClose() = runBlocking {
        val owned = fixture()
        val expected = owned.copyOf()
        val target = SyntheticTarget()
        var captures = 0
        val result = writeRecoveryDocument({ captures++; owned }, target) as RecoveryDocumentWriteResult.Verified
        assertEquals(1, captures)
        assertArrayEquals(expected, target.contents())
        assertEquals(expected.size, result.byteCount)
        assertEquals(RecoveryWire.sha256(expected), result.sha256)
        assertEquals(RecoveryPreflightV1.inspect(expected), result.preflight)
        assertTrue(result.preflight.warnings.isNotEmpty())
        assertEquals(listOf("output", "write", "flush", "output-close", "input", "input-close"), target.events)
        assertFalse(result.toString().contains("Synthetic"))
        assertFalse(result.toString().contains("content://"))
        cleared(owned)
    }

    @Test fun quarantinedButValidDocumentIsNotNormalizedOrRefused() = runBlocking {
        val owned = RecoverySnapshotV1(
            createdAt = 0L, appVersion = "synthetic", sequences = RecoverySequences(0, 0, 0, 0, 0),
            categories = emptyList(), items = emptyList(), records = emptyList(),
            rules = emptyList(), barcodes = emptyList(), memos = emptyList()
        ).encode()
        val exact = owned.copyOf()
        val target = SyntheticTarget()
        val result = writeRecoveryDocument({ owned }, target) as RecoveryDocumentWriteResult.Verified
        assertEquals(mapOf(RecoveryPreflightFinding.UNSUPPORTED_SEED_VERSION to 1), result.preflight.blockers)
        assertArrayEquals(exact, target.contents())
        cleared(owned)
    }

    @Test fun largeValidDocumentUsesBoundedChunksAndExactReadback() = runBlocking {
        val owned = RecoverySnapshotV1(
            createdAt = 0L, appVersion = "synthetic", sequences = RecoverySequences(0, 0, 0, 0, 0),
            categories = emptyList(), items = emptyList(), records = emptyList(),
            rules = emptyList(), barcodes = emptyList(), memos = listOf(
                RecoveryFormMemoRow("seed_version", "2", 0L),
                RecoveryFormMemoRow("synthetic_a", "a".repeat(40_000), 0L),
                RecoveryFormMemoRow("synthetic_b", "b".repeat(40_000), 0L)
            )
        ).encode()
        val exact = owned.copyOf()
        val target = SyntheticTarget()
        assertTrue(exact.size > 64 * 1024)
        assertTrue(writeRecoveryDocument({ owned }, target) is RecoveryDocumentWriteResult.Verified)
        assertTrue(target.writeSizes.size > 1)
        assertTrue(target.writeSizes.all { it in 1..64 * 1024 })
        assertEquals(exact.size, target.observedBytes)
        assertArrayEquals(exact, target.contents())
        cleared(owned)
    }

    @Test fun malformedAndOversizeCaptureNeverRequestsDestination() = runBlocking {
        val digest = "11a8498ea9f168285bde42f80c6a2a33353936f3db198f4dd733dc9782a65aff"
        val text = fixture().toString(Charsets.UTF_8)
        assertTrue(text.contains(digest))
        for (owned in listOf(
            byteArrayOf(), byteArrayOf(0xc3.toByte(), 0x28),
            ByteArray(RecoveryWire.MAX_BYTES + 1) { 7 },
            text.replace(digest, "0" + digest.drop(1)).toByteArray(Charsets.UTF_8)
        )) {
            val target = SyntheticTarget()
            assertSame(RecoveryDocumentWriteResult.CaptureUnavailable, writeRecoveryDocument({ owned }, target))
            assertTrue(target.events.isEmpty())
            cleared(owned)
        }
    }

    @Test fun captureFailureNeverLeaksDetailsOrRequestsDestination() = runBlocking {
        val target = SyntheticTarget()
        var captures = 0
        val result = writeRecoveryDocument({
            captures++
            throw IOException("synthetic-private-capture-detail")
        }, target)
        assertSame(RecoveryDocumentWriteResult.CaptureUnavailable, result)
        assertEquals(1, captures)
        assertTrue(target.events.isEmpty())
    }

    @Test fun providerFailuresAndBadReadbackNeverClaimVerifiedOrRetry() = runBlocking {
        for (fault in Fault.values().filter { it != Fault.NONE }) {
            val owned = fixture()
            val target = SyntheticTarget(fault)
            val result = writeRecoveryDocument({ owned }, target)
            assertSame(fault.name, RecoveryDocumentWriteResult.DestinationUnverified, result)
            assertEquals(fault.name, 1, target.events.count { it == "output" })
            assertTrue(fault.name, target.events.count { it == "input" } <= 1)
            assertTrue(fault.name, target.events.count { it == "output-close" } <= 1)
            assertTrue(fault.name, target.events.count { it == "input-close" } <= 1)
            if (fault in listOf(Fault.WRITE, Fault.FLUSH, Fault.OUTPUT_CLOSE)) {
                assertEquals(fault.name, 1, target.events.count { it == "output-close" })
                assertFalse(target.events.contains("input"))
            }
            if (fault in listOf(Fault.TRUNCATE, Fault.ALTER, Fault.EXTRA, Fault.STALL,
                    Fault.MUTATE_WRITE, Fault.MUTATE_READ, Fault.INPUT_CLOSE)) {
                assertEquals(fault.name, 1, target.events.count { it == "input-close" })
            }
            assertTrue(target.observedBytes <= owned.size + 1)
            assertTrue(target.writeBuffers.distinct().all { it !== owned && it.all { byte -> byte == 0.toByte() } })
            assertTrue(target.readBuffers.distinct().all { it !== owned && it.all { byte -> byte == 0.toByte() } })
            cleared(owned)
        }
    }

    @Test fun providerCannotMutateTheOwnedCaptureByWritingIntoItsScratchArgument() = runBlocking {
        val owned = fixture()
        val exact = owned.copyOf()
        val target = SyntheticTarget(Fault.MUTATE_WRITE)
        assertSame(RecoveryDocumentWriteResult.DestinationUnverified, writeRecoveryDocument({ owned }, target))
        assertFalse(exact.contentEquals(target.contents()))
        assertTrue(target.writeBuffers.isNotEmpty())
        assertTrue(target.writeBuffers.distinct().all { it !== owned && it.all { byte -> byte == 0.toByte() } })
        assertTrue(target.readBuffers.distinct().all { it !== owned && it.all { byte -> byte == 0.toByte() } })
        cleared(owned)
    }

    @Test fun mutationAfterCorrectProviderCopyCannotAlterTheExpectedDigest() = runBlocking {
        val owned = fixture()
        val exact = owned.copyOf()
        val target = SyntheticTarget(mutateAfterWrite = true)
        val result = writeRecoveryDocument({ owned }, target) as RecoveryDocumentWriteResult.Verified
        assertArrayEquals(exact, target.contents())
        assertEquals(RecoveryWire.sha256(exact), result.sha256)
        assertTrue(target.writeBuffers.isNotEmpty() && target.readBuffers.isNotEmpty())
        assertTrue(target.writeBuffers.distinct().all { it !== owned && it.all { byte -> byte == 0.toByte() } })
        assertTrue(target.readBuffers.distinct().all { it !== owned && it.all { byte -> byte == 0.toByte() } })
        cleared(owned)
    }

    @Test fun corruptBytesReturnedThroughInputScratchCannotBecomeExpectedBytes() = runBlocking {
        val owned = fixture()
        val exact = owned.copyOf()
        val target = SyntheticTarget(Fault.MUTATE_READ)
        assertSame(RecoveryDocumentWriteResult.DestinationUnverified, writeRecoveryDocument({ owned }, target))
        assertArrayEquals(exact, target.contents())
        assertTrue(target.readBuffers.isNotEmpty())
        assertTrue(target.readBuffers.distinct().all { it !== owned && it.all { byte -> byte == 0.toByte() } })
        cleared(owned)
    }

    @Test fun cancelledLateCaptureNeverOpensTargetAndClearsOwnedData() = runBlocking {
        withTimeout(5_000) {
            val owned = fixture()
            val target = SyntheticTarget()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var observed: RecoveryDocumentWriteResult? = null
            var propagated = false
            val child = launch {
                try {
                    observed = writeRecoveryDocument({
                        entered.complete(Unit)
                        withContext(NonCancellable) { release.await() }
                        owned
                    }, target)
                } catch (_: CancellationException) { propagated = true }
            }
            try {
                entered.await()
                child.cancel()
                release.complete(Unit)
                child.join()
                assertTrue(propagated)
                assertNull(observed)
                assertTrue(target.events.isEmpty())
                cleared(owned)
            } finally { release.complete(Unit); child.cancel(); child.join() }
        }
    }

    @Test fun cancellationAfterProviderWriteClosesWithoutReadbackOrSuccess() = runBlocking {
        withTimeout(10_000) {
            val owned = fixture()
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val target = SyntheticTarget(beforeWrite = {
                entered.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
            })
            var result: RecoveryDocumentWriteResult? = null
            var propagated = false
            val child = launch {
                try {
                    result = writeRecoveryDocument({ owned }, target)
                } catch (_: CancellationException) { propagated = true }
            }
            try {
                entered.await()
                child.cancel()
                release.countDown()
                child.join()
                assertTrue(propagated)
                assertNull(result)
                assertEquals(listOf("output", "write", "output-close"), target.events)
                cleared(owned)
            } finally { release.countDown(); child.cancel(); child.join() }
        }
    }

    @Test fun alreadyCancelledOwnerCannotCaptureOrOpenTarget() = runBlocking {
        var calls = 0
        var propagated = false
        val target = SyntheticTarget()
        val child = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext()[Job]!!.cancel()
            try { writeRecoveryDocument({ calls++; fixture() }, target) }
            catch (_: CancellationException) { propagated = true }
        }
        child.join()
        assertTrue(propagated)
        assertEquals(0, calls)
        assertTrue(target.events.isEmpty())
    }

    @Test fun fatalErrorsAreNotConvertedIntoOrdinaryFailures() = runBlocking {
        val target = SyntheticTarget()
        val marker = AssertionError("synthetic fatal")
        try {
            writeRecoveryDocument({ throw marker }, target)
            fail("expected error")
        } catch (e: AssertionError) { assertSame(marker, e) }
        assertTrue(target.events.isEmpty())
    }
}
