package cn.levanll.inventory.domain.recovery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/**
 * Destination selected explicitly by the caller. Open operations must return
 * fresh handles; closing output must precede opening input. No automatic
 * retry, deletion, path or permission persistence is allowed here.
 */
internal interface RecoveryDocumentTarget {
    fun openForWrite(): OutputStream?
    fun openForReadback(): InputStream?
}

/** The receipt describes only the bytes observed now, not provider durability or restore safety. */
internal sealed interface RecoveryDocumentWriteResult {
    /** No destination handle was requested. A picker-created placeholder may still exist. */
    data object CaptureUnavailable : RecoveryDocumentWriteResult

    /** Opening/writing/closing/readback failed; the selected document may be partial or changed. */
    data object DestinationUnverified : RecoveryDocumentWriteResult

    data class Verified(
        val byteCount: Int,
        val sha256: String,
        val preflight: RecoveryPreflightReport
    ) : RecoveryDocumentWriteResult
}

/**
 * One caller-triggered logical document export. The capture must supply a
 * newly owned byte array; the target must be an explicitly selected document.
 * Capture/strict decode complete before any output handle is requested.
 *
 * Valid but quarantined content is kept verbatim: preflight findings describe
 * potential restore blockers, not permission to normalize, omit or modify
 * data. Malformed/oversized content is rejected before writing. No raw value or
 * provider exception is included in the result. The supplied target is opened
 * at most once for output and once for verification, and no bytes are retained
 * by this operation after return. Provider methods receive bounded scratch\n * arrays only, never the owned capture. A provider can misrepresent readback;\n * this is an observation, not authentication or durable storage proof. Local\n * buffer clearing is not secure erasure.
 * Cancellation propagates; if it occurred after the destination was requested,
 * the caller must treat the document as unverified. Blocking provider calls
 * are not guaranteed to stop promptly on cancellation.
 */
internal suspend fun writeRecoveryDocument(
    capture: suspend () -> ByteArray,
    target: RecoveryDocumentTarget
): RecoveryDocumentWriteResult {
    currentCoroutineContext().ensureActive()
    var destinationRequested = false
    return try {
        val owned = capture()
        try {
            currentCoroutineContext().ensureActive()
            val preflight = withContext(Dispatchers.Default) {
                // The strict reader validates the complete bounded envelope,
                // canonical payload digest and relational structure.
                currentCoroutineContext().ensureActive()
                RecoveryPreflightV1.inspect(owned).also {
                    currentCoroutineContext().ensureActive()
                }
            }
            val hash = withContext(Dispatchers.Default) {
                currentCoroutineContext().ensureActive()
                RecoveryWire.sha256(owned).also { currentCoroutineContext().ensureActive() }
            }
            withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                // Set before invoking the provider: even open/truncate failure
                // could have modified the already selected file.
                destinationRequested = true
                val output = target.openForWrite() ?: throw IllegalStateException("recovery_target")
                output.use {
                    // Never expose the validated capture to provider-owned
                    // stream methods. Each write is a bounded scratch copy;
                    // even a stream mutating its argument cannot alter the
                    // bytes whose digest and exact readback are checked.
                    val scratch = ByteArray(minOf(CHUNK, owned.size))
                    try {
                        var offset = 0
                        while (offset < owned.size) {
                            currentCoroutineContext().ensureActive()
                            val count = minOf(scratch.size, owned.size - offset)
                            owned.copyInto(scratch, 0, offset, offset + count)
                            try {
                                it.write(scratch, 0, count)
                            } finally {
                                scratch.fill(0)
                            }
                            offset += count
                        }
                        currentCoroutineContext().ensureActive()
                        it.flush()
                    } finally {
                        scratch.fill(0)
                    }
                }
                currentCoroutineContext().ensureActive()
                val input = target.openForReadback() ?: throw IllegalStateException("recovery_target")
                input.use { verifyExactReadback(it, owned) }
                currentCoroutineContext().ensureActive()
                RecoveryDocumentWriteResult.Verified(owned.size, hash, preflight)
            }
        } finally {
            owned.fill(0)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        if (destinationRequested) RecoveryDocumentWriteResult.DestinationUnverified
        else RecoveryDocumentWriteResult.CaptureUnavailable
    }
}

private const val CHUNK = 64 * 1024

/** Read at most expected length + one byte. Reject stalls, truncation, trailing data and mismatch. */
private suspend fun verifyExactReadback(input: InputStream, expected: ByteArray) {
    val chunk = ByteArray(minOf(CHUNK, expected.size))
    try {
        var offset = 0
        while (offset < expected.size) {
            currentCoroutineContext().ensureActive()
            val requested = minOf(chunk.size, expected.size - offset)
            val actual = input.read(chunk, 0, requested)
            check(actual in 1..requested) { "recovery_readback_length" }
            for (i in 0 until actual) {
                check(chunk[i] == expected[offset + i]) { "recovery_readback_mismatch" }
            }
            offset += actual
        }
        currentCoroutineContext().ensureActive()
        check(input.read() == -1) { "recovery_readback_extra" }
    } finally {
        chunk.fill(0)
    }
}
