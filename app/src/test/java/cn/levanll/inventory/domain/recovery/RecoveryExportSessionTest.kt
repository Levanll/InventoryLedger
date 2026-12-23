package cn.levanll.inventory.domain.recovery

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class RecoveryExportSessionTest {
    private class FakeDocument(
        private val reader: (Int) -> InputStream?,
        private val writer: () -> OutputStream?
    ) : ExportDocument {
        var reads = 0
        var writes = 0
        override fun openRead(): InputStream? = reader(++reads)
        override fun openWrite(): OutputStream? {
            writes++
            return writer()
        }
    }

    @Test fun ownershipRejectsStalePreparationAndPickerCallbacks() {
        val session = RecoveryExportSession()
        val a = requireNotNull(session.start())
        assertNull(session.start())
        assertTrue(session.discard())
        val b = requireNotNull(session.start())
        assertNotEquals(a, b)
        session.prepared(a, byteArrayOf(1))
        assertEquals(ExportPhase.PREPARING, session.state.value.phase)
        val input = byteArrayOf(2, 3)
        session.prepared(b, input)
        input[0] = 99
        assertEquals(ExportSnapshotState(ExportPhase.READY, 2), session.state.value)
        assertEquals(b, session.beginPicker())
        assertNull(session.beginPicker())
        assertFalse(session.discard())
        assertNull(session.destination(a, true))
        assertArrayEquals(byteArrayOf(2, 3), session.destination(b, true))
        assertNull(session.destination(b, true))
        session.finished(a, ExportWriteResult.VERIFIED)
        assertEquals(ExportPhase.WRITING, session.state.value.phase)
        session.finished(b, ExportWriteResult.UNVERIFIED)
        assertEquals(ExportPhase.UNVERIFIED, session.state.value.phase)
    }

    @Test fun pickerCancellationAndProcessLossCannotReuseOldDraft() {
        val session = RecoveryExportSession()
        val owner = requireNotNull(session.start())
        session.prepared(owner, byteArrayOf(7))
        assertEquals(owner, session.beginPicker())
        assertNull(session.destination(owner, false))
        assertEquals(ExportPhase.CANCELLED, session.state.value.phase)
        assertNull(session.destination(owner, true))
        val next = requireNotNull(session.start())
        session.prepared(next, byteArrayOf(8))
        assertEquals(next, session.beginPicker())
        // Represents recreated process with no ViewModel bytes and a restored UI token.
        val fresh = RecoveryExportSession()
        assertNull(fresh.destination(next, true))
        val freshOwner = requireNotNull(fresh.start())
        assertNotEquals(next, freshOwner)
        fresh.prepared(freshOwner, byteArrayOf(9))
        assertEquals(freshOwner, fresh.beginPicker())
        assertNull(fresh.destination(next, true))
        assertArrayEquals(byteArrayOf(9), fresh.destination(freshOwner, true))
        fresh.clear()
        assertEquals(ExportPhase.IDLE, fresh.state.value.phase)
        assertNull(fresh.destination(freshOwner, true))
    }

    @Test fun immutableRegistryOwnerAndSavedTicketSurviveRecreation() {
        val session = RecoveryExportSession()
        val a = requireNotNull(session.start())
        session.prepared(a, byteArrayOf(1))
        assertEquals(a, session.beginPicker())
        assertTrue(session.ownsPicker(a))
        val issuedA = ExportPickerTicket(a, issued = true)
        var saved: String? = issuedA.save()
        // A recreated Activity restores the exact key/issued flag, not the bytes.
        val recreatedA = requireNotNull(ExportPickerTicket.restore(saved))
        assertEquals(issuedA, recreatedA)
        assertEquals(issuedA.registryKey, recreatedA.registryKey)
        val callbackA: (Boolean) -> ByteArray? = { chosen ->
            saved = ExportPickerTicket.complete(saved, recreatedA.owner)
            session.destination(recreatedA.owner, chosen)
        }
        assertArrayEquals(byteArrayOf(1), callbackA(true))
        session.finished(a, ExportWriteResult.VERIFIED)
        val b = requireNotNull(session.start())
        session.prepared(b, byteArrayOf(2))
        assertEquals(b, session.beginPicker())
        val issuedB = ExportPickerTicket(b, issued = true)
        saved = issuedB.save()
        assertNotEquals(issuedA.registryKey, issuedB.registryKey)
        // Adversarial duplicate A while B is pending: neither clear nor stamp B.
        assertNull(callbackA(true))
        assertEquals(issuedB, ExportPickerTicket.restore(saved))
        assertTrue(session.ownsPicker(b))
        assertEquals(ExportPhase.PICKER, session.state.value.phase)
        val callbackB: (Boolean) -> ByteArray? = { chosen ->
            saved = ExportPickerTicket.complete(saved, issuedB.owner)
            session.destination(issuedB.owner, chosen)
        }
        assertArrayEquals(byteArrayOf(2), callbackB(true))
        assertNull(callbackB(true))
        assertNull(saved)
        // Process loss: only saved opaque ticket, no session draft.
        val fresh = RecoveryExportSession()
        val restored = requireNotNull(ExportPickerTicket.restore(issuedB.save()))
        assertFalse(fresh.ownsPicker(restored.owner))
        assertNull(fresh.destination(restored.owner, true))
        assertNull(ExportPickerTicket.restore("1:invalid"))
    }

    @Test fun failedPreparationAndPickerReleaseDraft() {
        val s = RecoveryExportSession()
        val a = requireNotNull(s.start())
        s.prepared(a, byteArrayOf())
        assertEquals(ExportPhase.PREPARE_FAILED, s.state.value.phase)
        val b = requireNotNull(s.start())
        s.prepared(b, byteArrayOf(1))
        s.beginPicker()
        s.pickerFailed(b)
        assertEquals(ExportPhase.PICKER_FAILED, s.state.value.phase)
        assertNull(s.destination(b, true))
        val c = requireNotNull(s.start())
        s.prepared(c, byteArrayOf(2))
        assertEquals(c, s.beginPicker())
        assertArrayEquals(byteArrayOf(2), s.destination(c, true))
        s.finished(c, ExportWriteResult.VERIFIED)
        assertEquals(ExportPhase.VERIFIED, s.state.value.phase)
        assertNull(s.destination(c, true))
    }

    @Test fun exactReadbackAcrossChunksIsTheOnlyVerifiedWrite() {
        val bytes = ByteArray(8193) { (it % 251).toByte() }
        val sink = ByteArrayOutputStream()
        val document = FakeDocument(
            reader = { n -> ByteArrayInputStream(if (n == 1) byteArrayOf() else sink.toByteArray()) },
            writer = { sink }
        )
        assertEquals(ExportWriteResult.VERIFIED, writeRecoverySnapshot(bytes, document))
        assertArrayEquals(bytes, sink.toByteArray())
        assertEquals(2, document.reads)
        assertEquals(1, document.writes)
    }

    @Test fun noAttemptWhenNewDocumentCannotBeConfirmedEmpty() {
        val cases = listOf<() -> InputStream?>(
            { null },
            { throw SecurityException() },
            { throw CancellationException("provider read") },
            { ByteArrayInputStream(byteArrayOf(1)) },
            { object : ByteArrayInputStream(byteArrayOf()) {
                override fun close() { throw IOException() }
            } }
        )
        for (reader in cases) {
            val doc = FakeDocument({ reader() }, { error("must not open output") })
            assertEquals(ExportWriteResult.REFUSED, writeRecoverySnapshot(byteArrayOf(42), doc))
            assertEquals(0, doc.writes)
        }
        val unused = FakeDocument({ error("must not read") }, { error("must not write") })
        assertEquals(ExportWriteResult.REFUSED, writeRecoverySnapshot(byteArrayOf(), unused))
        assertEquals(0, unused.reads)
    }

    @Test fun cancellationBeforeWritingDoesNotOpenOutput() {
        val doc = FakeDocument({ ByteArrayInputStream(byteArrayOf()) }, { error("must not write") })
        var checks = 0
        var cancelled = false
        assertThrows(CancellationException::class.java) {
            writeRecoverySnapshot(byteArrayOf(1), doc) {
                if (++checks == 2) cancelled = true
                if (cancelled) throw CancellationException("synthetic")
            }
        }
        assertEquals(1, doc.reads)
        assertEquals(0, doc.writes)
    }

    @Test fun lifecycleCancellationAfterPartialChunkDoesNotCompleteOldSession() {
        val session = RecoveryExportSession()
        val owner = requireNotNull(session.start())
        session.prepared(owner, ByteArray(8193) { 7 })
        session.beginPicker()
        val bytes = requireNotNull(session.destination(owner, true))
        val sink = ByteArrayOutputStream()
        val doc = FakeDocument({ ByteArrayInputStream(byteArrayOf()) }, { sink })
        var cancelled = false
        assertThrows(CancellationException::class.java) {
            writeRecoverySnapshot(bytes, doc) {
                if (sink.size() == 8192) cancelled = true
                if (cancelled) throw CancellationException("synthetic lifecycle")
            }
        }
        assertEquals(8192, sink.size())
        assertEquals(1, doc.writes)
        session.clear() // ViewModel gone; partial external file not auto-deleted.
        session.finished(owner, ExportWriteResult.VERIFIED)
        assertEquals(ExportPhase.IDLE, session.state.value.phase)
    }

    @Test fun providerCancellationExceptionIsTerminalWhenCallerActive() {
        val session = RecoveryExportSession()
        val owner = requireNotNull(session.start())
        session.prepared(owner, byteArrayOf(1, 2))
        session.beginPicker()
        val bytes = requireNotNull(session.destination(owner, true))
        val doc = FakeDocument({ ByteArrayInputStream(byteArrayOf()) }, {
            object : OutputStream() {
                override fun write(b: Int) { throw CancellationException("provider") }
            }
        })
        val result = writeRecoverySnapshot(bytes, doc) // Caller is active.
        assertEquals(ExportWriteResult.UNVERIFIED, result)
        session.finished(owner, result)
        assertEquals(ExportPhase.UNVERIFIED, session.state.value.phase)
        assertNotNull(session.start())
    }

    @Test fun partialFailedOrUnverifiedWriteNeverReportsSuccess() {
        val bytes = byteArrayOf(1, 2, 3)
        val failedWriters = listOf<() -> OutputStream?>(
            { null }, { throw SecurityException() },
            { object : OutputStream() { override fun write(b: Int) { throw IOException() } } },
            { object : ByteArrayOutputStream() { override fun close() { throw IOException() } } }
        )
        for (writer in failedWriters) {
            val doc = FakeDocument({ ByteArrayInputStream(byteArrayOf()) }, writer)
            assertEquals(ExportWriteResult.UNVERIFIED, writeRecoverySnapshot(bytes, doc))
            assertEquals(1, doc.writes)
        }
        var prefix = 0
        val partial = FakeDocument({ ByteArrayInputStream(byteArrayOf()) }, {
            object : OutputStream() {
                override fun write(b: Int) {
                    if (prefix == 1) throw IOException()
                    prefix++
                }
            }
        })
        assertEquals(ExportWriteResult.UNVERIFIED, writeRecoverySnapshot(bytes, partial))
        assertEquals(1, prefix)
        val failedReaders = listOf<() -> InputStream?>(
            { null }, { throw IOException() },
            { ByteArrayInputStream(byteArrayOf(1, 2)) },
            { ByteArrayInputStream(byteArrayOf(1, 9, 3)) },
            { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) },
            { object : InputStream() {
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int = 0
            } },
            { object : ByteArrayInputStream(bytes) { override fun close() { throw IOException() } } }
        )
        for (reader in failedReaders) {
            val doc = FakeDocument({ n -> if (n == 1) ByteArrayInputStream(byteArrayOf()) else reader() },
                { ByteArrayOutputStream() })
            assertEquals(ExportWriteResult.UNVERIFIED, writeRecoverySnapshot(bytes, doc))
            assertEquals(1, doc.writes)
            assertEquals(2, doc.reads)
        }
    }
}
