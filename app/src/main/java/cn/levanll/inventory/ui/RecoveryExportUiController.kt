package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.recovery.RecoveryDocumentWriteResult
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

internal interface RecoveryPickerHandle {
    fun launch()
    fun retire()
}

internal fun interface RecoveryPicker<D : Any> {
    fun register(result: (D?) -> Unit): RecoveryPickerHandle
}

internal enum class RecoveryExportStatus {
    CANCELLED, PICKER_FAILED, SELECTION_UNAVAILABLE, CAPTURE_UNAVAILABLE, UNVERIFIED, VERIFIED
}

/** No raw document, selected location, hash, or provider exception in observable UI state. */
internal sealed interface RecoveryExportUiState {
    class Closed : RecoveryExportUiState
    class Disclosure : RecoveryExportUiState
    class Picking : RecoveryExportUiState
    class WaitingResume : RecoveryExportUiState
    class ConfirmSelection : RecoveryExportUiState
    class Writing : RecoveryExportUiState
    class Terminal(
        val status: RecoveryExportStatus,
        val bytes: Int? = null,
        val hasBlockers: Boolean = false
    ) : RecoveryExportUiState
}

/** Main-confined, composition owned. All picker and job callbacks belong to an exact request. */
internal class RecoveryExportUiController<D : Any, T : Any>(
    private val scope: CoroutineScope,
    private val picker: RecoveryPicker<D>,
    private val prepare: (D) -> T?,
    private val write: suspend (T) -> RecoveryDocumentWriteResult,
    private val routeAllowed: () -> Boolean,
    private val resumed: () -> Boolean,
    private val ioAvailable: () -> Boolean
) {
    private class Returned<D : Any>(val value: D?)
    private class Attempt<D : Any>(val ui: RecoveryExportUiState.Picking) {
        var handle: RecoveryPickerHandle? = null
        var issued = false
        var launchReturned = false
        var result: Returned<D>? = null
    }
    private class Selection<D : Any>(val ui: RecoveryExportUiState, val value: D)

    private val _state = MutableStateFlow<RecoveryExportUiState>(RecoveryExportUiState.Closed())
    val state = _state.asStateFlow()
    private var attempt: Attempt<D>? = null
    private var selection: Selection<D>? = null
    private var job: Job? = null
    private var disposed = false

    private fun owns(expected: RecoveryExportUiState): Boolean =
        !disposed && scope.isActive && _state.value === expected

    private fun allowed(expected: RecoveryExportUiState, foreground: Boolean, freeIo: Boolean): Boolean {
        return owns(expected) && routeAllowed() && (!foreground || resumed()) &&
            (!freeIo || ioAvailable()) && owns(expected)
    }

    fun open(expected: RecoveryExportUiState, reviewIdle: () -> Boolean) {
        if (expected !is RecoveryExportUiState.Closed || !allowed(expected, true, true) ||
            !reviewIdle() || !allowed(expected, true, true)) return
        val disclosure = RecoveryExportUiState.Disclosure()
        _state.value = disclosure
        if (owns(disclosure)) reconcile()
    }

    fun choose(expected: RecoveryExportUiState) {
        if (expected !is RecoveryExportUiState.Disclosure || !allowed(expected, true, true)) return
        val a = Attempt<D>(RecoveryExportUiState.Picking())
        attempt = a
        _state.value = a.ui
        if (!allowed(a.ui, true, true) || attempt !== a) {
            stopIfCurrent(a.ui, RecoveryExportStatus.CANCELLED)
            return
        }
        val handle = try {
            picker.register { accept(a, it) }
        } catch (_: Exception) {
            stopIfCurrent(a.ui, RecoveryExportStatus.PICKER_FAILED)
            return
        }
        if (!allowed(a.ui, true, true) || attempt !== a) {
            handle.retire()
            stopIfCurrent(a.ui, RecoveryExportStatus.CANCELLED)
            return
        }
        a.handle = handle
        a.issued = true
        try {
            handle.launch()
        } catch (_: Exception) {
            stopIfCurrent(a.ui, RecoveryExportStatus.PICKER_FAILED)
            return
        }
        // Synchronous callback may already have buffered a result, but never
        // dispatch it until the exact launch has returned without failure.
        if (attempt !== a || !owns(a.ui)) return
        a.launchReturned = true
        drain(a)
    }

    private fun accept(a: Attempt<D>, value: D?) {
        if (attempt !== a || !a.issued || !owns(a.ui) || a.result != null) return
        if (!allowed(a.ui, false, false)) {
            stopIfCurrent(a.ui, RecoveryExportStatus.CANCELLED)
            return
        }
        if (attempt !== a || !owns(a.ui) || a.result != null) return
        a.result = Returned(value)
        if (a.launchReturned) drain(a)
    }

    private fun drain(a: Attempt<D>) {
        if (attempt !== a || !a.launchReturned || !owns(a.ui)) return
        val returned = a.result ?: return
        if (!allowed(a.ui, false, false)) {
            stopIfCurrent(a.ui, RecoveryExportStatus.CANCELLED)
            return
        }
        if (attempt !== a || !owns(a.ui)) return
        val value = returned.value
        if (value == null) {
            stopIfCurrent(a.ui, RecoveryExportStatus.CANCELLED)
            return
        }
        // Detach exact pending callback before publishing next state.
        attempt = null
        a.result = null
        val handle = a.handle
        a.handle = null
        val next = Selection(RecoveryExportUiState.WaitingResume(), value)
        selection = next
        _state.value = next.ui
        handle?.retire()
        if (selection === next && owns(next.ui)) reconcile()
    }

    /** Call for lifecycle and current business-state observations, including before UI callbacks. */
    fun reconcile(observedRouteAllowed: Boolean = true, observedIoAvailable: Boolean = true) {
        val current = _state.value
        if (!owns(current) || current is RecoveryExportUiState.Closed) return
        if (!observedRouteAllowed || !allowed(current, false, false)) {
            when (current) {
                is RecoveryExportUiState.Writing -> stopIfCurrent(current, RecoveryExportStatus.UNVERIFIED)
                is RecoveryExportUiState.Terminal -> Unit
                else -> stopIfCurrent(current, RecoveryExportStatus.CANCELLED)
            }
            return
        }
        // An observed competing lease invalidates pending confirmation even
        // if StateFlow.value is already free again. Writing owns its own VM
        // lease; never preempt it because of this same busy observation.
        if (!observedIoAvailable && (current is RecoveryExportUiState.WaitingResume ||
                current is RecoveryExportUiState.ConfirmSelection)) {
            stopIfCurrent(current, RecoveryExportStatus.CAPTURE_UNAVAILABLE)
            return
        }
        when (current) {
            is RecoveryExportUiState.Picking -> Unit // intentional picker pause is not revocation
            is RecoveryExportUiState.WaitingResume -> {
                if (allowed(current, true, true)) {
                    val chosen = selection
                    if (chosen != null && chosen.ui === current) {
                        val confirmation = RecoveryExportUiState.ConfirmSelection()
                        val pending = Selection(confirmation, chosen.value)
                        selection = pending
                        _state.value = confirmation
                        // Callback/resume never starts capture, adapter or write.
                        // Even a synchronous observer can revoke the exact owner.
                        if (selection === pending && owns(confirmation)) reconcile()
                    }
                } else if (resumed() && !ioAvailable()) {
                    stopIfCurrent(current, RecoveryExportStatus.CAPTURE_UNAVAILABLE)
                }
            }
            is RecoveryExportUiState.ConfirmSelection -> {
                // Only the expected picker pause is allowed. After the
                // confirmation is present, foreground loss invalidates it.
                if (!allowed(current, true, false))
                    stopIfCurrent(current, RecoveryExportStatus.CANCELLED)
                else if (!ioAvailable())
                    stopIfCurrent(current, RecoveryExportStatus.CAPTURE_UNAVAILABLE)
            }
            is RecoveryExportUiState.Writing -> if (!allowed(current, true, false))
                stopIfCurrent(current, RecoveryExportStatus.UNVERIFIED)
            is RecoveryExportUiState.Disclosure -> if (!allowed(current, true, false))
                stopIfCurrent(current, RecoveryExportStatus.CANCELLED)
            else -> Unit
        }
    }

    /** Only a fresh explicit UI action on this exact current selection can write. */
    fun confirm(expected: RecoveryExportUiState) {
        if (expected !is RecoveryExportUiState.ConfirmSelection || !owns(expected)) return
        val chosen = selection
        if (chosen == null || chosen.ui !== expected || !allowed(expected, true, true)) {
            if (owns(expected)) reconcile()
            return
        }
        beginWrite(chosen)
    }

    private fun beginWrite(chosen: Selection<D>) {
        if (chosen.ui !is RecoveryExportUiState.ConfirmSelection ||
            selection !== chosen || !allowed(chosen.ui, true, true)) return
        selection = null // one-use URI before invoking any adapter or worker
        val writing = RecoveryExportUiState.Writing()
        _state.value = writing
        if (!allowed(writing, true, true)) {
            stopIfCurrent(writing, RecoveryExportStatus.UNVERIFIED)
            return
        }
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                currentCoroutineContext().ensureActive()
                if (!allowed(writing, true, true)) {
                    stopIfCurrent(writing, RecoveryExportStatus.UNVERIFIED)
                    return@launch
                }
                val target = prepare(chosen.value)
                if (!allowed(writing, true, true)) {
                    stopIfCurrent(writing, RecoveryExportStatus.UNVERIFIED)
                    return@launch
                }
                if (target == null) {
                    complete(writing, RecoveryExportUiState.Terminal(RecoveryExportStatus.SELECTION_UNAVAILABLE))
                    return@launch
                }
                val result = write(target)
                currentCoroutineContext().ensureActive()
                val terminal = when (result) {
                    RecoveryDocumentWriteResult.CaptureUnavailable ->
                        RecoveryExportUiState.Terminal(RecoveryExportStatus.CAPTURE_UNAVAILABLE)
                    RecoveryDocumentWriteResult.DestinationUnverified ->
                        RecoveryExportUiState.Terminal(RecoveryExportStatus.UNVERIFIED)
                    is RecoveryDocumentWriteResult.Verified ->
                        RecoveryExportUiState.Terminal(RecoveryExportStatus.VERIFIED, result.byteCount,
                            result.preflight.blockers.isNotEmpty())
                }
                complete(writing, terminal)
            } catch (e: CancellationException) {
                if (currentCoroutineContext().isActive) stopIfCurrent(writing, RecoveryExportStatus.UNVERIFIED)
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                complete(writing, RecoveryExportUiState.Terminal(RecoveryExportStatus.UNVERIFIED))
            }
        }
        if (!allowed(writing, true, true)) {
            next.cancel()
            stopIfCurrent(writing, RecoveryExportStatus.UNVERIFIED)
            return
        }
        job = next
        next.start()
    }

    private fun complete(expected: RecoveryExportUiState.Writing, terminal: RecoveryExportUiState.Terminal) {
        if (!owns(expected)) return
        if (!allowed(expected, true, false)) {
            stopIfCurrent(expected, RecoveryExportStatus.UNVERIFIED)
            return
        }
        if (!owns(expected)) return
        job = null
        _state.value = terminal
    }

    /** Retry never reuses a selection; terminal close returns to review. */
    fun close(expected: RecoveryExportUiState) {
        if (!owns(expected)) return
        if (expected is RecoveryExportUiState.Writing) stopIfCurrent(expected, RecoveryExportStatus.UNVERIFIED)
        else replace(expected, RecoveryExportUiState.Closed())
    }

    private fun stopIfCurrent(expected: RecoveryExportUiState, status: RecoveryExportStatus) =
        replace(expected, RecoveryExportUiState.Terminal(status))

    private fun replace(expected: RecoveryExportUiState, replacement: RecoveryExportUiState) {
        if (!owns(expected)) return
        val old = attempt
        attempt = null
        val handle = old?.handle
        old?.handle = null
        old?.result = null
        selection = null
        val previous = job
        job = null
        _state.value = replacement
        handle?.retire()
        previous?.cancel()
    }

    fun dispose() {
        disposed = true
        val old = attempt
        attempt = null
        val handle = old?.handle
        old?.handle = null
        old?.result = null
        selection = null
        val previous = job
        job = null
        _state.value = RecoveryExportUiState.Closed()
        handle?.retire()
        previous?.cancel()
    }
}
