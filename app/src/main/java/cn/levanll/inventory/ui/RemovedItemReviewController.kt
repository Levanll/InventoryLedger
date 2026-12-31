package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.REMOVED_ITEM_LIMIT
import cn.levanll.inventory.domain.RemovedItemObservation
import cn.levanll.inventory.domain.RemovedItemRow
import cn.levanll.inventory.domain.RemovedItemWindow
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
import java.util.Collections

/** Local Settings route identities; actual parent visibility belongs to the caller. */
internal sealed interface RemovedSettingsPage {
    class Root : RemovedSettingsPage
    class Recovery : RemovedSettingsPage
    class RecoverySave : RemovedSettingsPage
    class Removed : RemovedSettingsPage
    class Stocktake : RemovedSettingsPage
}

/** Main-confined, composed parent owner. No read or callback on stock data. */
internal class RemovedSettingsRoutes {
    private val _page = MutableStateFlow<RemovedSettingsPage>(RemovedSettingsPage.Root())
    val page = _page.asStateFlow()
    private var disposed = false

    fun isCurrent(expected: RemovedSettingsPage): Boolean = !disposed && _page.value === expected

    fun openRemoved(expected: RemovedSettingsPage.Root, allowed: () -> Boolean): RemovedSettingsPage.Removed? {
        if (!isCurrent(expected) || !allowed() || !isCurrent(expected)) return null
        val next = RemovedSettingsPage.Removed()
        _page.value = next
        return next.takeIf { isCurrent(it) }
    }

    fun openRecovery(expected: RemovedSettingsPage.Root, allowed: () -> Boolean): RemovedSettingsPage.Recovery? {
        if (!isCurrent(expected) || !allowed() || !isCurrent(expected)) return null
        val next = RemovedSettingsPage.Recovery()
        _page.value = next
        return next.takeIf { isCurrent(it) }
    }

    fun openRecoverySave(expected: RemovedSettingsPage.Root, allowed: () -> Boolean): RemovedSettingsPage.RecoverySave? {
        if (!isCurrent(expected) || !allowed() || !isCurrent(expected)) return null
        val next = RemovedSettingsPage.RecoverySave()
        _page.value = next
        return next.takeIf { isCurrent(it) }
    }

    fun openStocktake(expected: RemovedSettingsPage.Root, allowed: () -> Boolean): RemovedSettingsPage.Stocktake? {
        if (!isCurrent(expected) || !allowed() || !isCurrent(expected)) return null
        val next = RemovedSettingsPage.Stocktake()
        _page.value = next
        return next.takeIf { isCurrent(it) }
    }

    /** Close only the captured child. Renew Root BEFORE any old child cleanup. */
    fun close(expected: RemovedSettingsPage): Boolean {
        if (expected is RemovedSettingsPage.Root || !isCurrent(expected)) return false
        _page.value = RemovedSettingsPage.Root()
        return true
    }

    fun dispose() { disposed = true }
}

internal sealed interface RemovedReviewState {
    class Idle : RemovedReviewState
    class Loading : RemovedReviewState
    class ListPage(val observation: RemovedItemObservation) : RemovedReviewState
    class Details(val listObservation: RemovedItemObservation.Ready, val row: RemovedItemRow) : RemovedReviewState
}

/** Composition-bound exact phase AND resumed interval. */
internal class RemovedReviewEntry(val displayed: RemovedReviewState, val epoch: Any)

internal class RemovedReviewRowEntry(val entry: RemovedReviewEntry, val row: RemovedItemRow)

/** Bind equal remembered UI values during composition, never at click time. */
internal fun removedReviewRowForRendered(entry: RemovedReviewEntry, rendered: RemovedItemRow): RemovedReviewRowEntry? {
    val page = entry.displayed as? RemovedReviewState.ListPage ?: return null
    val ready = page.observation as? RemovedItemObservation.Ready ?: return null
    val row = ready.window.rows.singleOrNull { it.id == rendered.id }?.takeIf { it == rendered } ?: return null
    return RemovedReviewRowEntry(entry, row)
}

/** One explicit Settings subpage; Main-confined. Fresh parent route and priority
 * predicate belongs to the UI. No automatic read. Caller must synchronously
 * pause/dispose or preempt on its Main lifetime teardown, including a scope
 * canceled before a queued body executes. No cross-thread completion mutation.
 */
internal class RemovedReviewController(
    private val scope: CoroutineScope,
    private val route: RemovedSettingsPage.Removed,
    private val canContinue: (RemovedSettingsPage.Removed) -> Boolean,
    private val read: suspend () -> RemovedItemObservation
) {
    private val _state = MutableStateFlow<RemovedReviewState>(RemovedReviewState.Idle())
    val state = _state.asStateFlow()
    private var attached = false
    private var disposed = false
    private var epoch: Any? = null
    private var job: Job? = null
    private var admission = Any()

    fun attach() { if (!disposed) attached = true }
    private fun active(): Boolean = attached && !disposed && scope.isActive
    fun resume(): Any? {
        if (!active()) return null
        if (epoch == null) {
            admission = Any()
            epoch = Any()
        }
        return epoch
    }
    fun currentEpoch(): Any? = epoch

    fun pause() {
        epoch = null
        preempt()
    }
    fun dispose() {
        disposed = true
        attached = false
        epoch = null
        preempt()
    }

    fun preempt() {
        admission = Any()
        val previous = job
        job = null
        _state.value = RemovedReviewState.Idle()
        previous?.cancel()
    }

    private fun owns(entry: RemovedReviewEntry, ticket: Any): Boolean =
        active() && epoch === entry.epoch && admission === ticket && _state.value === entry.displayed

    private fun eligible(entry: RemovedReviewEntry, ticket: Any): Boolean =
        owns(entry, ticket) && canContinue(route) && owns(entry, ticket)

    /** Pure gate; caller hides results immediately before effect-based cleanup. */
    fun isRenderable(entry: RemovedReviewEntry): Boolean = eligible(entry, admission)

    fun preemptIfIneligible() {
        val current = _state.value
        val token = epoch ?: return
        val ticket = admission
        val entry = RemovedReviewEntry(current, token)
        if (!eligible(entry, ticket) && owns(entry, ticket)) preempt()
    }

    /** Only visible Idle or List may start: Details never starts a hidden refresh. */
    fun check(entry: RemovedReviewEntry): Boolean {
        if (entry.displayed !is RemovedReviewState.Idle && entry.displayed !is RemovedReviewState.ListPage) return false
        val ticket = admission
        if (!eligible(entry, ticket)) {
            if (owns(entry, ticket)) preempt()
            return false
        }
        return begin(entry.epoch)
    }

    fun viewRow(entry: RemovedReviewRowEntry): Boolean {
        val expected = entry.entry.displayed as? RemovedReviewState.ListPage ?: return false
        val ready = expected.observation as? RemovedItemObservation.Ready ?: return false
        if (entry.row.id <= 0L || ready.window.rows.singleOrNull { it.id == entry.row.id } !== entry.row) return false
        val ticket = admission
        if (!eligible(entry.entry, ticket)) return false
        val next = RemovedReviewState.Details(ready, entry.row)
        _state.value = next
        return eligible(RemovedReviewEntry(next, entry.entry.epoch), ticket)
    }

    fun back(entry: RemovedReviewEntry): Boolean {
        val details = entry.displayed as? RemovedReviewState.Details ?: return false
        val ticket = admission
        if (!eligible(entry, ticket)) return false
        // Renew list identity; old List and old Details callbacks are not reusable.
        val next = RemovedReviewState.ListPage(details.listObservation)
        _state.value = next
        return eligible(RemovedReviewEntry(next, entry.epoch), ticket)
    }

    private fun ownsLoading(entry: RemovedReviewEntry, ticket: Any): Boolean {
        if (eligible(entry, ticket)) return true
        if (owns(entry, ticket)) preempt()
        return false
    }

    private fun begin(token: Any): Boolean {
        val ticket = Any()
        admission = ticket
        val loading = RemovedReviewState.Loading()
        val entry = RemovedReviewEntry(loading, token)
        val previous = job
        job = null
        _state.value = loading
        previous?.cancel()
        if (!ownsLoading(entry, ticket)) return false
        val next = scope.launch(start = CoroutineStart.LAZY) {
            try {
                currentCoroutineContext().ensureActive()
                if (!ownsLoading(entry, ticket)) return@launch
                currentCoroutineContext().ensureActive()
                val result = try {
                    read()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    RemovedItemObservation.ReadFailed
                }
                currentCoroutineContext().ensureActive()
                val safe = removedReviewVerified(result)
                if (ownsLoading(entry, ticket)) _state.value = RemovedReviewState.ListPage(safe)
            } catch (e: CancellationException) {
                // An already canceled scope has explicit owner teardown.
                if (owns(entry, ticket)) preempt()
                throw e
            }
        }
        if (!ownsLoading(entry, ticket)) {
            next.cancel()
            return false
        }
        job = next
        next.start()
        return admission === ticket && epoch === token
    }
}

/** Validate the detached visible result again at the controller boundary;
 * no claim about unseen rows or independent verification of the lookahead.
 */
internal fun removedReviewVerified(result: RemovedItemObservation): RemovedItemObservation {
    if (result !is RemovedItemObservation.Ready) return result
    val window = result.window
    val rows = window.rows
    if (rows.size > REMOVED_ITEM_LIMIT ||
        (window.hasMoreMatchingRowsObserved && rows.size != REMOVED_ITEM_LIMIT)) return RemovedItemObservation.Unsupported
    val ids = HashSet<Long>()
    var previous: RemovedItemRow? = null
    for (row in rows) {
        if (row.id <= 0 || !ids.add(row.id) || !removedPresentationValid(row.name) ||
            !removedPresentationValid(row.spec)) return RemovedItemObservation.Unsupported
        previous?.let { prior ->
            if (row.deletedAtMillis > prior.deletedAtMillis ||
                (row.deletedAtMillis == prior.deletedAtMillis && row.id >= prior.id)) return RemovedItemObservation.Unsupported
        }
        previous = row
    }
    return RemovedItemObservation.Ready(RemovedItemWindow(
        Collections.unmodifiableList(ArrayList(rows)), window.hasMoreMatchingRowsObserved))
}
