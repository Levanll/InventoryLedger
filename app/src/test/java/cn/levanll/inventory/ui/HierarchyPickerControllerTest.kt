package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.CategoryHierarchy
import cn.levanll.inventory.domain.CategoryHierarchyObservation
import cn.levanll.inventory.domain.HierarchyCategory
import cn.levanll.inventory.domain.ObservedHierarchyCategory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.junit.Assert.*
import org.junit.Test

class HierarchyPickerControllerTest {
    private fun graph(): CategoryHierarchyObservation.Ready =
        CategoryHierarchy.fromObserved(listOf(
            ObservedHierarchyCategory(1L, null, 1, 1, "QA/A"),
            ObservedHierarchyCategory(2L, 1L, 2, 1, "Same"),
            ObservedHierarchyCategory(3L, null, 1, 2, "QA/B"),
            ObservedHierarchyCategory(4L, 3L, 2, 1, "Same")
        )) as CategoryHierarchyObservation.Ready

    private fun row(g: CategoryHierarchyObservation.Ready, id: Long): HierarchyCategory =
        g.hierarchy.rows.single { it.category.id == id }

    private fun snapshot() = InventoryUiState(
        keyword = "QA", loading = false, visibleRowsScope = InventoryFilterScope("QA", null),
        launchExpiryDecision = LaunchExpiryDecision.RESOLVED, expiredDialogShown = true
    )

    private class Harness(
        initial: InventoryUiState,
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        initialRead: suspend () -> CategoryHierarchyObservation
    ) {
        var live = initial
        var allowed = true
        var reads = 0
        var applyCalls = 0
        var clearCalls = 0
        var appliedSnapshot: InventoryUiState? = null
        var applied: HierarchyFilterSelection? = null
        var reader = initialRead
        var afterApply: () -> Boolean = { true }
        var afterClear: () -> Boolean = { true }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val controller = HierarchyPickerController(scope, { live },
            read = { reads++; reader() },
            applySelection = { displayed, selection ->
                applyCalls++; appliedSnapshot = displayed; applied = selection; afterApply()
            }, clearSelection = { displayed ->
                clearCalls++; appliedSnapshot = displayed; afterClear()
            })
        fun attach(): Any {
            controller.attach()
            return requireNotNull(controller.resume())
        }
        fun entry(): HierarchyPickerEntry = HierarchyPickerEntry(live, requireNotNull(controller.currentEpoch()))
        fun open(): Boolean = controller.open(entry()) { allowed }
        suspend fun terminal(): HierarchyPickerState.Terminal = withTimeout(5_000) {
            controller.state.filterIsInstance<HierarchyPickerState.Terminal>().first()
        }
        fun finish() { controller.dispose(); scope.cancel() }
    }

    @Test fun dormantFreshEpochAndSameSnapshotNeverReadAutomatically() = runBlocking {
        val g = graph()
        val s = snapshot()
        val h = Harness(s) { g }
        val c = h.controller
        try {
            val invalid = HierarchyPickerEntry(s, Any())
            assertFalse(c.open(invalid) { true })
            assertNull(c.resume())
            val first = h.attach()
            assertSame(first, c.resume())
            val stale = h.entry()
            h.allowed = false
            assertFalse(h.open())
            h.allowed = true
            c.pause()
            assertNull(c.currentEpoch())
            assertFalse(c.open(stale) { true })
            val next = requireNotNull(c.resume())
            assertNotSame(first, next)
            assertFalse(c.open(stale) { true })
            assertEquals(0, h.reads)
            assertTrue(h.open())
            assertSame(g, h.terminal().observation)
            assertEquals(1, h.reads)
            c.dispose()
            c.attach()
            assertNull(c.resume())
            assertFalse(c.open(HierarchyPickerEntry(s, next)) { true })
            assertEquals(1, h.reads)
        } finally { h.finish() }
    }

    @Test fun openPredicateReentrantOpenThenCloseInvalidatesOriginalTicket() = runBlocking {
        val h = Harness(snapshot()) { graph() }
        val c = h.controller
        try {
            h.attach()
            var admitted = false
            val original = h.entry()
            assertFalse(c.open(original) {
                admitted = h.open()
                c.preempt()
                true
            })
            assertTrue(admitted)
            assertTrue(c.isClosed())
            assertEquals(1, h.reads)
            assertEquals(0, h.applyCalls)
            assertTrue(h.open())
            h.terminal()
            assertEquals(2, h.reads)
        } finally { h.finish() }
    }

    @Test fun loadingPublicationCanPreemptReopenBeforeOldJobAttaches() = runBlocking {
        val h = Harness(snapshot()) { graph() }
        val c = h.controller
        h.attach()
        var replaced = false
        var newAdmission = false
        var old: HierarchyPickerRequest? = null
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            c.state.collect { v ->
                if (v is HierarchyPickerState.Loading && !replaced) {
                    replaced = true
                    old = v.request
                    c.preempt()
                    newAdmission = h.open()
                }
            }
        }
        try {
            assertFalse(h.open())
            assertTrue(replaced)
            assertTrue(newAdmission)
            val ready = h.terminal()
            assertNotSame(old, ready.request)
            assertEquals(1, h.reads)
            c.close(requireNotNull(old))
            assertSame(ready, c.state.value)
        } finally { observer.cancelAndJoin(); h.finish() }
    }

    @Test fun predicateSnapshotOrEpochDriftWithoutPhaseReplacementStillRejects() = runBlocking {
        val h = Harness(snapshot()) { graph() }
        val c = h.controller
        try {
            h.attach()
            val stale = h.entry()
            assertFalse(c.open(stale) { h.live = h.live.copy(); true })
            assertEquals(0, h.reads)
            assertNotSame(stale.displayed, h.live)
            val sameSnapshot = h.entry()
            assertFalse(c.open(sameSnapshot) { c.pause(); c.resume(); true })
            assertEquals(0, h.reads)
            assertTrue(c.isClosed())
            assertTrue(h.open())
            val ready = h.terminal()
            h.live = h.live.copy(collapsedRoots = setOf(1L))
            assertFalse(c.isRenderable(ready))
            c.preemptIfIneligible()
            assertTrue(c.isClosed())
            assertEquals(0, h.applyCalls)
        } finally { h.finish() }
    }

    @Test fun canonicalRenderedRowPreservesExactPathAndRejectsForgedOrForeignGraphMember() = runBlocking {
        val g = graph()
        val h = Harness(snapshot()) { g }
        val c = h.controller
        try {
            h.attach()
            assertTrue(h.open())
            val phase = h.terminal()
            val a = row(g, 2L)
            val b = row(g, 4L)
            val equal = a.copy()
            val bound = requireNotNull(hierarchyPickerRowForRendered(phase, equal))
            assertSame(a, bound.row)
            assertNotSame(equal, bound.row)
            assertEquals(a.category.name, b.category.name)
            assertNotEquals(a.path, b.path)
            assertNull(hierarchyPickerRowForRendered(phase, a.copy(path = b.path)))
            assertFalse(c.choose(HierarchyPickerRowEntry(phase, equal)))
            assertFalse(c.choose(HierarchyPickerRowEntry(phase, row(graph(), 2L))))
            assertTrue(c.choose(bound))
            assertSame(h.live, h.appliedSnapshot)
            assertEquals(listOf(1L, 2L), requireNotNull(h.applied).rawPath.map { it.id })
            assertEquals(listOf("QA/A", "Same"), requireNotNull(h.applied).rawPath.map { it.name })
            assertEquals(1, h.applyCalls)
            assertTrue(c.isClosed())
            assertFalse(c.choose(bound))
            assertTrue(h.open())
            val newer = h.terminal()
            assertFalse(c.choose(bound))
            assertSame(newer, c.state.value)
            assertTrue(c.choose(requireNotNull(hierarchyPickerRowForRendered(newer, b))))
            assertEquals(listOf(3L, 4L), requireNotNull(h.applied).rawPath.map { it.id })
            assertEquals(2, h.applyCalls)
        } finally { h.finish() }
    }

    @Test fun closedObserverOpeningAndClosingNewPickerCannotReviveOldConsume() = runBlocking {
        val g = graph()
        val h = Harness(snapshot()) { g }
        val c = h.controller
        h.attach()
        assertTrue(h.open())
        val phase = h.terminal()
        val selected = requireNotNull(hierarchyPickerRowForRendered(phase, row(g, 2L)))
        var reentered = false
        var admitted = false
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            c.state.collect { v ->
                if (v === HierarchyPickerState.Closed && !reentered) {
                    reentered = true
                    admitted = h.open()
                    c.preempt()
                }
            }
        }
        try {
            assertFalse(c.choose(selected))
            assertTrue(reentered)
            assertTrue(admitted)
            assertTrue(c.isClosed())
            assertEquals(0, h.applyCalls)
            assertTrue(h.open())
            val fresh = h.terminal()
            assertTrue(c.choose(requireNotNull(hierarchyPickerRowForRendered(fresh, row(g, 4L)))))
            assertEquals(1, h.applyCalls)
        } finally { observer.cancelAndJoin(); h.finish() }
    }

    @Test fun actualCompetingActionAdmissionInvalidatesConsumeButRenderingCheckDoesNot() = runBlocking {
        val g = graph()
        val h = Harness(snapshot()) { g }
        val c = h.controller
        try {
            h.attach()
            assertTrue(h.open())
            val first = h.terminal()
            assertFalse(c.admitCompetingAction())
            assertTrue(c.isRenderable(first))
            var rotated = false
            val competitor = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { v ->
                    if (v === HierarchyPickerState.Closed) rotated = c.admitCompetingAction()
                }
            }
            try {
                assertFalse(c.choose(requireNotNull(hierarchyPickerRowForRendered(first, row(g, 2L)))))
                assertTrue(rotated)
                assertEquals(0, h.applyCalls)
            } finally { competitor.cancelAndJoin() }
            assertTrue(h.open())
            val second = h.terminal()
            var checked = false
            val renderer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { v ->
                    if (v === HierarchyPickerState.Closed) checked = c.isClosed() && !c.isRenderable(second)
                }
            }
            try {
                assertTrue(c.choose(requireNotNull(hierarchyPickerRowForRendered(second, row(g, 2L)))))
                assertTrue(checked)
                assertEquals(1, h.applyCalls)
            } finally { renderer.cancelAndJoin() }
        } finally { h.finish() }
    }

    @Test fun consumeClosedSnapshotPriorityAndEpochDriftRejectBeforeVM() = runBlocking {
        val g = graph()
        for (change in 0..2) {
            val h = Harness(snapshot()) { g }
            val c = h.controller
            h.attach()
            assertTrue(h.open())
            val phase = h.terminal()
            var observed = false
            val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { v ->
                    if (v === HierarchyPickerState.Closed && !observed) {
                        observed = true
                        when (change) {
                            0 -> h.live = h.live.copy()
                            1 -> h.allowed = false
                            2 -> { c.pause(); c.resume() }
                        }
                    }
                }
            }
            try {
                assertFalse(c.choose(requireNotNull(hierarchyPickerRowForRendered(phase, row(g, 2L)))))
                assertTrue(observed)
                assertEquals(0, h.applyCalls)
            } finally { watcher.cancelAndJoin(); h.finish() }
        }
    }

    @Test fun vmCallbackMayReenterNewPickerWithoutOldConsumeClosingIt() = runBlocking {
        val g = graph()
        val h = Harness(snapshot()) { g }
        val c = h.controller
        try {
            h.attach()
            assertTrue(h.open())
            val old = h.terminal()
            h.afterApply = {
                h.live = h.live.copy(keyword = "B")
                assertTrue(h.open())
                true
            }
            assertTrue(c.choose(requireNotNull(hierarchyPickerRowForRendered(old, row(g, 2L)))))
            val current = h.terminal()
            assertNotSame(old.request, current.request)
            assertEquals("B", current.request.entry.displayed.keyword)
            assertFalse(c.choose(requireNotNull(hierarchyPickerRowForRendered(old, row(g, 2L)))))
            assertSame(current, c.state.value)
            assertEquals(1, h.applyCalls)
        } finally { h.finish() }
    }

    @Test fun typedRefusalsRetryOnlyExplicitlyAndOldRequestCannotCloseNew() = runBlocking {
        val g = graph()
        for (failure in listOf(CategoryHierarchyObservation.TooMany, CategoryHierarchyObservation.TooMuchText,
            CategoryHierarchyObservation.Unsupported, CategoryHierarchyObservation.ReadFailed)) {
            val h = Harness(snapshot()) { failure }
            val c = h.controller
            try {
                h.attach()
                assertTrue(h.open())
                val refused = h.terminal()
                assertSame(failure, refused.observation)
                assertNull(hierarchyPickerRowForRendered(refused, row(g, 2L)))
                assertEquals(1, h.reads)
                h.reader = { g }
                assertTrue(c.retry(refused))
                val ready = h.terminal()
                assertNotSame(refused.request, ready.request)
                assertFalse(c.retry(refused))
                assertFalse(c.retry(ready))
                c.close(refused.request)
                assertSame(ready, c.state.value)
                assertEquals(2, h.reads)
                c.close(ready.request)
                assertTrue(c.isClosed())
                assertEquals(0, h.applyCalls)
            } finally { h.finish() }
        }
    }

    @Test fun clearOnlyExactExplicitScopeConsumesOnceEvenWhileLoading() = runBlocking {
        val g = graph()
        val selection = requireNotNull(HierarchyFilterSelection.from(row(g, 2L)))
        val h = Harness(snapshot()) { g }
        val c = h.controller
        try {
            h.attach()
            assertTrue(h.open())
            val legacy = h.terminal()
            assertFalse(c.clear(legacy))
            assertEquals(0, h.clearCalls)
            c.close(legacy.request)
            h.live = h.live.copy(hierarchySelection = selection)
            val held = CompletableDeferred<CategoryHierarchyObservation>()
            h.reader = { held.await() }
            assertTrue(h.open())
            val loading = c.state.value as HierarchyPickerState.Loading
            assertFalse(c.clear(legacy))
            assertTrue(c.clear(loading))
            assertSame(h.live, h.appliedSnapshot)
            assertFalse(c.clear(loading))
            assertTrue(c.isClosed())
            assertEquals(1, h.clearCalls)
            assertEquals(0, h.applyCalls)
            held.complete(g)
            yield()
            assertTrue(c.isClosed())
        } finally { h.finish() }
    }

    @Test fun clearConsumeAlsoRejectsReentrantCompetingAdmissionAndFreshSelectionWrapper() = runBlocking {
        val g = graph()
        val initial = snapshot().copy(hierarchySelection = requireNotNull(HierarchyFilterSelection.from(row(g, 2L))))
        val h = Harness(initial) { g }
        val c = h.controller
        try {
            h.attach()
            assertTrue(h.open())
            val phase = h.terminal()
            val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { v -> if (v === HierarchyPickerState.Closed) c.admitCompetingAction() }
            }
            try {
                assertFalse(c.clear(phase))
                assertEquals(0, h.clearCalls)
            } finally { watcher.cancelAndJoin() }
            assertTrue(h.open())
            h.afterClear = { h.live = h.live.copy(hierarchySelection = null); true }
            assertTrue(c.clear(h.terminal()))
            assertEquals(1, h.clearCalls)
            assertNull(h.live.hierarchySelection)
            assertTrue(h.open())
            val now = h.terminal()
            assertTrue(c.choose(requireNotNull(hierarchyPickerRowForRendered(now, row(g, 2L)))))
            assertEquals(initial.hierarchySelection, h.applied)
            assertNotSame(initial.hierarchySelection, h.applied)
            assertEquals(1, h.applyCalls)
        } finally { h.finish() }
    }

    @Test fun heldCancelledOldReadCannotPublishOrCloseNewRequest() = runBlocking {
        val g = graph()
        val oldFinish = CompletableDeferred<CategoryHierarchyObservation>()
        val oldEntered = CompletableDeferred<Unit>()
        val oldDone = CompletableDeferred<Unit>()
        val newerFinish = CompletableDeferred<CategoryHierarchyObservation>()
        val h = Harness(snapshot()) {
            oldEntered.complete(Unit)
            try { withContext(NonCancellable) { oldFinish.await() } }
            finally { oldDone.complete(Unit) }
        }
        val c = h.controller
        try {
            h.attach()
            assertTrue(h.open())
            val old = c.state.value as HierarchyPickerState.Loading
            withTimeout(5_000) { oldEntered.await() }
            c.close(old.request)
            h.reader = { newerFinish.await() }
            assertTrue(h.open())
            val current = c.state.value as HierarchyPickerState.Loading
            oldFinish.complete(g)
            withTimeout(5_000) { oldDone.await() }
            yield()
            assertSame(current, c.state.value)
            c.close(old.request)
            assertSame(current, c.state.value)
            newerFinish.complete(g)
            val terminal = h.terminal()
            assertSame(current.request, terminal.request)
            assertEquals(2, h.reads)
            assertEquals(0, h.applyCalls)
        } finally { oldFinish.complete(g); newerFinish.complete(g); h.finish() }
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val pending = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            pending.addLast(block)
        }
        fun hasPending(): Boolean = pending.isNotEmpty()
        fun drain() {
            repeat(100) {
                val next = pending.removeFirstOrNull() ?: return
                next.run()
            }
            error("synthetic dispatcher did not settle")
        }
    }

    @Test fun queuedJobRechecksSnapshotAndPriorityBeforeActualReadWithoutExplicitPreempt() = runBlocking {
        val g = graph()
        for (drift in 0..1) {
            val queue = QueuedDispatcher()
            val h = Harness(snapshot(), queue) { g }
            val c = h.controller
            try {
                h.attach()
                assertTrue(h.open())
                assertTrue(c.state.value is HierarchyPickerState.Loading)
                assertEquals(0, h.reads)
                if (drift == 0) h.live = h.live.copy() else h.allowed = false
                // No explicit preempt or collector. The queued body itself
                // must refuse the old read and only close its own phase.
                queue.drain()
                assertTrue(c.isClosed())
                assertEquals(0, h.reads)
                h.allowed = true
                assertTrue(h.open())
                assertEquals(0, h.reads)
                queue.drain()
                assertSame(g, h.terminal().observation)
                assertEquals(1, h.reads)
                assertEquals(0, h.applyCalls)
            } finally { h.finish(); queue.drain() }
        }
    }

    @Test fun cancelledBeforeQueuedBodyNeverReadsOrAdmitsAndMainOwnerDisposalCloses() = runBlocking {
        val queue = QueuedDispatcher()
        val g = graph()
        val h = Harness(snapshot(), queue) { g }
        val c = h.controller
        try {
            h.attach()
            val old = h.entry()
            assertTrue(h.open())
            val loading = c.state.value as HierarchyPickerState.Loading
            assertTrue(queue.hasPending())
            assertEquals(0, h.reads)
            // Cancel while the body is still queued, not from inside read().
            h.scope.cancel()
            assertEquals(0, h.reads)
            assertFalse(c.isRenderable(loading))
            assertFalse(c.open(old) { true })
            assertNull(c.resume())
            queue.drain()
            assertEquals(0, h.reads)
            assertFalse(c.isRenderable(loading))
            assertFalse(c.open(old) { true })
            // Owner lifecycle teardown is explicit even if no coroutine body
            // executed and thus no in-body cancellation cleanup ran.
            c.dispose()
            assertTrue(c.isClosed())
            c.close(loading.request)
            assertTrue(c.isClosed())
            c.attach()
            assertNull(c.resume())
            assertFalse(c.open(old) { true })
            queue.drain()
            assertEquals(0, h.reads)
            assertEquals(0, h.applyCalls)
            assertEquals(0, h.clearCalls)
            assertTrue(c.isClosed())
        } finally { h.finish(); queue.drain() }
    }

    @Test fun noncooperativeOrdinaryThrowAfterScopeCancellationClosesOwnLoadingWithoutFailurePublication() = runBlocking {
        val entered = CompletableDeferred<Continuation<Unit>>()
        var didThrow = false
        val h = Harness(snapshot()) {
            // Deliberately noncancellable suspension: resume after parent
            // cancellation and throw an ordinary exception rather than CE.
            suspendCoroutine<Unit> { entered.complete(it) }
            didThrow = true
            throw IllegalStateException("synthetic noncooperative failure")
        }
        val c = h.controller
        var terminalSeen = false
        val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            c.state.collect { if (it is HierarchyPickerState.Terminal) terminalSeen = true }
        }
        var continuation: Continuation<Unit>? = null
        try {
            h.attach()
            assertTrue(h.open())
            val loading = c.state.value as HierarchyPickerState.Loading
            continuation = withTimeout(5_000) { entered.await() }
            h.scope.cancel()
            assertSame(loading, c.state.value)
            val release = requireNotNull(continuation)
            continuation = null
            release.resume(Unit)
            withTimeout(5_000) { c.state.first { it === HierarchyPickerState.Closed } }
            assertTrue(didThrow)
            assertFalse(terminalSeen)
            assertEquals(1, h.reads)
            assertEquals(0, h.applyCalls)
        } finally {
            continuation?.resume(Unit)
            observer.cancelAndJoin()
            h.finish()
        }
    }

    @Test fun localCancellationClosesAndOrdinaryExceptionIsTypedWithoutAutoRetry() = runBlocking {
        val g = graph()
        val h = Harness(snapshot()) { throw CancellationException("synthetic") }
        val c = h.controller
        try {
            h.attach()
            h.open()
            assertTrue(c.isClosed())
            assertEquals(1, h.reads)
            h.reader = { throw IllegalStateException("synthetic private detail") }
            assertTrue(h.open())
            val failed = h.terminal()
            assertSame(CategoryHierarchyObservation.ReadFailed, failed.observation)
            assertEquals(2, h.reads)
            h.reader = { g }
            assertTrue(c.retry(failed))
            assertSame(g, h.terminal().observation)
            assertEquals(3, h.reads)
            assertEquals(0, h.applyCalls)
            h.scope.cancel()
            assertFalse(c.isRenderable(c.state.value as HierarchyPickerState.Terminal))
        } finally { h.finish() }
    }
}
