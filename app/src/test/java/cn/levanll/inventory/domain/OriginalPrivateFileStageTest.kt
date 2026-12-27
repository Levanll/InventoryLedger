package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class OriginalPrivateFileStageTest {
    private val bytes = "Synthetic private receipt bytes; NOT an APK".toByteArray()
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private val candidate = OriginalUpdateTrust.Candidate(
        OriginalUpdateTrust.Descriptor("1.4.5", 11, "12".repeat(20), "InventoryLedger-1.4.5.apk",
            bytes.size.toLong(), hash),
        "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/InventoryLedger-1.4.5.apk"
    )
    private class MemoryStore : OriginalPrivateFileStage.PrivateStore {
        var creates = 0
        var foreign = false
        var createEffect: (() -> Unit)? = null
        var createFailure: Throwable? = null
        var configure: (MemoryLease) -> Unit = {}
        lateinit var owned: MemoryLease
        fun hasLease() = ::owned.isInitialized
        override fun createExclusive(token: Any): OriginalPrivateFileStage.Lease {
            creates++
            createEffect?.invoke()
            createFailure?.let { throw it }
            owned = MemoryLease(if (foreign) Any() else token).also(configure)
            return owned
        }
    }
    private class MemoryLease(override var token: Any) : OriginalPrivateFileStage.Lease {
        val buffer = ByteArrayOutputStream()
        var writerOpens = 0
        var writerCloses = 0
        var seals = 0
        var reads = 0
        var readCloses = 0
        var discarded = 0
        var readBytes = 0
        var readCalls = 0
        var writeCalls = 0
        var closeFailure: Throwable? = null
        var writeFailure: Throwable? = null
        var readFailure: Throwable? = null
        var invalidReadCount: Int? = null
        var readCloseFailure: Throwable? = null
        var cleanupFailure: Throwable? = null
        var cleanupOk = true
        var cleanupEffect: (() -> Unit)? = null
        var sealOk = true
        var writerOpenEffect: (() -> Unit)? = null
        var readOpenEffect: (() -> Unit)? = null
        var writeEffect: (() -> Unit)? = null
        var writerCloseEffect: (() -> Unit)? = null
        var readCloseEffect: (() -> Unit)? = null
        var readEffect: (() -> Unit)? = null
        var sealEffect: (() -> Unit)? = null
        var transform: (ByteArray) -> ByteArray = { it }
        override fun openWriter(): OutputStream {
            assertEquals(0, writerOpens++)
            writerOpenEffect?.invoke()
            return object : OutputStream() {
                override fun write(b: Int) { error("unexpected single-byte write") }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    writeCalls++
                    writeFailure?.let { throw it }
                    buffer.write(b, off, len)
                    writeEffect?.invoke()
                }
                override fun close() {
                    assertEquals(0, writerCloses++)
                    writerCloseEffect?.invoke()
                    closeFailure?.let { throw it }
                }
            }
        }
        override fun seal(): Boolean {
            assertEquals(1, writerCloses)
            assertEquals(0, seals++)
            sealEffect?.invoke()
            return sealOk
        }
        override fun openSealedRead(): InputStream {
            assertEquals(1, seals)
            assertTrue(sealOk)
            reads++
            readOpenEffect?.invoke()
            val actual = ByteArrayInputStream(transform(buffer.toByteArray()))
            return object : InputStream() {
                override fun read(): Int = error("unexpected unbounded read route")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    readCalls++
                    readFailure?.let { throw it }
                    invalidReadCount?.let { return it }
                    val n = actual.read(b, off, len)
                    if (n > 0) readBytes += n
                    readEffect?.invoke()
                    return n
                }
                override fun close() {
                    readCloses++
                    readCloseEffect?.invoke()
                    readCloseFailure?.let { throw it }
                }
            }
        }
        override fun discard(): Boolean {
            assertEquals(0, discarded++)
            cleanupFailure?.let { throw it }
            cleanupEffect?.invoke()
            return cleanupOk
        }
    }
    private inner class Fixture(responseOverride: ByteArray? = null) : OriginalBoundedTransport.DownloadOwner {
        val response = responseOverride ?: bytes
        val session = OriginalInstallSession()
        val completion = OriginalUpdateCheckSession.Completion.Verified(candidate)
        val fresh = mapOf(OriginalUpdateCheckPolicy.ENABLED to true, OriginalUpdateCheckPolicy.LAST_CHECK to 100L)
        val selection = session.select(completion, completion, fresh)!!
        val storage = MemoryStore()
        var live = true
        var requests = 0
        var wireCloses = 0
        var wireReads = 0
        var currentEffect: (() -> Unit)? = null
        var authorizeEffect: (() -> Unit)? = null
        var wireOpenEffect: (() -> Unit)? = null
        var wireReadEffect: (() -> Unit)? = null
        var wireCloseEffect: (() -> Unit)? = null
        val transport = OriginalBoundedTransport { request ->
            assertEquals(candidate.apkUrl, request.url)
            assertEquals(0, requests++)
            wireOpenEffect?.invoke()
            object : OriginalBoundedTransport.Response {
                override val status = 200
                override val headers = emptyList<OriginalBoundedTransport.Header>()
                override val body = object : ByteArrayInputStream(response) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        wireReads++
                        val count = super.read(b, off, len)
                        wireReadEffect?.invoke()
                        return count
                    }
                }
                override fun close() { wireCloses++; body.close(); wireCloseEffect?.invoke() }
            }
        }
        val stage = OriginalPrivateFileStage(selection, this, transport, storage)
        override fun authorize(selection: OriginalInstallSession.Selection, purpose: OriginalBoundedTransport.Purpose): Boolean {
            val accepted = current(selection) && purpose == OriginalBoundedTransport.Purpose.APK && requests == 0
            authorizeEffect?.invoke()
            return accepted
        }
        override fun current(selection: OriginalInstallSession.Selection): Boolean {
            currentEffect?.invoke()
            return live && selection === this.selection
        }
    }
    private fun ready(result: OriginalPrivateFileStage.Result) =
        (result as OriginalPrivateFileStage.Result.Ready).receipt
    private fun rejected(result: OriginalPrivateFileStage.Result, clean: Boolean = true) {
        assertEquals(OriginalPrivateFileStage.Result.Rejected(clean), result)
    }

    @Test fun exactClosedReadbackReceiptAndOneShotOwnedCleanup() {
        val f = Fixture()
        val receipt = ready(f.stage.stage())
        val lease = f.storage.owned
        assertSame(f.selection, receipt.selection)
        assertSame(lease.token, receipt.fileToken)
        assertEquals(bytes.size.toLong(), receipt.bytes)
        assertEquals(hash, receipt.sha256)
        assertEquals(1, f.wireCloses)
        assertEquals(1, lease.writerCloses)
        assertEquals(1, lease.seals)
        assertEquals(1, lease.readCloses)
        assertEquals(bytes.size, lease.readBytes)
        assertEquals(0, lease.discarded)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.stage())
        assertSame(receipt, ready(f.stage.recheck(receipt)))
        assertEquals(2, lease.readCloses)
        val forged = OriginalPrivateFileStage.Receipt(receipt.selection, receipt.fileToken, receipt.bytes, receipt.sha256)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.recheck(forged))
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.discard(forged))
        f.live = false
        assertEquals(OriginalPrivateFileStage.Result.Discarded(true), f.stage.discard(receipt))
        assertEquals(1, lease.discarded)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.discard(receipt))
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.recheck(receipt))
    }

    @Test fun successfulStreamDoesNotTrustTruncatedExtendedOrSameLengthChangedSealedBytes() {
        val transforms: List<(ByteArray) -> ByteArray> = listOf(
            { it.copyOf(it.size - 1) }, { it + byteArrayOf(1, 2, 3) },
            { it.copyOf().also { b -> b[0] = (b[0].toInt() xor 1).toByte() } }
        )
        for (change in transforms) {
            val f = Fixture()
            f.storage.configure = { it.transform = change }
            rejected(f.stage.stage())
            val lease = f.storage.owned
            assertEquals(1, f.wireCloses)
            assertEquals(1, lease.writerCloses)
            assertEquals(1, lease.readCloses)
            assertTrue(lease.readBytes <= bytes.size + 1)
            assertEquals(1, lease.discarded)
            assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.stage())
        }
    }

    @Test fun d1RejectionAndWriterFailureNeverSealOrRead() {
        for (response in listOf(bytes.copyOf(1), bytes + byteArrayOf(1), bytes.copyOf().also { it[0] = 0 })) {
            val f = Fixture(response)
            rejected(f.stage.stage())
            assertEquals(1, f.storage.owned.writerCloses)
            assertEquals(0, f.storage.owned.seals)
            assertEquals(0, f.storage.owned.reads)
            assertEquals(1, f.storage.owned.discarded)
        }
        val f = Fixture()
        f.storage.configure = { it.writeFailure = IOException() }
        rejected(f.stage.stage())
        assertEquals(1, f.storage.owned.writerCloses)
        assertEquals(0, f.storage.owned.seals)
        assertEquals(1, f.storage.owned.discarded)
    }

    @Test fun closeOrSealOrReadFailureNeverProducesReceipt() {
        for (config in listOf<(MemoryLease) -> Unit>(
            { it.closeFailure = IOException() }, { it.sealOk = false },
            { it.readFailure = IOException() }, { it.readCloseFailure = IOException() }
        )) {
            val f = Fixture()
            f.storage.configure = config
            rejected(f.stage.stage())
            assertEquals(1, f.storage.owned.discarded)
            assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.stage())
        }
    }

    @Test fun revocationAtEveryOwnedBoundaryPreventsReceipt() {
        val before = Fixture()
        before.live = false
        rejected(before.stage.stage())
        assertEquals(0, before.storage.creates)
        val onCreate = Fixture()
        onCreate.storage.createEffect = { onCreate.live = false }
        rejected(onCreate.stage.stage())
        assertEquals(0, onCreate.storage.owned.writerOpens)
        assertEquals(1, onCreate.storage.owned.discarded)
        for (phase in 0..4) {
            val f = Fixture()
            val revoke = { f.live = false }
            f.storage.configure = {
                when (phase) {
                    0 -> it.writeEffect = revoke
                    1 -> it.writerCloseEffect = revoke
                    2 -> it.sealEffect = revoke
                    3 -> it.readEffect = revoke
                    4 -> it.readCloseEffect = revoke
                    else -> error("unexpected phase")
                }
            }
            rejected(f.stage.stage())
            assertEquals(1, f.storage.owned.discarded)
        }
    }

    @Test fun changedReadbackOrDetachedOwnerAfterReceiptInvalidatesAndCleansExactlyOnce() {
        val changed = Fixture()
        val r = ready(changed.stage.stage())
        changed.storage.owned.transform = { it.copyOf(1) }
        rejected(changed.stage.recheck(r))
        assertEquals(1, changed.storage.owned.discarded)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, changed.stage.recheck(r))
        val detached = Fixture()
        val r2 = ready(detached.stage.stage())
        detached.live = false
        rejected(detached.stage.recheck(r2))
        assertEquals(1, detached.storage.owned.reads)
        assertEquals(1, detached.storage.owned.discarded)
    }

    @Test fun foreignTokenAndUncertainCreationNeverDeleteUnownedObjects() {
        val foreign = Fixture()
        foreign.storage.foreign = true
        rejected(foreign.stage.stage(), false)
        assertEquals(0, foreign.storage.owned.discarded)
        assertEquals(0, foreign.storage.owned.writerOpens)
        val replaced = Fixture()
        replaced.storage.configure = { lease -> lease.writerCloseEffect = { lease.token = Any() } }
        rejected(replaced.stage.stage(), false)
        assertEquals(0, replaced.storage.owned.discarded)
        assertEquals(0, replaced.storage.owned.seals)
        val uncertain = Fixture()
        uncertain.storage.createFailure = IOException()
        rejected(uncertain.stage.stage(), false)
        assertEquals(1, uncertain.storage.creates)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, uncertain.stage.stage())
    }

    @Test fun cleanupUnverifiedAndReentrantCallbacksCannotRetryOrChangeReceipt() {
        val f = Fixture()
        f.storage.configure = { lease ->
            lease.cleanupOk = false
            lease.writerCloseEffect = {
                assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.stage())
            }
        }
        val r = ready(f.stage.stage())
        assertEquals(OriginalPrivateFileStage.Result.Discarded(false), f.stage.discard(r))
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.discard(r))
        assertEquals(1, f.storage.owned.discarded)
    }

    @Test fun invalidReadCountAndOrdinaryCleanupFailureAreBoundedAndUnverified() {
        for (invalid in listOf(0, -2, Int.MAX_VALUE)) {
            val f = Fixture()
            f.storage.configure = { it.invalidReadCount = invalid }
            rejected(f.stage.stage())
            assertEquals(1, f.storage.owned.readCloses)
            assertEquals(1, f.storage.owned.discarded)
        }
        val uncertain = Fixture()
        uncertain.storage.configure = { it.sealOk = false; it.cleanupFailure = IOException() }
        rejected(uncertain.stage.stage(), false)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, uncertain.stage.stage())
        assertEquals(1, uncertain.storage.owned.discarded)
    }

    @Test fun ownerCallbacksCannotDriftTokenBeforeWriterSealOrReadOpen() {
        for (phase in 0..2) {
            val f = Fixture()
            f.currentEffect = {
                if (f.storage.hasLease()) {
                    val lease = f.storage.owned
                    val driftNow = when (phase) {
                        0 -> lease.writerOpens == 0
                        1 -> lease.writerCloses == 1 && lease.seals == 0
                        2 -> lease.seals == 1 && lease.reads == 0
                        else -> false
                    }
                    if (driftNow) lease.token = Any()
                }
            }
            rejected(f.stage.stage(), false)
            val lease = f.storage.owned
            assertEquals(if (phase == 0) 0 else 1, lease.writerOpens)
            assertEquals(if (phase == 2) 1 else 0, lease.seals)
            assertEquals(0, lease.reads)
            assertEquals(0, lease.discarded)
            assertEquals(if (phase == 0) 0 else 1, f.requests)
        }
    }

    @Test fun driftAfterOpenDoesNotUseResourceAndObservedAbaCannotDelete() {
        val writer = Fixture()
        writer.storage.configure = { lease ->
            val original = lease.token
            lease.writerOpenEffect = { lease.token = Any() }
            lease.writerCloseEffect = { lease.token = original }
        }
        rejected(writer.stage.stage(), false)
        assertEquals(1, writer.storage.owned.writerCloses)
        assertEquals(0, writer.storage.owned.writeCalls)
        assertEquals(0, writer.requests)
        assertEquals(0, writer.storage.owned.seals)
        assertEquals(0, writer.storage.owned.discarded)

        val reader = Fixture()
        reader.storage.configure = { lease ->
            val original = lease.token
            lease.readOpenEffect = { lease.token = Any() }
            lease.readCloseEffect = { lease.token = original }
        }
        rejected(reader.stage.stage(), false)
        assertEquals(1, reader.storage.owned.reads)
        assertEquals(1, reader.storage.owned.readCloses)
        assertEquals(0, reader.storage.owned.readCalls)
        assertEquals(0, reader.storage.owned.discarded)
    }

    @Test fun d1GuardChecksAfterAuthorizeBeforeWireReadAndBeforeSinkWrite() {
        val authorize = Fixture()
        authorize.authorizeEffect = { authorize.storage.owned.token = Any() }
        rejected(authorize.stage.stage(), false)
        assertEquals(0, authorize.requests)
        assertEquals(0, authorize.storage.owned.writeCalls)

        val openWire = Fixture()
        openWire.wireOpenEffect = { openWire.storage.owned.token = Any() }
        rejected(openWire.stage.stage(), false)
        assertEquals(1, openWire.requests)
        assertEquals(0, openWire.wireReads)
        assertEquals(1, openWire.wireCloses)
        assertEquals(0, openWire.storage.owned.writeCalls)

        val readWire = Fixture()
        readWire.wireReadEffect = { readWire.storage.owned.token = Any() }
        rejected(readWire.stage.stage(), false)
        assertEquals(1, readWire.wireReads)
        assertEquals(0, readWire.storage.owned.writeCalls)

        val beforeSink = Fixture()
        var afterReadChecks = 0
        beforeSink.currentEffect = {
            // D1's post-read owner check is first; the guarded sink must
            // independently recheck after it, immediately before the write.
            if (beforeSink.wireReads == 1 && ++afterReadChecks == 2) {
                beforeSink.storage.owned.token = Any()
            }
        }
        rejected(beforeSink.stage.stage(), false)
        assertEquals(1, beforeSink.wireReads)
        assertEquals(0, beforeSink.storage.owned.writeCalls)

        for (f in listOf(authorize, openWire, readWire, beforeSink)) {
            assertEquals(0, f.storage.owned.seals)
            assertEquals(0, f.storage.owned.discarded)
        }
    }

    @Test fun recheckIdentityDriftCannotReadOrDeleteAndTokenFailureIsSticky() {
        val f = Fixture()
        val r = ready(f.stage.stage())
        f.currentEffect = { f.storage.owned.token = Any() }
        rejected(f.stage.recheck(r), false)
        assertEquals(1, f.storage.owned.reads)
        assertEquals(0, f.storage.owned.discarded)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, f.stage.discard(r))

        val throwing = Fixture()
        throwing.storage.configure = { lease ->
            val original = lease.token
            lease.writeEffect = { lease.token = Any(); throw IOException() }
            lease.writerCloseEffect = { lease.token = original }
        }
        rejected(throwing.stage.stage(), false)
        assertEquals(1, throwing.storage.owned.writeCalls)
        assertEquals(1, throwing.storage.owned.writerCloses)
        assertEquals(0, throwing.storage.owned.seals)
        assertEquals(0, throwing.storage.owned.discarded)
    }

    @Test fun successfulEffectsCannotHideDriftWithNextOwnerCallbackRestoringToken() {
        // Each effect returns normally after swapping the token. A subsequent
        // owner callback would restore it, so check immediately before that call.
        for (phase in 0..8) {
            val f = Fixture()
            var restores = 0
            f.storage.configure = { lease ->
                val original = lease.token
                val drift = { lease.token = Any() }
                f.currentEffect = {
                    if (lease.token !== original) {
                        restores++
                        lease.token = original
                    }
                }
                when (phase) {
                    0 -> lease.writerOpenEffect = drift
                    1 -> f.authorizeEffect = drift
                    2 -> f.wireOpenEffect = drift
                    3 -> f.wireReadEffect = drift
                    4 -> lease.writeEffect = drift
                    5 -> lease.writerCloseEffect = drift
                    6 -> lease.sealEffect = drift
                    7 -> lease.readOpenEffect = drift
                    8 -> lease.readEffect = drift
                    else -> error("unexpected phase")
                }
            }
            rejected(f.stage.stage(), false)
            val lease = f.storage.owned
            assertEquals("owner callback would have hidden identity drift: phase $phase", 0, restores)
            assertEquals(1, lease.writerCloses)
            assertEquals(if (phase >= 2) 1 else 0, f.requests)
            assertEquals(when { phase < 3 -> 0; phase < 5 -> 1; else -> 2 }, f.wireReads)
            assertEquals(if (phase >= 4) 1 else 0, lease.writeCalls)
            assertEquals(if (phase >= 6) 1 else 0, lease.seals)
            assertEquals(if (phase >= 7) 1 else 0, lease.reads)
            assertEquals(if (phase >= 8) 1 else 0, lease.readCalls)
            assertEquals(if (phase >= 7) 1 else 0, lease.readCloses)
            assertEquals(0, lease.discarded)
        }
        val readClose = Fixture()
        var readCloseRestores = 0
        readClose.storage.configure = { lease ->
            val original = lease.token
            readClose.currentEffect = {
                if (lease.token !== original) {
                    readCloseRestores++
                    lease.token = original
                }
            }
            lease.readCloseEffect = { lease.token = Any() }
        }
        rejected(readClose.stage.stage(), false)
        assertEquals(0, readCloseRestores)
        assertEquals(1, readClose.storage.owned.readCloses)
        assertEquals(0, readClose.storage.owned.discarded)
    }

    @Test fun cleanupSuccessWithDriftIsUnverifiedAndCloseErrorKeepsPriority() {
        val cleanup = Fixture()
        val receipt = ready(cleanup.stage.stage())
        cleanup.storage.owned.cleanupEffect = { cleanup.storage.owned.token = Any() }
        assertEquals(OriginalPrivateFileStage.Result.Discarded(false), cleanup.stage.discard(receipt))
        assertEquals(1, cleanup.storage.owned.discarded)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted, cleanup.stage.discard(receipt))
        val f = Fixture()
        val cancel = CancellationException("fixture")
        f.storage.configure = { lease ->
            lease.writerCloseEffect = { lease.token = Any() }
            lease.closeFailure = cancel
        }
        try { f.stage.stage(); fail("close cancellation swallowed") }
        catch (e: CancellationException) { assertSame(cancel, e) }
        assertEquals(1, f.storage.owned.writerCloses)
        assertEquals(0, f.storage.owned.seals)
        assertEquals(0, f.storage.owned.discarded)

        // D1 may return null after an ordinary response-close failure. The
        // writer close must not hide that drift before the stage observes it.
        val wire = Fixture()
        wire.storage.configure = { lease ->
            val original = lease.token
            wire.wireCloseEffect = { lease.token = Any(); throw IOException() }
            lease.writerCloseEffect = { lease.token = original }
        }
        rejected(wire.stage.stage(), false)
        assertEquals(1, wire.wireCloses)
        assertEquals(1, wire.storage.owned.writerCloses)
        assertEquals(0, wire.storage.owned.seals)
        assertEquals(0, wire.storage.owned.discarded)
    }

    @Test fun cancellationAndFatalCleanupOrCloseTakePrecedenceOverOrdinaryFailure() {
        val cancel = CancellationException("fixture")
        val close = Fixture()
        close.storage.configure = { it.writeFailure = IOException(); it.closeFailure = cancel }
        try { close.stage.stage(); fail("cancellation swallowed") }
        catch (e: CancellationException) { assertSame(cancel, e) }
        assertEquals(1, close.storage.owned.discarded)
        val fatal = AssertionError("fixture")
        val read = Fixture()
        read.storage.configure = { it.readFailure = IOException(); it.readCloseFailure = fatal }
        try { read.stage.stage(); fail("fatal swallowed") }
        catch (e: AssertionError) { assertSame(fatal, e) }
        assertEquals(1, read.storage.owned.discarded)
        val cleanup = Fixture()
        cleanup.storage.configure = { it.sealOk = false; it.cleanupFailure = cancel }
        try { cleanup.stage.stage(); fail("cleanup cancellation swallowed") }
        catch (e: CancellationException) { assertSame(cancel, e) }
        assertEquals(1, cleanup.storage.owned.discarded)
    }

    @Test fun installerCopyUsesExactReceiptAndRehashesOwnedSourceWithoutNewNetwork() {
        val f = Fixture()
        val receipt = ready(f.stage.stage())
        val forged = OriginalPrivateFileStage.Receipt(receipt.selection, receipt.fileToken, receipt.bytes,receipt.sha256)
        val out = ByteArrayOutputStream()
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted,f.stage.copyVerifiedBytes(forged,out))
        assertEquals(0,out.size())
        assertSame(receipt,ready(f.stage.copyVerifiedBytes(receipt,out)))
        assertArrayEquals(bytes,out.toByteArray())
        assertEquals(1,f.requests)
        assertEquals(2,f.storage.owned.readCloses)
        assertFalse(f.stage.cleanupUnconfirmed)
        assertEquals(OriginalPrivateFileStage.Result.Discarded(true),f.stage.discard(receipt))
        assertFalse(f.stage.cleanupUnconfirmed)
    }

    @Test fun installerCopyRevocationAndCloseUncertaintyNeverPublishReady() {
        val detached=Fixture()
        val receipt=ready(detached.stage.stage())
        val partial=object:ByteArrayOutputStream() {
            override fun write(b:ByteArray,off:Int,len:Int) {
                super.write(b,off,len)
                detached.live=false
            }
        }
        rejected(detached.stage.copyVerifiedBytes(receipt,partial))
        assertEquals(1,detached.storage.owned.discarded)
        assertFalse(detached.stage.cleanupUnconfirmed) // observed ordinary clean refusal
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted,detached.stage.copyVerifiedBytes(receipt,partial))

        val failed=Fixture()
        val exact=ready(failed.stage.stage())
        failed.storage.owned.readCloseFailure=IOException("synthetic close uncertainty")
        // Legacy Result cleanupVerified is the discard observation; even if
        // a fake reports successful discard, prior close uncertainty is sticky.
        assertTrue(failed.stage.copyVerifiedBytes(exact,ByteArrayOutputStream()) is OriginalPrivateFileStage.Result.Rejected)
        assertTrue(failed.stage.cleanupUnconfirmed)
        assertEquals(1,failed.storage.owned.discarded)
        val unknown=Fixture().also { it.storage.createFailure=IOException("unknown creation") }
        rejected(unknown.stage.stage(),false)
        assertTrue(unknown.stage.cleanupUnconfirmed)
    }

    @Test fun revocationDuringRecheckRetiresExactReceiptOnceWithoutFalseQuarantine() {
        val f=Fixture()
        val result=ready(f.stage.stage())
        val lease=f.storage.owned
        val forged=OriginalPrivateFileStage.Receipt(result.selection,result.fileToken,result.bytes,result.sha256)
        // Native verifier's pre/post closed readback can observe a revoke
        // and consume the exact receipt before the outer composite returns null.
        lease.readEffect={f.live=false}
        rejected(f.stage.recheck(result))
        assertEquals(1,lease.discarded)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted,f.stage.discard(result))
        assertFalse(f.stage.finishRetirement(forged))
        assertTrue(f.stage.finishRetirement(result))
        assertFalse(f.stage.finishRetirement(result))
        assertEquals(1,lease.discarded)
        assertFalse(f.stage.cleanupUnconfirmed)
    }

    @Test fun ordinarySignatureRejectionAfterGoodRecheckFinishesKnownExactReceipt() {
        val f=Fixture()
        val result=ready(f.stage.stage())
        assertSame(result,ready(f.stage.recheck(result)))
        // Exercise actual C1 policy with a synthetic signed but foreign
        // archive identity after successful bounded byte recheck. This is
        // not a real APK/PM observation. The outer worker still owns cleanup.
        val installed=OriginalInstallTrust.Identity(OriginalUpdateTrust.PACKAGE,"1.4.4",10L,
            listOf(OriginalUpdateTrust.SIGNER),false)
        val foreign=OriginalInstallTrust.Identity(OriginalUpdateTrust.PACKAGE,"1.4.5",11L,
            listOf("34".repeat(32)),false)
        assertNull(OriginalInstallTrust.check(candidate,installed,
            OriginalInstallTrust.ArchiveObservation(result.bytes,result.sha256,foreign,true)))
        assertTrue(f.stage.finishRetirement(result))
        assertFalse(f.stage.finishRetirement(result))
        assertEquals(1,f.storage.owned.discarded)
        assertFalse(f.stage.cleanupUnconfirmed)
    }

    @Test fun unknownRetirementNeverBecomesVerifiedByNotAdmittedOrMatchingToken() {
        val f=Fixture()
        val result=ready(f.stage.stage())
        f.storage.owned.cleanupOk=false
        f.live=false
        rejected(f.stage.recheck(result),false)
        assertTrue(f.stage.cleanupUnconfirmed)
        assertEquals(OriginalPrivateFileStage.Result.NotAdmitted,f.stage.discard(result))
        assertFalse(f.stage.finishRetirement(result))
        assertFalse(f.stage.finishRetirement(OriginalPrivateFileStage.Receipt(
            result.selection,result.fileToken,result.bytes,result.sha256)))
        assertEquals(1,f.storage.owned.discarded)
        assertTrue(f.stage.cleanupUnconfirmed)
    }

    @Test fun exactTypedRetirementWitnessIsReferenceBoundAndOneShot() {
        val f=Fixture()
        val receipt=ready(f.stage.stage())
        val forged=OriginalPrivateFileStage.Receipt(receipt.selection,receipt.fileToken,receipt.bytes,receipt.sha256)
        assertNull(f.stage.finishRetirementWitness(forged))
        val witness=f.stage.finishRetirementWitness(receipt)?:error("missing exact retirement")
        assertSame(receipt,witness.source)
        assertNull(f.stage.finishRetirementWitness(receipt))
        assertFalse(f.stage.finishRetirement(receipt))
        assertEquals(1,f.storage.owned.discarded)
        assertFalse(f.stage.cleanupUnconfirmed)
    }
}
