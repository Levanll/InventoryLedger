package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.StocktakeObservation
import cn.levanll.inventory.domain.StocktakeRow
import cn.levanll.inventory.domain.StocktakeSelection
import cn.levanll.inventory.domain.StocktakeSession
import cn.levanll.inventory.domain.StocktakeState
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

/** Main-confined page owner. Retire state before cancelling a detached read.
 * Only the exact current display can start a read or toggle memory state. */
internal class StocktakeChecklistController(
    private val scope: CoroutineScope,
    private val readSnapshot: suspend () -> StocktakeObservation,
    private val canContinue: () -> Boolean
) {
    private val session = StocktakeSession()
    private val _state = MutableStateFlow(session.state)
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var disposed = false

    private fun owns(expected: StocktakeState): Boolean {
        if (disposed || !scope.isActive || session.state !== expected) return false
        if (!canContinue()) {
            if (session.state === expected) preempt()
            return false
        }
        return !disposed && scope.isActive && session.state === expected
    }

    fun read(expected: StocktakeState) {
        if (!owns(expected)) return
        val owner = session.begin(expected) ?: return
        val previous = job
        job = null
        _state.value = session.state
        previous?.cancel()
        if (!owns(owner)) return
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = readSnapshot()
                currentCoroutineContext().ensureActive()
                publish(owner, result)
            } catch (e: CancellationException) {
                if (currentCoroutineContext().isActive && owns(owner)) preempt()
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                publish(owner, StocktakeObservation.ReadFailed)
            }
        }
        if (!owns(owner)) { next.cancel(); return }
        job = next
        next.start()
    }

    private fun publish(owner: StocktakeState.Loading, result: StocktakeObservation) {
        if (owns(owner) && session.finish(owner, result)) _state.value = session.state
    }

    fun select(expected: StocktakeState.Ready, selection: StocktakeSelection) {
        if (owns(expected) && session.select(expected, selection)) _state.value = session.state
    }

    fun setOnlyUnchecked(expected: StocktakeState.Ready, onlyUnchecked: Boolean) {
        if (owns(expected) && session.setOnlyUnchecked(expected, onlyUnchecked)) _state.value = session.state
    }

    fun mark(expected: StocktakeState.Ready, row: StocktakeRow, reviewed: Boolean) {
        if (owns(expected) && session.mark(expected, row, reviewed)) _state.value = session.state
    }

    fun preempt() {
        val previous = job
        job = null
        session.reset()
        _state.value = session.state
        previous?.cancel()
    }

    fun dispose() { disposed = true; preempt() }
}
