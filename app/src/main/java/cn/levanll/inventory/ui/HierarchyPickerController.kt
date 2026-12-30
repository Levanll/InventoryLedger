package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.CategoryHierarchyObservation
import cn.levanll.inventory.domain.HierarchyCategory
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

/** The callback owns this rendered inventory snapshot and resumed interval.
 * Reading the latest VM snapshot at click time would adopt somebody else's UI.
 */
internal class HierarchyPickerEntry(
    val displayed: InventoryUiState,
    val lifecycleEpoch: Any
)

internal class HierarchyPickerRequest(
    val entry: HierarchyPickerEntry,
    internal val canContinue: () -> Boolean,
    internal val admission: Any
)

internal sealed interface HierarchyPickerState {
    data object Closed : HierarchyPickerState
    sealed interface Owned : HierarchyPickerState { val request: HierarchyPickerRequest }
    class Loading(override val request: HierarchyPickerRequest) : Owned
    class Terminal(
        override val request: HierarchyPickerRequest,
        val observation: CategoryHierarchyObservation
    ) : Owned
}

/** The exact canonical member of the immutable graph rendered by this phase. */
internal class HierarchyPickerRowEntry(
    val displayed: HierarchyPickerState.Terminal,
    val row: HierarchyCategory
)

/** Bind a remembered/equal rendered value to the actual graph member during
 * composition. A click only verifies this captured member, never substitutes a
 * different row or graph at click time.
 */
internal fun hierarchyPickerRowForRendered(
    displayed: HierarchyPickerState.Terminal, rendered: HierarchyCategory
): HierarchyPickerRowEntry? {
    if (rendered.category.id <= 0L) return null
    val graph = (displayed.observation as? CategoryHierarchyObservation.Ready)?.hierarchy ?: return null
    val canonical = graph.rows.singleOrNull { it.category.id == rendered.category.id }
        ?.takeIf { it == rendered } ?: return null
    return HierarchyPickerRowEntry(displayed, canonical)
}

/** One screen, Main-dispatcher confined. Only deliberate row/Clear callbacks
 * can change the existing VM's filter; loading/retry/lifecycle are read-only.
 * The owner must call pause/dispose or preempt on its Main lifetime teardown,
 * including when its scope is canceled before a queued job body ever runs.
 * An inactive scope never renders or admits a picker request; Closed cleanup
 * is not promised by a body which never executed. No cross-thread completion
 * handler mutates this Main-confined state.
 * No stock action, query implementation, persistence or background policy.
 */
internal class HierarchyPickerController(
    private val scope: CoroutineScope,
    private val current: () -> InventoryUiState,
    private val read: suspend () -> CategoryHierarchyObservation,
    private val applySelection: (InventoryUiState, HierarchyFilterSelection) -> Boolean,
    private val clearSelection: (InventoryUiState) -> Boolean
) {
    private val _state = MutableStateFlow<HierarchyPickerState>(HierarchyPickerState.Closed)
    val state = _state.asStateFlow()
    private var attached = false
    private var disposed = false
    private var lifecycleEpoch: Any? = null
    private var admission = Any()
    private var job: Job? = null

    fun attach() { if (!disposed) attached = true }

    fun resume(): Any? {
        if (!active()) return null
        if (lifecycleEpoch == null) {
            admission = Any()
            lifecycleEpoch = Any()
        }
        return lifecycleEpoch
    }

    fun currentEpoch(): Any? = lifecycleEpoch
    fun isClosed(): Boolean = _state.value === HierarchyPickerState.Closed

    /** Called only by a competing existing action at actual admission, never
     * by a rendering or priority predicate. Its own eligibility stays with
     * the caller. A Closed publication can reenter and admit another action
     * before the original picker's pending consume reaches the VM.
     */
    fun admitCompetingAction(): Boolean {
        if (!isClosed()) return false
        admission = Any()
        return true
    }

    fun pause() {
        lifecycleEpoch = null
        preempt()
    }

    fun dispose() {
        disposed = true
        attached = false
        lifecycleEpoch = null
        preempt()
    }

    private fun active(): Boolean = attached && !disposed && scope.isActive

    /** Exact ownership before and after invoking a fresh externally supplied
     * predicate. A reentrant open/close can return to Closed but not its ticket.
     */
    private fun matches(entry: HierarchyPickerEntry, expected: HierarchyPickerState, ticket: Any): Boolean =
        active() && admission === ticket && lifecycleEpoch === entry.lifecycleEpoch &&
            _state.value === expected && current() === entry.displayed &&
            active() && admission === ticket && lifecycleEpoch === entry.lifecycleEpoch &&
            _state.value === expected

    private fun eligible(
        entry: HierarchyPickerEntry, expected: HierarchyPickerState, ticket: Any,
        canContinue: () -> Boolean
    ): Boolean = matches(entry, expected, ticket) && canContinue() && matches(entry, expected, ticket)

    fun open(entry: HierarchyPickerEntry, canContinue: () -> Boolean): Boolean {
        val expected = HierarchyPickerState.Closed
        val ticket = admission
        if (!eligible(entry, expected, ticket, canContinue)) return false
        return begin(entry, canContinue)
    }

    fun isRenderable(expected: HierarchyPickerState.Owned): Boolean {
        val request = expected.request
        return eligible(request.entry, expected, request.admission, request.canContinue)
    }

    fun preemptIfIneligible() {
        val expected = _state.value as? HierarchyPickerState.Owned ?: return
        if (!isRenderable(expected) && ownsPhase(expected)) preempt()
    }

    /** Same request may close after Loading becomes Terminal, never after
     * a retry or a newly opened request.
     */
    fun close(request: HierarchyPickerRequest) {
        val expected = _state.value as? HierarchyPickerState.Owned ?: return
        if (expected.request === request && ownsPhase(expected)) preempt()
    }

    fun preempt() {
        // Detach before publishing Closed. Never cancel a reentrantly attached job.
        admission = Any()
        val previous = job
        job = null
        _state.value = HierarchyPickerState.Closed
        previous?.cancel()
    }

    fun retry(expected: HierarchyPickerState.Terminal): Boolean {
        if (!ownsPhase(expected) || expected.observation is CategoryHierarchyObservation.Ready) return false
        if (!isRenderable(expected)) {
            if (ownsPhase(expected)) preempt()
            return false
        }
        return begin(expected.request.entry, expected.request.canContinue)
    }

    fun choose(entry: HierarchyPickerRowEntry): Boolean {
        val expected = entry.displayed
        if (!ownsPhase(expected)) return false
        val graph = (expected.observation as? CategoryHierarchyObservation.Ready)?.hierarchy ?: return false
        val id = entry.row.category.id
        if (id <= 0L || graph.rows.singleOrNull { it.category.id == id } !== entry.row) return false
        val selection = HierarchyFilterSelection.from(entry.row) ?: return false
        return consume(expected) { displayed -> applySelection(displayed, selection) }
    }

    fun clear(expected: HierarchyPickerState.Owned): Boolean {
        if (!ownsPhase(expected) || expected.request.entry.displayed.hierarchySelection == null) return false
        return consume(expected, clearSelection)
    }

    private fun ownsPhase(expected: HierarchyPickerState.Owned): Boolean =
        _state.value === expected && admission === expected.request.admission

    /** Consume before the VM callback. Both a newer picker that opens and
     * closes synchronously, and an admitted competing action while Closed,
     * invalidate this ticket. Do not supply a newer live snapshot to the VM.
     */
    private fun consume(
        expected: HierarchyPickerState.Owned,
        action: (InventoryUiState) -> Boolean
    ): Boolean {
        if (!isRenderable(expected)) {
            if (ownsPhase(expected)) preempt()
            return false
        }
        val request = expected.request
        val ticket = Any()
        admission = ticket
        val previous = job
        job = null
        _state.value = HierarchyPickerState.Closed
        previous?.cancel()
        if (!eligible(request.entry, HierarchyPickerState.Closed, ticket, request.canContinue)) return false
        // The VM can also publish synchronously. Never close or modify a newer
        // owner after the callback returns.
        return action(request.entry.displayed)
    }

    private fun begin(entry: HierarchyPickerEntry, canContinue: () -> Boolean): Boolean {
        val ticket = Any()
        admission = ticket
        val loading = HierarchyPickerState.Loading(HierarchyPickerRequest(entry, canContinue, ticket))
        val previous = job
        job = null
        _state.value = loading
        previous?.cancel()
        if (!ownsLoading(loading)) return false
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // start() may have queued this body. Recheck at the actual read
                // boundary; no old work is admitted merely because Loading was
                // current when the job was attached.
                currentCoroutineContext().ensureActive()
                if (!ownsLoading(loading)) return@launch
                currentCoroutineContext().ensureActive()
                val result = try {
                    read()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A noncooperative read may throw after cancellation. This
                    // ensureActive belongs inside the outer cancellation guard,
                    // not a sibling catch which could leave Loading stranded.
                    currentCoroutineContext().ensureActive()
                    CategoryHierarchyObservation.ReadFailed
                }
                currentCoroutineContext().ensureActive()
                publish(loading, result)
            } catch (e: CancellationException) {
                if (ownsPhase(loading)) preempt()
                throw e
            }
        }
        if (!ownsLoading(loading)) {
            next.cancel()
            return false
        }
        job = next
        next.start()
        return admission === ticket &&
            (_state.value as? HierarchyPickerState.Owned)?.request === loading.request
    }

    private fun ownsLoading(loading: HierarchyPickerState.Loading): Boolean {
        if (isRenderable(loading)) return true
        if (ownsPhase(loading)) preempt()
        return false
    }

    private fun publish(loading: HierarchyPickerState.Loading, result: CategoryHierarchyObservation) {
        if (ownsLoading(loading)) _state.value = HierarchyPickerState.Terminal(loading.request, result)
    }
}
