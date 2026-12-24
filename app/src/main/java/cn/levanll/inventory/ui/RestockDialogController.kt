package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RestockObservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Priority among inventory modals, independent of filtering and Restock's read result. */
internal enum class InventoryModalPriority { COUNT, ZERO_DELETE, USED_DELETE, EXPIRED, NONE }

internal fun inventoryModalPriority(
    countOpen: Boolean, zeroDelete: Boolean, usedDelete: Boolean, expired: Boolean
): InventoryModalPriority = when {
    countOpen -> InventoryModalPriority.COUNT
    zeroDelete -> InventoryModalPriority.ZERO_DELETE
    usedDelete -> InventoryModalPriority.USED_DELETE
    expired -> InventoryModalPriority.EXPIRED
    else -> InventoryModalPriority.NONE
}

internal sealed interface RestockDialogState {
    data object Closed : RestockDialogState
    class Loading(val owner: Any) : RestockDialogState
    class Terminal(val owner: Any, val result: RestockObservation) : RestockDialogState
}

/** UI-dispatcher confined, composition-owned. Only the current request may publish. */
internal class RestockDialogController(
    private val scope: CoroutineScope,
    private val read: suspend () -> RestockObservation,
    private val canContinue: () -> Boolean
) {
    private val _state = MutableStateFlow<RestockDialogState>(RestockDialogState.Closed)
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var disposed = false

    fun isClosed(): Boolean = _state.value === RestockDialogState.Closed

    fun open() {
        if (disposed || !scope.isActive || !isClosed()) return
        if (!canContinue() || disposed || !scope.isActive || !isClosed()) return
        begin(Any())
    }

    fun refresh(expected: RestockDialogState.Terminal) {
        if (disposed || !scope.isActive || _state.value !== expected) return
        if (!canContinue()) {
            if (_state.value === expected) preempt()
            return
        }
        if (disposed || !scope.isActive || _state.value !== expected) return
        begin(expected.owner)
    }

    /** A delayed Close for the same open dialog is valid across its read phases. */
    fun close(owner: Any) {
        val currentOwner = when (val current = _state.value) {
            RestockDialogState.Closed -> return
            is RestockDialogState.Loading -> current.owner
            is RestockDialogState.Terminal -> current.owner
        }
        if (currentOwner === owner) preempt()
    }

    /** Higher-priority existing stock/expiry decision wins; never clear that decision. */
    fun preempt() {
        // StateFlow publication/cancellation can synchronously reenter UI callbacks.
        // Detach only the old Job first; a new owner may attach after Closed.
        val previous = job
        job = null
        _state.value = RestockDialogState.Closed
        previous?.cancel()
    }

    fun dispose() {
        disposed = true
        preempt()
    }

    private fun begin(owner: Any) {
        val loading = RestockDialogState.Loading(owner)
        // Invalidate the previous request/rows before cancelling any old Job.
        val previous = job
        job = null
        _state.value = loading
        previous?.cancel()
        if (!ownsAllowedRequest(loading)) return
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = read()
                currentCoroutineContext().ensureActive()
                publishIfCurrent(loading, result)
            } catch (e: CancellationException) {
                // A local operation can throw CE while both originating jobs
                // remain active. Only that owned request gets a retryable state.
                if (currentCoroutineContext().isActive) {
                    publishIfCurrent(loading, RestockObservation.ReadFailed)
                }
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                publishIfCurrent(loading, RestockObservation.ReadFailed)
            }
        }
        // Creating a child or evaluating the current modal gate can reenter.
        // Never attach a stale unstarted Job over a newer request's Job.
        if (!ownsAllowedRequest(loading)) {
            next.cancel()
            return
        }
        job = next
        next.start() // no state/job assignment after a potentially reentrant start
    }

    private fun ownsAllowedRequest(loading: RestockDialogState.Loading): Boolean {
        if (disposed || !scope.isActive || _state.value !== loading) return false
        if (!canContinue()) {
            if (_state.value === loading) preempt()
            return false
        }
        return !disposed && scope.isActive && _state.value === loading
    }

    private fun publishIfCurrent(loading: RestockDialogState.Loading, result: RestockObservation) {
        if (!ownsAllowedRequest(loading)) return
        _state.value = RestockDialogState.Terminal(loading.owner, result)
    }
}

/** Exact nonnegative cents from RestockReader; no Double, locale grouping or rounding. */
internal fun fmtRestockCents(cents: Long): String {
    require(cents >= 0L)
    val remainder = cents % 100L
    val suffix = when {
        remainder == 0L -> ""
        remainder % 10L == 0L -> "." + (remainder / 10L)
        else -> "." + remainder.toString().padStart(2, '0')
    }
    return (cents / 100L).toString() + suffix
}
