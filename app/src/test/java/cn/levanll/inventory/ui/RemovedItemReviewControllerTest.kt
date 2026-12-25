package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RemovedItemObservation
import cn.levanll.inventory.domain.RemovedItemRow
import cn.levanll.inventory.domain.RemovedItemWindow
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.CoroutineContext
import java.util.ArrayDeque

class RemovedItemReviewControllerTest {
    private class Queued : CoroutineDispatcher() {
        private val pending = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { pending.addLast(block) }
        fun drain() {
            var count = 0
            while (pending.isNotEmpty()) {
                check(++count <= 1000)
                pending.removeFirst().run()
            }
        }
    }

    private fun row(id: Long) = RemovedItemRow(id, "same", "spec", id)
    private fun ready(vararg ids: Long) = RemovedItemObservation.Ready(RemovedItemWindow(ids.map(::row), false))

    private class Fixture(
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        val read: suspend () -> RemovedItemObservation = { RemovedItemObservation.Ready(RemovedItemWindow(emptyList(), false)) }
    ) {
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val routes = RemovedSettingsRoutes()
        val route = requireNotNull(routes.openRemoved(routes.page.value as RemovedSettingsPage.Root) { true })
        var allowed = true
        var predicate: () -> Boolean = { allowed && routes.isCurrent(route) }
        var calls = 0
        val controller = RemovedReviewController(scope, route, { candidate ->
            candidate === route && predicate()
        }) { calls++; read() }
        init { controller.attach(); controller.resume() }
        fun entry() = RemovedReviewEntry(controller.state.value, requireNotNull(controller.currentEpoch()))
        fun page() = controller.state.value as RemovedReviewState.ListPage
        fun close() { controller.dispose(); scope.cancel(); routes.dispose() }
    }

    @Test fun routeAdmissionPrecedesPredicateAndNeverReusesRootAfterClose() {
        val routes = RemovedSettingsRoutes()
        val initial = routes.page.value as RemovedSettingsPage.Root
        assertNull(routes.openRemoved(initial) {
            val recovery = requireNotNull(routes.openRecovery(initial) { true })
            assertTrue(routes.close(recovery))
            true
        })
        assertFalse(routes.isCurrent(initial))
        val newRoot = routes.page.value as RemovedSettingsPage.Root
        val removed = requireNotNull(routes.openRemoved(newRoot) { true })
        assertNull(routes.openRecovery(newRoot) { true })
        assertTrue(routes.close(removed))
        val replacement = requireNotNull(routes.openRemoved(routes.page.value as RemovedSettingsPage.Root) { true })
        assertFalse(routes.close(removed))
        assertTrue(routes.isCurrent(replacement))
        routes.dispose()
        assertFalse(routes.isCurrent(replacement))
    }

    @Test fun noAutomaticReadAndOnlyDisplayedIdleOrListCanCheck() {
        val f = Fixture { ready(2, 1) }
        try {
            val initial = f.entry()
            assertEquals(0, f.calls)
            assertTrue(f.controller.check(initial))
            assertEquals(1, f.calls)
            assertFalse(f.controller.check(initial))
            val list = f.entry()
            val canonical = requireNotNull(removedReviewRowForRendered(list, row(2)))
            assertTrue(f.controller.viewRow(canonical))
            assertFalse(f.controller.check(f.entry()))
            assertFalse(f.controller.check(list))
            assertTrue(f.controller.back(f.entry()))
            assertTrue(f.controller.check(f.entry()))
            assertEquals(2, f.calls)
        } finally { f.close() }
    }

    @Test fun canonicalRowAndNewListDetailsIdentityRejectStaleAThenBThenA() {
        val f = Fixture { ready(2, 1) }
        try {
            f.controller.check(f.entry())
            val firstList = f.entry()
            val a = requireNotNull(removedReviewRowForRendered(firstList, row(2)))
            assertFalse(f.controller.viewRow(RemovedReviewRowEntry(firstList, row(2))))
            assertTrue(f.controller.viewRow(a))
            val firstA = f.entry()
            assertFalse(f.controller.viewRow(a))
            assertTrue(f.controller.back(firstA))
            val secondList = f.entry()
            assertFalse(f.controller.viewRow(a))
            val b = requireNotNull(removedReviewRowForRendered(secondList, row(1)))
            assertTrue(f.controller.viewRow(b))
            assertFalse(f.controller.back(firstA))
            assertTrue(f.controller.back(f.entry()))
            assertTrue(f.controller.viewRow(requireNotNull(removedReviewRowForRendered(f.entry(), row(2)))))
            assertFalse(f.controller.back(firstA))
            assertEquals(2L, (f.controller.state.value as RemovedReviewState.Details).row.id)
            assertEquals(1, f.calls)
        } finally { f.close() }
    }

    @Test fun freshPriorityAndParentRouteBlockReadAndHideOnlyExactCurrentPhase() {
        val f = Fixture { ready(1) }
        try {
            val old = f.entry()
            f.allowed = false
            assertFalse(f.controller.isRenderable(old))
            assertFalse(f.controller.check(old))
            assertEquals(0, f.calls)
            f.allowed = true
            assertFalse(f.controller.check(old))
            f.controller.check(f.entry())
            val terminal = f.entry()
            assertTrue(f.controller.isRenderable(terminal))
            f.routes.close(f.route)
            assertFalse(f.controller.isRenderable(terminal))
            assertFalse(f.controller.check(terminal))
            assertTrue(f.controller.state.value is RemovedReviewState.Idle)
        } finally { f.close() }
    }

    @Test fun pauseResumeSameRouteRejectsOldEpochAndLateCompletedRead() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val f = Fixture { withContext(NonCancellable) { release.await() }; ready(1) }
        try {
            val initial = f.entry()
            f.controller.check(initial)
            val oldLoading = f.entry()
            assertTrue(oldLoading.displayed is RemovedReviewState.Loading)
            f.controller.pause()
            f.controller.resume()
            val resumed = f.entry()
            assertNotSame(initial.epoch, resumed.epoch)
            assertFalse(f.controller.check(initial))
            assertFalse(f.controller.isRenderable(oldLoading))
            release.complete(Unit)
            assertSame(resumed.displayed, f.controller.state.value)
            f.controller.check(resumed)
            assertEquals(2, f.calls)
            assertTrue(f.controller.state.value is RemovedReviewState.ListPage)
        } finally { release.complete(Unit); f.close() }
    }

    @Test fun queuedBodyRechecksPriorityBeforeAnyReadAndFreshCheckWorks() {
        val queue = Queued()
        val f = Fixture(queue) { ready(1) }
        try {
            assertTrue(f.controller.check(f.entry()))
            f.allowed = false
            queue.drain()
            assertEquals(0, f.calls)
            assertTrue(f.controller.state.value is RemovedReviewState.Idle)
            f.allowed = true
            f.controller.check(f.entry())
            queue.drain()
            assertEquals(1, f.calls)
            assertTrue(f.controller.state.value is RemovedReviewState.ListPage)
        } finally { f.close(); queue.drain() }
    }

    @Test fun cancelledBeforeQueuedBodyCannotReadRenderOrAdmitAndOwnerDisposes() {
        val queue = Queued()
        val f = Fixture(queue)
        f.controller.check(f.entry())
        val loading = f.entry()
        f.scope.cancel()
        queue.drain()
        assertEquals(0, f.calls)
        assertFalse(f.controller.isRenderable(loading))
        assertFalse(f.controller.check(loading))
        f.controller.dispose()
        assertTrue(f.controller.state.value is RemovedReviewState.Idle)
        assertNull(f.controller.currentEpoch())
        queue.drain()
    }

    @Test fun synchronousLoadingObserverCannotAttachOldJobOverNewerRead() {
        val f = Fixture { ready(1) }
        try {
            var replaced = false
            val observer = f.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                f.controller.state.collect { phase ->
                    if (phase is RemovedReviewState.Loading && !replaced) {
                        replaced = true
                        f.controller.preempt()
                        f.controller.check(f.entry())
                    }
                }
            }
            f.controller.check(f.entry())
            assertTrue(replaced)
            assertEquals(1, f.calls)
            assertTrue(f.controller.state.value is RemovedReviewState.ListPage)
            observer.cancel()
        } finally { f.close() }
    }

    @Test fun reentrantPredicateAndDetailsObserverCannotReviveOldPhase() {
        val f = Fixture { ready(1) }
        try {
            var reentered = false
            val initial = f.entry()
            f.predicate = {
                if (!reentered) {
                    reentered = true
                    f.controller.preempt()
                    f.controller.check(f.entry())
                }
                true
            }
            assertFalse(f.controller.check(initial))
            assertEquals(1, f.calls)
            val list = f.entry()
            val row = requireNotNull(removedReviewRowForRendered(list, row(1)))
            var returned = false
            val observer = f.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                f.controller.state.collect { phase ->
                    if (phase is RemovedReviewState.Details && !returned) {
                        returned = true
                        f.controller.back(f.entry())
                    }
                }
            }
            assertFalse(f.controller.viewRow(row))
            assertTrue(returned)
            assertFalse(f.controller.viewRow(row))
            assertTrue(f.controller.state.value is RemovedReviewState.ListPage)
            observer.cancel()
        } finally { f.close() }
    }

    @Test fun cancelledNoncooperativeThrowCannotOverwriteNewListAndReadFailureIsExplicit() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var reads = 0
        val f = Fixture {
            if (++reads == 1) {
                withContext(NonCancellable) { release.await(); throw IllegalStateException("synthetic") }
            } else ready(1)
        }
        try {
            f.controller.check(f.entry())
            f.controller.preempt()
            f.controller.check(f.entry())
            val newer = f.controller.state.value
            release.complete(Unit)
            assertSame(newer, f.controller.state.value)
            assertTrue(f.page().observation is RemovedItemObservation.Ready)
        } finally { release.complete(Unit); f.close() }
        val failed = Fixture { throw IllegalStateException("synthetic") }
        try {
            failed.controller.check(failed.entry())
            assertSame(RemovedItemObservation.ReadFailed, failed.page().observation)
        } finally { failed.close() }
    }

    @Test fun verifiedResultRejectsMalformedVisibleRowsAndDetachesMutableList() {
        val rows = mutableListOf(row(2), row(1))
        val verified = removedReviewVerified(RemovedItemObservation.Ready(RemovedItemWindow(rows, false))) as RemovedItemObservation.Ready
        rows.clear()
        assertEquals(listOf(2L, 1L), verified.window.rows.map { it.id })
        assertSame(RemovedItemObservation.Unsupported, removedReviewVerified(ready(1, 2)))
        assertSame(RemovedItemObservation.Unsupported, removedReviewVerified(ready(2, 2)))
        assertSame(RemovedItemObservation.Unsupported, removedReviewVerified(ready(0)))
        assertSame(RemovedItemObservation.Unsupported, removedReviewVerified(RemovedItemObservation.Ready(RemovedItemWindow(listOf(row(1)), true))))
        assertSame(RemovedItemObservation.Unsupported, removedReviewVerified(RemovedItemObservation.Ready(RemovedItemWindow(listOf(row(1).copy(name = "A".repeat(4097))), false))))
    }
}
