package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.DetailRow
import cn.levanll.inventory.domain.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** The existing monthly history scope; no wider query or new data source. */
sealed interface StatsDetailTarget {
    object WholeMonth : StatsDetailTarget
    data class Item(val id: Long, val name: String, val spec: String) : StatsDetailTarget
}

class StatsDetailRequest internal constructor(
    val month: YearMonth,
    val tab: StatsTab,
    val target: StatsDetailTarget
)

/** Identity matters: a newly closed or retried page invalidates delayed callbacks. */
sealed interface StatsDetailPhase {
    class Closed : StatsDetailPhase
    sealed interface Open : StatsDetailPhase { val request: StatsDetailRequest }
    class Loading(override val request: StatsDetailRequest) : Open
    class Ready(override val request: StatsDetailRequest, val rows: List<DetailRow>) : Open
    class Unavailable(override val request: StatsDetailRequest) : Open
}

/** Main-thread owner, including admission, UI publication, replacement and cancellation. */
internal class StatsDetailController(
    private val scope: CoroutineScope,
    private val current: () -> StatsUiState,
    private val publish: (StatsDetailPhase) -> Unit,
    private val read: suspend (StatsDetailRequest) -> List<DetailRow>
) {
    private class Owner(val token: Any, val resumed: () -> Boolean)
    private var owner: Owner? = null
    private var job: Job? = null
    var generation: Long = 0
        private set

    fun attach(token: Any, resumed: () -> Boolean) {
        if (owner?.token === token) return
        owner = Owner(token, resumed)
        reset()
    }

    fun detach(token: Any) {
        if (owner?.token !== token) return
        owner = null
        reset()
    }

    fun preempt(token: Any) {
        if (owner?.token === token) reset()
    }

    /** Detach before publishing; a reentrant observer cannot lose its newer job. */
    fun reset(publishClosed: (StatsDetailPhase.Closed) -> Unit = { publish(it) }) {
        generation++
        val old = job
        job = null
        try {
            publishClosed(StatsDetailPhase.Closed())
        } finally {
            old?.cancel()
        }
    }

    private fun owns(token: Any, request: StatsDetailRequest): Boolean {
        val active = owner
        val state = current()
        return active != null && active.token === token && active.resumed() &&
            !state.loading && !state.overviewLoadFailed &&
            state.month == request.month && state.tab == request.tab
    }

    fun open(token: Any, displayed: StatsUiState, itemId: Long?) {
        val state = current()
        if (state !== displayed || state.detail !is StatsDetailPhase.Closed) return
        val target = if (itemId == null) StatsDetailTarget.WholeMonth else {
            val item = state.rows.singleOrNull { it.itemId == itemId } ?: return
            StatsDetailTarget.Item(item.itemId, item.itemName, item.itemSpec)
        }
        start(token, StatsDetailRequest(state.month, state.tab, target), state.detail)
    }

    fun retry(token: Any, displayed: StatsDetailPhase.Unavailable) {
        val old = displayed.request
        start(token, StatsDetailRequest(old.month, old.tab, old.target), displayed)
    }

    fun close(token: Any, request: StatsDetailRequest) {
        if (owner?.token === token && (current().detail as? StatsDetailPhase.Open)?.request === request) {
            reset()
        }
    }

    private fun start(token: Any, request: StatsDetailRequest, expected: StatsDetailPhase) {
        if (!owns(token, request) || current().detail !== expected || job != null) return
        val loading = StatsDetailPhase.Loading(request)
        generation++
        publish(loading)
        // The publication may synchronously reenter, close, replace or block this owner.
        if (!owns(token, request) || current().detail !== loading || job != null) {
            if (owner?.token === token && current().detail === loading) reset()
            return
        }
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            try {
                currentCoroutineContext().ensureActive()
                val result = try {
                    StatsDetailPhase.Ready(request, read(request).toList())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    StatsDetailPhase.Unavailable(request)
                }
                currentCoroutineContext().ensureActive()
                finish(token, loading, result)
            } catch (cancelled: CancellationException) {
                if (owner?.token === token && current().detail === loading) reset()
                throw cancelled
            }
        }
        job = launched
        if (!owns(token, request) || current().detail !== loading || !launched.start()) {
            if (job === launched) {
                job = null
                if (owner?.token === token && current().detail === loading) reset()
            }
            launched.cancel()
        }
    }

    private fun finish(token: Any, loading: StatsDetailPhase.Loading, result: StatsDetailPhase) {
        if (owner?.token !== token || current().detail !== loading) return
        if (!owns(token, loading.request)) {
            reset()
            return
        }
        // No stale data or job ownership survives terminal publication.
        job = null
        publish(result)
    }
}
