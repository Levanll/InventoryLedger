package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.recovery.RecoveryLocalObservation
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

/** Existing stock/update decisions and startup readiness take priority over this manual read. */
internal fun recoveryReviewAllowed(
    settings: SettingsUiState,
    download: DownloadUiState,
    startupReady: Boolean,
    countClosed: Boolean
): Boolean {
    if (!startupReady || !countClosed || !settings.consentLoaded ||
        settings.currentVersion.isBlank() || settings.checking || download !== DownloadUiState.Idle) return false
    return !(settings.updateChannelAvailable &&
        (settings.updateCheckEnabled == null || (settings.updateCheckEnabled == true && settings.newVersion != null)))
}

internal sealed interface RecoveryReviewUiState {
    class Idle : RecoveryReviewUiState
    class Loading : RecoveryReviewUiState
    class Terminal(val observation: RecoveryLocalObservation) : RecoveryReviewUiState
}

/** UI-dispatcher confined, composition-owned; one current request, no guarantee of finished cancelled IO. */
internal class RecoveryReviewUiController(
    private val scope: CoroutineScope,
    private val read: suspend () -> RecoveryLocalObservation,
    private val canContinue: () -> Boolean
) {
    private val _state = MutableStateFlow<RecoveryReviewUiState>(RecoveryReviewUiState.Idle())
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var disposed = false

    /** Only a displayed Idle/Terminal instance may start or manually refresh. */
    fun check(expected: RecoveryReviewUiState) {
        if (expected !is RecoveryReviewUiState.Idle && expected !is RecoveryReviewUiState.Terminal) return
        if (disposed || !scope.isActive || _state.value !== expected) return
        if (!canContinue()) {
            if (_state.value === expected) preempt()
            return
        }
        if (disposed || !scope.isActive || _state.value !== expected) return
        begin()
    }

    /** Invalidate both rows and delayed callbacks before cancelling the detached old Job. */
    fun preempt() {
        val previous = job
        job = null
        _state.value = RecoveryReviewUiState.Idle()
        previous?.cancel()
    }

    fun dispose() {
        disposed = true
        preempt()
    }

    private fun begin() {
        val loading = RecoveryReviewUiState.Loading()
        val previous = job
        job = null
        _state.value = loading
        previous?.cancel()
        if (!ownsAllowed(loading)) return
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = read()
                currentCoroutineContext().ensureActive()
                publish(loading, result)
            } catch (e: CancellationException) {
                // An active operation can itself throw CE. Only that current
                // owner is cleared; cancellation is never an empty report.
                if (currentCoroutineContext().isActive && ownsAllowed(loading)) preempt()
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                publish(loading, RecoveryLocalObservation.Unavailable)
            }
        }
        if (!ownsAllowed(loading)) {
            next.cancel()
            return
        }
        job = next
        next.start()
    }

    private fun ownsAllowed(loading: RecoveryReviewUiState.Loading): Boolean {
        if (disposed || !scope.isActive || _state.value !== loading) return false
        if (!canContinue()) {
            if (_state.value === loading) preempt()
            return false
        }
        return !disposed && scope.isActive && _state.value === loading
    }

    private fun publish(loading: RecoveryReviewUiState.Loading, observation: RecoveryLocalObservation) {
        if (ownsAllowed(loading)) _state.value = RecoveryReviewUiState.Terminal(observation)
    }
}
