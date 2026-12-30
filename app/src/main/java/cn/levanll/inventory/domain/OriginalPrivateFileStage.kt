package cn.levanll.inventory.domain

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Inactive D3 seam. The trusted PrivateStore must implement exact exclusive
 * object ownership, write close, sealing and closed-object identity/readback.
 * No actual files, paths, APK verification or installer handoff here.
 */
internal class OriginalPrivateFileStage(
    private val selection: OriginalInstallSession.Selection,
    private val owner: OriginalBoundedTransport.DownloadOwner,
    private val transport: OriginalBoundedTransport,
    private val store: PrivateStore
) {
    interface PrivateStore {
        /** No preexisting object, no path supplied by caller. Failure owns its own cleanup. */
        fun createExclusive(token: Any): Lease
    }
    interface Lease {
        /** Reference-identical token of the newly created owned object. */
        val token: Any
        /** One writer; closing must finish all buffered writes or throw. */
        fun openWriter(): OutputStream
        /** True only after writer closed and object no longer writable by the adapter. */
        fun seal(): Boolean
        /** New read-only stream of that exact sealed object, never a path lookup/substitute. */
        fun openSealedRead(): InputStream
        /** Remove only this exact owned object; false means cleanup unverified. Never retry. */
        fun discard(): Boolean
    }
    class Receipt internal constructor(
        val selection: OriginalInstallSession.Selection,
        val fileToken: Any,
        val bytes: Long,
        val sha256: String
    )
    /** Exact actual stage retirement observation; trusted native composite only. */
    class RetirementWitness internal constructor(internal val source:Receipt)
    sealed interface Result {
        data class Ready(val receipt: Receipt) : Result
        data class Rejected(val cleanupVerified: Boolean) : Result
        data class Discarded(val cleanupVerified: Boolean) : Result
        data object NotAdmitted : Result
    }

    private class Rejection : RuntimeException()
    // This gate protects only this one-shot local operation, not D2 owner state.
    // Reentrant/concurrent access is refused, never waits while calling the owner.
    private val gate = AtomicBoolean(false)
    private var attempted = false
    private var lease: Lease? = null
    private var receipt: Receipt? = null
    // Only the exact previously minted receipt, and only verified physical
    // retirement. Consumed by the owning worker's finalization once.
    private var verifiedRetirement: Receipt? = null
    private var identityUncertain = false
    private val uncertainCleanup = AtomicBoolean()
    /** Sticky even when a fatal/cancel escapes instead of a Result. */
    val cleanupUnconfirmed: Boolean get() = uncertainCleanup.get()
    private val token = Any()
    private val expected = selection.completion.candidate.descriptor

    fun stage(): Result {
        if (!gate.compareAndSet(false, true)) return Result.NotAdmitted
        try {
            if (attempted) return Result.NotAdmitted
            attempted = true
            var createAttempted = false
            try {
                requireSafe(expected.bytes in 1L..OriginalUpdateTrust.MAX_APK_BYTES &&
                    expected.sha256.matches(Regex("[0-9a-f]{64}")))
                requireCurrent()
                createAttempted = true
                val newLease = store.createExclusive(token)
                // A mismatched token is not authority to delete the returned object.
                requireSafe(exactToken(newLease))
                lease = newLease
                requireOwned(newLease)
                val evidence = closeWithPriority(newLease, observeAfterFailure(newLease) { newLease.openWriter() }) { out ->
                    requireOwned(newLease)
                    val streamed = observeAfterFailure(newLease) {
                        transport.streamSelectedApk(selection, token, guardedOwner(newLease), guardedSink(newLease, out))
                    }
                    requireSafe(exactToken(newLease))
                    streamed
                } ?: throw Rejection()
                requireOwned(newLease)
                requireSafe(evidence.selection === selection && evidence.fileToken === token &&
                    evidence.bytes == expected.bytes && evidence.sha256 == expected.sha256)
                requireOwned(newLease)
                val sealed = observeAfterFailure(newLease) { newLease.seal() }
                requireSafe(exactToken(newLease) && sealed)
                requireOwned(newLease)
                readback(newLease)
                requireOwned(newLease)
                val ready = Receipt(selection, token, evidence.bytes, evidence.sha256)
                receipt = ready
                return Result.Ready(ready)
            } catch (failure: Throwable) {
                return rejectAndDiscard(failure, !createAttempted)
            }
        } finally {
            gate.set(false)
        }
    }

    /** Fresh independent readback; not a signature check or a durable immutability proof. */
    fun recheck(expectedReceipt: Receipt): Result {
        if (!gate.compareAndSet(false, true)) return Result.NotAdmitted
        try {
            if (receipt !== expectedReceipt) return Result.NotAdmitted
            try {
                val owned = lease ?: throw Rejection()
                requireOwned(owned)
                readback(owned)
                requireOwned(owned)
                return Result.Ready(expectedReceipt)
            } catch (failure: Throwable) {
                return rejectAndDiscard(failure, false)
            }
        } finally {
            gate.set(false)
        }
    }

    /**
     * Read the exact same sealed object into a trusted installer staging sink.
     * The independent digest validates source bytes only; the sink must be
     * closed/fsynced and independently read back before any install eligibility.
     */
    fun copyVerifiedBytes(expectedReceipt: Receipt, sink: OutputStream): Result {
        if (!gate.compareAndSet(false, true)) return Result.NotAdmitted
        try {
            if (receipt !== expectedReceipt) return Result.NotAdmitted
            try {
                val owned = lease ?: throw Rejection()
                requireOwned(owned)
                readback(owned, sink)
                requireOwned(owned)
                return Result.Ready(expectedReceipt)
            } catch (failure: Throwable) {
                return rejectAndDiscard(failure, false)
            }
        } finally { gate.set(false) }
    }

    /** Cleanup allowed even after owner revoke, but only for the exact owned receipt. */
    fun discard(expectedReceipt: Receipt): Result {
        if (!gate.compareAndSet(false, true)) return Result.NotAdmitted
        try {
            if (receipt !== expectedReceipt) return Result.NotAdmitted
            return Result.Discarded(rejectAndDiscard(Rejection(), false).cleanupVerified)
        } finally {
            gate.set(false)
        }
    }

    /**
     * Finalize the exact owned receipt once. A prior recheck/copy may already
     * have removed this exact object on revocation or failure. Consume only
     * its referential verified terminal witness, never a generic NotAdmitted
     * or a token-equivalent receipt, and never repeat a physical deletion.
     */
    fun finishRetirement(expectedReceipt:Receipt):Boolean=finishRetirementWitness(expectedReceipt)!=null

    fun finishRetirementWitness(expectedReceipt: Receipt): RetirementWitness? {
        if (!gate.compareAndSet(false, true)) return null
        try {
            if (receipt === expectedReceipt) {
                rejectAndDiscard(Rejection(), false)
            }
            if (verifiedRetirement !== expectedReceipt) return null
            verifiedRetirement = null
            return if(cleanupUnconfirmed)null else RetirementWitness(expectedReceipt)
        } finally { gate.set(false) }
    }

    private fun requireSafe(ok: Boolean) { if (!ok) throw Rejection() }
    private fun requireCurrent() = requireSafe(owner.current(selection))

    // Examine identity BEFORE and AFTER every injected owner callback. The
    // callback could either swap the token or restore an already drifted token.
    // Observed uncertainty is sticky.
    private fun exactToken(owned: Lease): Boolean {
        if (identityUncertain) return false
        return try {
            (owned.token === token).also { if (!it) { identityUncertain = true; uncertainCleanup.set(true) } }
        } catch (failure: Throwable) {
            identityUncertain = true
            uncertainCleanup.set(true)
            throw failure
        }
    }
    private fun currentOwned(owned: Lease): Boolean {
        if (!exactToken(owned)) return false
        val live = observeAfterFailure(owned) { owner.current(selection) }
        val exact = exactToken(owned)
        return live && exact
    }
    private fun requireOwned(owned: Lease) = requireSafe(currentOwned(owned))
    // Observe a possible identity change before a later close can restore the
    // old token. Preserve cancellation/fatal errors from either observation.
    private inline fun <T> observeAfterFailure(owned: Lease, block: () -> T): T {
        try { return block() } catch (failure: Throwable) {
            try { exactToken(owned) } catch (observation: Throwable) {
                throw combine(failure, observation)
            }
            throw failure
        }
    }

    private fun guardedOwner(owned: Lease) = object : OriginalBoundedTransport.DownloadOwner {
        override fun current(selection: OriginalInstallSession.Selection): Boolean =
            selection === this@OriginalPrivateFileStage.selection && currentOwned(owned)
        override fun authorize(selection: OriginalInstallSession.Selection,
                               purpose: OriginalBoundedTransport.Purpose): Boolean {
            if (!current(selection)) return false
            val admitted = observeAfterFailure(owned) { owner.authorize(selection, purpose) }
            if (!exactToken(owned)) return false
            val fresh = current(selection)
            return admitted && fresh
        }
    }
    private fun guardedSink(owned: Lease, out: OutputStream) = object : OutputStream() {
        override fun write(b: Int) {
            requireOwned(owned)
            observeAfterFailure(owned) { out.write(b) }
            requireOwned(owned)
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            requireOwned(owned)
            observeAfterFailure(owned) { out.write(b, off, len) }
            requireOwned(owned)
        }
    }

    private fun readback(owned: Lease, sink: OutputStream? = null) {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        requireOwned(owned)
        closeWithPriority(owned, observeAfterFailure(owned) { owned.openSealedRead() }) { input ->
            val buffer = ByteArray(8192)
            while (true) {
                // Read at most one over-limit byte, never unbounded read/allocation.
                val limit = minOf(buffer.size.toLong(), expected.bytes - bytes + 1L).toInt()
                requireOwned(owned)
                val count = observeAfterFailure(owned) { input.read(buffer, 0, limit) }
                requireOwned(owned)
                if (count == -1) break
                requireSafe(count in 1..limit && count.toLong() <= expected.bytes - bytes)
                digest.update(buffer, 0, count)
                if (sink != null) {
                    requireOwned(owned)
                    observeAfterFailure(owned) { sink.write(buffer, 0, count) }
                    requireOwned(owned)
                }
                bytes += count
            }
        }
        requireOwned(owned)
        requireSafe(bytes == expected.bytes &&
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == expected.sha256)
    }

    private fun rejectAndDiscard(failure: Throwable, noKnownObject: Boolean): Result.Rejected {
        val old = lease
        val retired = receipt
        lease = null
        receipt = null
        var primary = failure
        var cleaned = noKnownObject
        if (old != null) {
            cleaned = false
            try {
                // Recheck exact ownership before the sole cleanup invocation.
                if (exactToken(old)) {
                    val removed = old.discard()
                    cleaned = exactToken(old) && removed
                }
            } catch (cleanup: Throwable) {
                primary = combine(primary, cleanup)
            }
        }
        if (!cleaned) uncertainCleanup.set(true)
        if (retired != null && old != null && cleaned && !cleanupUnconfirmed)
            verifiedRetirement = retired
        if (primary is CancellationException || primary is Error) throw primary
        if (primary !is Exception) throw primary
        return Result.Rejected(cleaned)
    }

    private fun priority(t: Throwable) = when (t) {
        is Error -> 3
        is CancellationException -> 2
        else -> 1
    }
    private fun combine(first: Throwable, later: Throwable): Throwable {
        if (first === later) return first
        return if (priority(later) > priority(first)) {
            later.addSuppressed(first)
            later
        } else {
            first.addSuppressed(later)
            first
        }
    }
    private inline fun <C : Closeable, T> closeWithPriority(owned: Lease, resource: C, block: (C) -> T): T {
        var primary: Throwable? = null
        try {
            return block(resource)
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                observeAfterFailure(owned) { resource.close() }
                requireSafe(exactToken(owned))
            } catch (close: Throwable) {
                uncertainCleanup.set(true)
                throw primary?.let { combine(it, close) } ?: close
            }
        }
    }
}
