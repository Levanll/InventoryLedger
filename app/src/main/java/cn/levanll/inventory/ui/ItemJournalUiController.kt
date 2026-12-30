package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory
import cn.levanll.inventory.domain.ITEM_JOURNAL_LIMIT
import cn.levanll.inventory.domain.ItemJournalObservation
import cn.levanll.inventory.domain.journalWindow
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

internal enum class JournalRowSource { ACTIVE, USED_UP }

internal class ItemJournalEntry(
    val displayed: InventoryUiState,
    val row: ItemWithCategory,
    val source: JournalRowSource,
    val lifecycleEpoch: Any
) {
    val itemId: Long get() = row.id
}

/** Active grouping may remember structurally equal rows. Bind the shown row to
 * the exact member of this composition's immutable snapshot before creating a
 * callback; never look it up by id at click time.
 */
internal fun journalEntryForRenderedRow(
    displayed: InventoryUiState, rendered: ItemWithCategory, source: JournalRowSource, lifecycleEpoch: Any?
): ItemJournalEntry? {
    if (lifecycleEpoch == null) return null
    val rows = when (source) {
        JournalRowSource.ACTIVE -> displayed.items
        JournalRowSource.USED_UP -> displayed.usedUp
    }
    val exact = rows.singleOrNull { it.id == rendered.id }?.takeIf { it == rendered } ?: return null
    return ItemJournalEntry(displayed, exact, source, lifecycleEpoch)
}

/** Only the exact displayed and still-eligible row owns a new journal entry. */
internal fun ownsJournalEntry(entry: ItemJournalEntry, current: InventoryUiState): Boolean {
    if (entry.displayed !== current || !current.ownsVisibleRows || current.loading ||
        current.filterLoadFailed || entry.itemId <= 0L) return false
    val row = entry.row
    return when (entry.source) {
        JournalRowSource.ACTIVE -> current.items.singleOrNull { it.id == row.id } === row &&
            current.usedUp.none { it.id == row.id } &&
            row.catL1Id?.let { it !in current.collapsedRoots } != false &&
            row.catL2Id?.let { it !in current.collapsedRoots } != false
        JournalRowSource.USED_UP -> current.usedUpExpanded && current.usedUp.singleOrNull { it.id == row.id } === row &&
            current.items.none { it.id == row.id }
    }
}

internal class ItemJournalRequest(val entry: ItemJournalEntry) {
    val itemId: Long get() = entry.itemId
}

internal sealed interface ItemJournalUiState {
    data object Closed : ItemJournalUiState
    sealed interface Owned : ItemJournalUiState { val request: ItemJournalRequest }
    class Loading(override val request: ItemJournalRequest) : Owned
    class Terminal(override val request: ItemJournalRequest, val result: ItemJournalObservation) : Owned
}

/** One composed screen owner; Main-dispatcher confined, no action on stock data. */
internal class ItemJournalUiController(
    private val scope: CoroutineScope,
    private val read: suspend (Long) -> ItemJournalObservation,
    private val current: () -> InventoryUiState,
    private val canContinue: () -> Boolean
) {
    private val _state = MutableStateFlow<ItemJournalUiState>(ItemJournalUiState.Closed)
    val state = _state.asStateFlow()
    private var attached = false
    private var disposed = false
    private var job: Job? = null
    private var admission = Any()
    private var lifecycleEpoch: Any? = null

    fun attach() { if (!disposed) attached = true }

    /** A newly resumed interval owns a new token even if the VM never changed. */
    fun resume(): Any? {
        if (!attached || disposed || !scope.isActive) return null
        if (lifecycleEpoch == null) {
            admission = Any()
            lifecycleEpoch = Any()
        }
        return lifecycleEpoch
    }

    fun currentEpoch(): Any? = lifecycleEpoch

    /** Invalidate the old interval before Closed publication can reenter. */
    fun pause() {
        lifecycleEpoch = null
        preempt()
    }
    fun isClosed(): Boolean = _state.value === ItemJournalUiState.Closed

    private fun active(): Boolean = attached && !disposed && scope.isActive

    private fun eligible(entry: ItemJournalEntry): Boolean =
        active() && lifecycleEpoch === entry.lifecycleEpoch && ownsJournalEntry(entry, current()) && canContinue() &&
            active() && lifecycleEpoch === entry.lifecycleEpoch && ownsJournalEntry(entry, current())

    fun open(entry: ItemJournalEntry) {
        val ticket = admission
        if (!isClosed() || !eligible(entry) || admission !== ticket || !isClosed()) return
        begin(entry)
    }

    fun reread(expected: ItemJournalUiState.Terminal) {
        if (_state.value !== expected) return
        if (expected.result === ItemJournalObservation.InvalidTarget ||
            expected.result === ItemJournalObservation.MissingItem ||
            expected.result === ItemJournalObservation.DeletedItem) return
        if (!isRenderable(expected)) {
            if (_state.value === expected) preempt()
            return
        }
        if (_state.value === expected) begin(expected.request.entry)
    }

    /** Same request can close across Loading/Terminal, never a newer retry or open. */
    fun close(request: ItemJournalRequest) {
        if ((_state.value as? ItemJournalUiState.Owned)?.request === request) preempt()
    }

    /** Pure visibility gate. Caller hides an ineligible dialog before delayed cleanup. */
    fun isRenderable(expected: ItemJournalUiState.Owned): Boolean =
        _state.value === expected && eligible(expected.request.entry) && _state.value === expected

    fun preemptIfIneligible() {
        val expected = _state.value as? ItemJournalUiState.Owned ?: return
        if (!isRenderable(expected) && _state.value === expected) preempt()
    }

    fun preempt() {
        // Detach before publishing Closed; synchronous observers may open a new request.
        admission = Any()
        val previous = job
        job = null
        _state.value = ItemJournalUiState.Closed
        previous?.cancel()
    }

    fun dispose() {
        disposed = true
        attached = false
        lifecycleEpoch = null
        preempt()
    }

    private fun ownsLoading(loading: ItemJournalUiState.Loading): Boolean {
        if (isRenderable(loading)) return true
        if (_state.value === loading) preempt()
        return false
    }

    private fun begin(entry: ItemJournalEntry) {
        admission = Any()
        val loading = ItemJournalUiState.Loading(ItemJournalRequest(entry))
        val previous = job
        job = null
        _state.value = loading
        previous?.cancel()
        if (!ownsLoading(loading)) return
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = read(loading.request.itemId)
                currentCoroutineContext().ensureActive()
                publish(loading, result)
            } catch (e: CancellationException) {
                // No false terminal result from cancellation. Local cancellation
                // while this request is still visible closes just that request.
                if (_state.value === loading) preempt()
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                publish(loading, ItemJournalObservation.ReadFailed)
            }
        }
        if (!ownsLoading(loading)) {
            next.cancel()
            return
        }
        job = next
        next.start()
    }

    private fun publish(loading: ItemJournalUiState.Loading, result: ItemJournalObservation) {
        if (!ownsLoading(loading)) return
        val safe = if (result is ItemJournalObservation.Ready) {
            val rows = result.window.rows
            val verified = journalWindow(loading.request.itemId, rows)
            if (result.currentItem.id != loading.request.itemId ||
                rows.size > ITEM_JOURNAL_LIMIT || verified == null ||
                (result.window.hasOlderMatchingRecordObserved && rows.size != ITEM_JOURNAL_LIMIT)) {
                ItemJournalObservation.Unsupported
            } else result.copy(window = result.window.copy(rows = verified.rows))
        } else result
        if (ownsLoading(loading)) _state.value = ItemJournalUiState.Terminal(loading.request, safe)
    }
}
