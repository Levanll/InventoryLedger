package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.DetailRow
import cn.levanll.inventory.domain.MonthItemRow
import cn.levanll.inventory.domain.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class StatsDetailControllerTest {
    private val month = YearMonth(2026, 12)
    private val itemA = MonthItemRow(10, "Same", "件", 1.0, 0.0, 0.0, 0, 1.0, 1.0, 1, "A")
    private val itemB = itemA.copy(itemId = 11, itemSpec = "B")
    private val row1 = DetailRow(21, "Same", "件", "IN", 1.0, 0.0, 1.0, null, null, 100, null)
    private val row2 = row1.copy(id = 22, type = "OUT", delta = -1.0, beforeQty = 1.0, afterQty = 0.0)

    private inner class Harness(scope: CoroutineScope, reader: suspend (StatsDetailRequest) -> List<DetailRow>) {
        var state = StatsUiState(month = month, rows = listOf(itemA, itemB), loading = false)
        val token = Any()
        var resumed = true
        var onPublish: ((StatsDetailPhase) -> Unit)? = null
        val c = StatsDetailController(scope, { state }, {
            state = state.copy(detail = it)
            onPublish?.invoke(it)
        }, reader)
        init { c.attach(token) { resumed } }
        fun open(id: Long? = null) = c.open(token, state, id)
        fun close() = c.close(token, (state.detail as StatsDetailPhase.Open).request)
    }

    @Test fun exactDisplayedItemScopeNoAutomaticReadAndNoDuplicateAdmission() = runBlocking {
        withTimeout(5_000) {
            val seen = mutableListOf<StatsDetailRequest>()
            val h = Harness(this) { seen += it; listOf(row1, row2) }
            val stale = h.state
            h.c.preempt(h.token)
            h.c.open(h.token, stale, 10)
            h.open(99)
            yield()
            assertTrue(seen.isEmpty())
            val displayed = h.state
            h.c.open(h.token, displayed, 11)
            h.c.open(h.token, displayed, 10)
            val loading = h.state.detail as StatsDetailPhase.Loading
            assertEquals(month, loading.request.month)
            assertEquals(StatsTab.INVENTORY, loading.request.tab)
            assertEquals(StatsDetailTarget.Item(11, "Same", "B"), loading.request.target)
            assertTrue(h.state.detailRows.isEmpty())
            yield()
            val ready = h.state.detail as StatsDetailPhase.Ready
            assertSame(loading.request, ready.request)
            assertEquals(listOf(row1, row2), ready.rows)
            assertEquals(1, seen.size)
            h.c.open(h.token, displayed, 10)
            yield()
            assertEquals(1, seen.size)
            h.close()
            assertTrue(h.state.detail is StatsDetailPhase.Closed)
            assertTrue(h.state.detailRows.isEmpty())
        }
    }

    @Test fun validEmptyItemAndWholeMonthAreReadyNotClosedOrUnavailable() = runBlocking {
        withTimeout(5_000) {
            val h = Harness(this) { emptyList() }
            h.open(10)
            yield()
            val item = h.state.detail as StatsDetailPhase.Ready
            assertEquals(StatsDetailTarget.Item(10, "Same", "A"), item.request.target)
            assertTrue(item.rows.isEmpty())
            h.close()
            h.open()
            yield()
            val whole = h.state.detail as StatsDetailPhase.Ready
            assertSame(StatsDetailTarget.WholeMonth, whole.request.target)
            assertTrue(whole.rows.isEmpty())
            h.close()
        }
    }

    @Test fun genericUnavailableAndExactSameScopeManualRetryOnly() = runBlocking {
        withTimeout(5_000) {
            val seen = mutableListOf<StatsDetailRequest>()
            val h = Harness(this) {
                seen += it
                if (seen.size == 1) error("synthetic private failure") else listOf(row2)
            }
            h.open(11)
            yield()
            val failed = h.state.detail as StatsDetailPhase.Unavailable
            assertTrue(h.state.detailRows.isEmpty())
            yield()
            assertEquals(1, seen.size)
            h.c.retry(h.token, failed)
            h.c.retry(h.token, failed)
            val next = h.state.detail as StatsDetailPhase.Loading
            assertNotSame(failed.request, next.request)
            assertEquals(failed.request.month, next.request.month)
            assertEquals(failed.request.tab, next.request.tab)
            assertEquals(failed.request.target, next.request.target)
            h.c.close(h.token, failed.request) // stale Back belongs to prior attempt
            assertSame(next, h.state.detail)
            yield()
            assertEquals(listOf(row2), h.state.detailRows)
            assertEquals(2, seen.size)
            h.c.retry(h.token, failed)
            yield()
            assertEquals(2, seen.size)
            h.close()
        }
    }

    @Test fun staleCancelledReadCannotPublishAfterBackAndFreshOpen() = runBlocking {
        withTimeout(5_000) {
            val old = CompletableDeferred<List<DetailRow>>()
            val next = CompletableDeferred<List<DetailRow>>()
            var calls = 0
            val h = Harness(this) {
                if (++calls == 1) withContext(NonCancellable) { old.await() } else next.await()
            }
            h.open(10)
            yield()
            assertEquals(1, calls)
            h.close()
            h.open(11)
            yield()
            assertEquals(2, calls)
            val loading = h.state.detail
            old.complete(listOf(row1))
            yield()
            assertSame(loading, h.state.detail)
            assertTrue(h.state.detailRows.isEmpty())
            next.complete(listOf(row2))
            yield()
            assertEquals(listOf(row2), h.state.detailRows)
            h.close()
        }
    }

    @Test fun monthSelectionResetAndStaleOverviewCannotAdoptNewMonth() = runBlocking {
        withTimeout(5_000) {
            val seen = mutableListOf<StatsDetailRequest>()
            val first = CompletableDeferred<List<DetailRow>>()
            val h = Harness(this) {
                seen += it
                if (seen.size == 1) withContext(NonCancellable) { first.await() } else emptyList()
            }
            val oldOverview = h.state
            h.open()
            yield()
            val nextMonth = YearMonth(2026, 11)
            h.c.reset { h.state = h.state.copy(month = nextMonth, tab = StatsTab.CONSUMPTION, detail = it) }
            h.c.open(h.token, oldOverview, 10)
            first.complete(listOf(row1))
            yield()
            assertTrue(h.state.detail is StatsDetailPhase.Closed)
            assertEquals(1, seen.size)
            h.open(10)
            yield()
            val ready = h.state.detail as StatsDetailPhase.Ready
            assertEquals(nextMonth, ready.request.month)
            assertEquals(StatsTab.CONSUMPTION, ready.request.tab)
            assertTrue(ready.rows.isEmpty())
            h.close()
        }
    }

    @Test fun lifecycleAndOwnerDetachInvalidateWithoutAutoRead() = runBlocking {
        withTimeout(5_000) {
            var calls = 0
            val h = Harness(this) { calls++; listOf(row1) }
            val old = h.state
            h.resumed = false
            h.c.preempt(h.token)
            h.c.open(h.token, h.state, 10)
            yield()
            assertEquals(0, calls)
            h.resumed = true
            h.c.open(h.token, old, 10)
            yield()
            assertEquals(0, calls)
            val other = Any()
            h.c.attach(other) { true }
            h.c.detach(h.token)
            h.open(10)
            yield()
            assertEquals(0, calls)
            h.c.open(other, h.state, 10)
            yield()
            assertEquals(1, calls)
            h.c.detach(other)
            assertTrue(h.state.detail is StatsDetailPhase.Closed)
            assertTrue(h.state.detailRows.isEmpty())
            h.c.open(other, h.state, 10)
            yield()
            assertEquals(1, calls)
        }
    }

    @Test fun freshGateStopsLateResultEvenWithoutObserver() = runBlocking {
        withTimeout(5_000) {
            val pending = CompletableDeferred<List<DetailRow>>()
            val h = Harness(this) { pending.await() }
            h.open()
            yield()
            h.resumed = false
            pending.complete(listOf(row1))
            yield()
            assertTrue(h.state.detail is StatsDetailPhase.Closed)
            assertTrue(h.state.detailRows.isEmpty())
            h.resumed = true
            yield()
            assertTrue(h.state.detail is StatsDetailPhase.Closed)
        }
    }

    @Test fun reentrantLoadingObserverCannotStartDetachedOldRead() = runBlocking {
        withTimeout(5_000) {
            val seen = mutableListOf<StatsDetailRequest>()
            val h = Harness(this) { seen += it; listOf(row2) }
            h.onPublish = { phase ->
                if (phase is StatsDetailPhase.Loading) {
                    h.onPublish = null
                    h.c.close(h.token, phase.request)
                    h.open(11)
                }
            }
            h.open(10)
            yield()
            assertEquals(1, seen.size)
            assertEquals(StatsDetailTarget.Item(11, "Same", "B"), seen.single().target)
            assertEquals(listOf(row2), h.state.detailRows)
            h.close()
        }
    }

    @Test fun reentrantResetCancelsOnlyOldJobNotReplacement() = runBlocking {
        withTimeout(5_000) {
            val old = CompletableDeferred<List<DetailRow>>()
            val next = CompletableDeferred<List<DetailRow>>()
            var calls = 0
            val h = Harness(this) {
                if (++calls == 1) withContext(NonCancellable) { old.await() } else next.await()
            }
            h.open(10)
            yield()
            h.onPublish = { phase ->
                if (phase is StatsDetailPhase.Closed) {
                    h.onPublish = null
                    h.open(11)
                }
            }
            h.close()
            yield()
            assertEquals(2, calls)
            val current = h.state.detail
            old.complete(listOf(row1))
            yield()
            assertSame(current, h.state.detail)
            next.complete(listOf(row2))
            yield()
            assertEquals(listOf(row2), h.state.detailRows)
            h.close()
        }
    }

    @Test fun localCancellationIsNotUnavailableAndNoAutomaticRetry() = runBlocking {
        withTimeout(5_000) {
            var calls = 0
            val h = Harness(this) { calls++; throw CancellationException("synthetic") }
            h.open()
            yield()
            assertEquals(1, calls)
            assertTrue(h.state.detail is StatsDetailPhase.Closed)
            assertTrue(h.state.detailRows.isEmpty())
            yield()
            assertEquals(1, calls)
        }
    }

    @Test fun overviewLoadingFailureAndAmbiguousItemIdRejectWithoutRead() = runBlocking {
        withTimeout(5_000) {
            var calls = 0
            val h = Harness(this) { calls++; emptyList() }
            h.state = h.state.copy(loading = true)
            h.open()
            h.state = h.state.copy(loading = false, overviewLoadFailed = true)
            h.open()
            h.state = h.state.copy(overviewLoadFailed = false, rows = listOf(itemA, itemA))
            h.open(10)
            yield()
            assertEquals(0, calls)
            assertTrue(h.state.detail is StatsDetailPhase.Closed)
        }
    }
}
