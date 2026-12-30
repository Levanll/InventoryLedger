package cn.levanll.inventory.domain.recovery

import cn.levanll.inventory.data.db.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Count-only observations against the bounded recovery contract, not restore authorization. */
internal sealed interface RecoveryLocalObservation {
    data class Ready(val report: RecoveryPreflightReport) : RecoveryLocalObservation
    data object Unavailable : RecoveryLocalObservation
}

/**
 * One caller-triggered review of the already-open private database. The
 * existing capture reads the complete six-table contract locally, including
 * sensitive fields as opaque values. No singleton lookup, database opening,
 * file, preference, URI dereference, network, data mutation, or UI here.
 *
 * No document, identifier, free-form error detail, or restore-safe flag leaves
 * this operation. Capture retains its existing strict size/type/transaction
 * limits; it can occupy Room's transaction lane and is not lock-free.
 */
internal class RecoveryLocalReview(private val db: AppDatabase) {
    suspend fun observe(appVersion: String): RecoveryLocalObservation =
        observeLocalRecoveryCapture { RecoveryCapture(db).capture(appVersion) }
}

/**
 * Composition seam: capture must return a newly owned buffer, not shared
 * caller bytes. Always run the strict existing decoder/preflight on that
 * complete buffer; there is no alternate inspector or partial result.
 *
 * The owned wire buffer is cleared on exit once received. Decoder/capture
 * may allocate temporary copies or Strings, and this is not a secure memory
 * erasure guarantee. CPU decoding is off Main, with cooperative cancellation
 * checks around it (not a claim of mid-decoder interruption).
 */
internal suspend fun observeLocalRecoveryCapture(
    capture: suspend () -> ByteArray
): RecoveryLocalObservation {
    currentCoroutineContext().ensureActive()
    return try {
        val owned = capture()
        try {
            currentCoroutineContext().ensureActive()
            val report = withContext(Dispatchers.Default) {
                currentCoroutineContext().ensureActive()
                val result = RecoveryPreflightV1.inspect(owned)
                currentCoroutineContext().ensureActive()
                result
            }
            currentCoroutineContext().ensureActive()
            RecoveryLocalObservation.Ready(report)
        } finally {
            owned.fill(0)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Expected capture/decoder failures are unavailable, not an empty report.
        // Do not return even that state from an already cancelled owner.
        currentCoroutineContext().ensureActive()
        RecoveryLocalObservation.Unavailable
    }
}
