package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.StocktakeCategory
import cn.levanll.inventory.domain.StocktakeObservation
import cn.levanll.inventory.domain.StocktakeRow
import cn.levanll.inventory.domain.StocktakeSnapshot
import cn.levanll.inventory.domain.StocktakeState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class StocktakeChecklistControllerTest {
    private fun observation(id: Long) = StocktakeObservation.Ready(requireNotNull(
        StocktakeSnapshot.fromOrderedRows(listOf(
            StocktakeRow(id, StocktakeCategory(null, emptyList()), "Fixture", "", "件",
                0L, 1000L, 1000L, null)
        ))
    ))

    @Test fun detachedNonCancellableReadCannotReplaceNewOwnerOrMarkIt() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val first = CompletableDeferred<StocktakeObservation>()
        val second = CompletableDeferred<StocktakeObservation>()
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val firstReturned = CompletableDeferred<Unit>()
        var calls = 0
        val controller = StocktakeChecklistController(scope, {
            val lane = ++calls
            val selected = if (lane == 1) first else second
            if (lane == 1) firstStarted.complete(Unit) else secondStarted.complete(Unit)
            withContext(NonCancellable) {
                selected.await().also { if (lane == 1) firstReturned.complete(Unit) }
            }
        }) { true }
        try {
            val oldIdle = controller.state.value
            controller.read(oldIdle)
            withTimeout(2000) { firstStarted.await() }
            assertEquals(1, calls)
            assertTrue(controller.state.value is StocktakeState.Loading)
            controller.preempt()
            val newIdle = controller.state.value
            controller.read(oldIdle)
            assertSame(newIdle, controller.state.value)
            controller.read(newIdle)
            withTimeout(2000) { secondStarted.await() }
            assertEquals(2, calls)
            first.complete(observation(1L))
            withTimeout(2000) { firstReturned.await() }
            yield()
            assertTrue(controller.state.value is StocktakeState.Loading)
            second.complete(observation(2L))
            val ready = withTimeout(2000) { controller.state.first { it is StocktakeState.Ready } } as StocktakeState.Ready
            assertEquals(2L, ready.visibleRows.single().id)
            controller.mark(ready, ready.visibleRows.single(), true)
            val checked = controller.state.value as StocktakeState.Ready
            assertEquals(setOf(2L), checked.reviewed)
            controller.mark(ready, ready.visibleRows.single(), false)
            assertSame(checked, controller.state.value)
        } finally {
            first.complete(observation(1L))
            second.complete(observation(2L))
            controller.dispose()
            scope.cancel()
        }
    }

    @Test fun blockingGateAndRouteExitRetireMarksBeforeLaterAdmission() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        var allowed = true
        val controller = StocktakeChecklistController(scope, { observation(1L) }) { allowed }
        try {
            controller.read(controller.state.value)
            val ready = withTimeout(2000) { controller.state.first { it is StocktakeState.Ready } } as StocktakeState.Ready
            controller.mark(ready, ready.visibleRows.single(), true)
            val checked = controller.state.value as StocktakeState.Ready
            allowed = false
            controller.mark(checked, checked.visibleRows.single(), false)
            assertTrue(controller.state.value is StocktakeState.Idle)
            allowed = true
            controller.read(controller.state.value)
            val new = withTimeout(2000) { controller.state.first { it is StocktakeState.Ready } } as StocktakeState.Ready
            assertTrue(new.reviewed.isEmpty())
            controller.dispose()
            controller.mark(new, new.visibleRows.single(), true)
            controller.read(controller.state.value)
            assertTrue(controller.state.value is StocktakeState.Idle)
        } finally { controller.dispose(); scope.cancel() }
    }

    @Test fun stocktakeChildOwnsExactRouteAndRetiresSettingsUpdateRoot() {
        val routes = RemovedSettingsRoutes()
        val original = routes.page.value as RemovedSettingsPage.Root
        val gate = UpdateSettingsRouteGate()
        val parent = Any()
        val foreground = Any()
        gate.attachParent(parent)
        val lease = requireNotNull(gate.attachRoot(parent, foreground, routes, original))
        assertTrue(gate.current(lease, foreground))
        val first = requireNotNull(routes.openStocktake(original) { true })
        assertFalse(gate.current(lease, foreground))
        assertNull(routes.openStocktake(original) { true })
        assertTrue(routes.close(first))
        val replacementRoot = routes.page.value as RemovedSettingsPage.Root
        assertNotSame(original, replacementRoot)
        val second = requireNotNull(routes.openStocktake(replacementRoot) { true })
        assertFalse(routes.close(first))
        assertTrue(routes.isCurrent(second))
        routes.dispose()
        assertFalse(routes.close(second))
    }
}
