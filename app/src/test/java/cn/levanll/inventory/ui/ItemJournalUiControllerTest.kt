package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory
import cn.levanll.inventory.domain.ItemJournalObservation
import cn.levanll.inventory.domain.JournalCurrentItem
import cn.levanll.inventory.domain.JournalNumber
import cn.levanll.inventory.domain.JournalWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ItemJournalUiControllerTest {
    private fun row(id: Long, qty: Double = 1.0) = ItemWithCategory(
        id = id, name = "Synthetic", spec = "Same", unit = "件", barcode = null, categoryId = 2L,
        quantity = qty, lowThreshold = 0.0, imageUri = null, note = null, createdAt = 0, updatedAt = 0,
        catL1 = "A", catL2 = "B", catL3 = null, catL1Id = 1L, catL2Id = 2L,
        expiryEnabled = false, productionDate = null, shelfLifeDays = null, expiryAt = null, daysLeft = null
    )

    private fun snapshot() = InventoryUiState(
        items = listOf(row(1), row(2)), usedUp = listOf(row(3, 0.0)), usedUpExpanded = true,
        loading = false, visibleRowsScope = InventoryFilterScope("", null)
    )

    private val fixtureEpoch = Any()

    private fun entry(s: InventoryUiState, id: Long = 1, epoch: Any = fixtureEpoch): ItemJournalEntry =
        requireNotNull(journalEntryForRenderedRow(s, s.items.single { it.id == id }, JournalRowSource.ACTIVE, epoch))

    private fun entryFor(c: ItemJournalUiController, s: InventoryUiState, id: Long = 1): ItemJournalEntry =
        entry(s, id, requireNotNull(c.currentEpoch()))

    private fun result(id: Long) = ItemJournalObservation.Ready(
        JournalCurrentItem(id, "Synthetic", "Same", "g", JournalNumber.Integer(1)),
        JournalWindow(emptyList(), false)
    )

    @Test fun exactSnapshotMembershipAndVisibleGroupOwnOnlyRenderedRow() {
        val s = snapshot()
        val oldEqual = s.items.first().copy()
        val e = requireNotNull(journalEntryForRenderedRow(s, oldEqual, JournalRowSource.ACTIVE, fixtureEpoch))
        assertSame(s.items.first(), e.row) // cache-compatible capture, not late lookup
        assertNotSame(oldEqual, e.row)
        assertTrue(ownsJournalEntry(e, s))
        assertFalse(ownsJournalEntry(ItemJournalEntry(s, oldEqual, JournalRowSource.ACTIVE, fixtureEpoch), s))
        assertFalse(ownsJournalEntry(e, s.copy()))
        assertNull(journalEntryForRenderedRow(s, oldEqual.copy(name = "Other"), JournalRowSource.ACTIVE, fixtureEpoch))
        assertNull(journalEntryForRenderedRow(s, s.usedUp.first(), JournalRowSource.ACTIVE, fixtureEpoch))
        val duplicate = s.copy(items = s.items + s.items.first().copy())
        assertNull(journalEntryForRenderedRow(duplicate, duplicate.items.first(), JournalRowSource.ACTIVE, fixtureEpoch))
        val both = s.copy(usedUp = s.usedUp + s.items.first())
        assertFalse(ownsJournalEntry(entry(both), both))
        for (hidden in listOf(s.copy(loading = true), s.copy(filterLoadFailed = true),
            s.copy(keyword = "other"), s.copy(collapsedRoots = setOf(1L)), s.copy(collapsedRoots = setOf(2L)))) {
            assertFalse(ownsJournalEntry(entry(hidden), hidden))
        }
        val used = requireNotNull(journalEntryForRenderedRow(s, s.usedUp.first(), JournalRowSource.USED_UP, fixtureEpoch))
        assertTrue(ownsJournalEntry(used, s))
        val folded = s.copy(usedUpExpanded = false)
        assertFalse(ownsJournalEntry(ItemJournalEntry(folded, folded.usedUp.first(), JournalRowSource.USED_UP, fixtureEpoch), folded))
    }

    @Test fun duplicateAdmissionAndFreshPriorityRejectOldSnapshotEvenAfterSameFilterReturns() = runBlocking {
        withTimeout(5_000) {
            var live = snapshot()
            var old = entry(live)
            var allowed = false
            val entered = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<ItemJournalObservation>()
            var calls = 0
            val c = ItemJournalUiController(this, { calls++; entered.complete(Unit); finish.await() }, { live }, { allowed })
            c.open(old)
            assertTrue(c.isClosed())
            c.attach()
            c.resume()
            old = entryFor(c, live)
            c.open(old)
            assertTrue(c.isClosed())
            allowed = true
            c.open(old)
            val loading = c.state.value as ItemJournalUiState.Loading
            c.open(old)
            assertSame(loading, c.state.value)
            entered.await()
            assertEquals(1, calls)
            live = live.copy(keyword = "other")
            live = old.displayed.copy()
            assertEquals(old.displayed, live)
            assertNotSame(old.displayed, live)
            assertFalse(c.isRenderable(loading))
            finish.complete(result(1))
            yield()
            assertTrue(c.isClosed())
            c.open(old)
            assertTrue(c.isClosed())
            assertEquals(1, calls)
            c.dispose()
        }
    }

    @Test fun lateOldReadAndCloseCannotOwnNewItemOrRereadGeneration() = runBlocking {
        withTimeout(5_000) {
            val s = snapshot()
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val a = CompletableDeferred<ItemJournalObservation>()
            val b = CompletableDeferred<ItemJournalObservation>()
            val enteredA = CompletableDeferred<Unit>()
            val enteredB = CompletableDeferred<Unit>()
            var calls = 0
            val c = ItemJournalUiController(scope, { id ->
                when (++calls) {
                    1 -> { assertEquals(1L, id); enteredA.complete(Unit); withContext(NonCancellable) { a.await() } }
                    2 -> { assertEquals(2L, id); enteredB.complete(Unit); b.await() }
                    else -> result(id)
                }
            }, { s }, { true })
            c.attach()
            c.resume()
            try {
                c.open(entryFor(c, s, 1))
                val first = c.state.value as ItemJournalUiState.Loading
                enteredA.await()
                c.close(first.request)
                c.open(entryFor(c, s, 2))
                val second = c.state.value as ItemJournalUiState.Loading
                enteredB.await()
                a.complete(result(1))
                yield()
                c.close(first.request)
                assertSame(second, c.state.value)
                b.complete(result(2))
                yield()
                val terminal = c.state.value as ItemJournalUiState.Terminal
                assertEquals(result(2), terminal.result)
                c.reread(terminal)
                val next = c.state.value as ItemJournalUiState.Loading
                assertNotSame(terminal.request, next.request)
                c.reread(terminal)
                c.close(terminal.request)
                assertSame(next, c.state.value)
                yield()
                assertSame(next.request, (c.state.value as ItemJournalUiState.Terminal).request)
                assertEquals(3, calls)
                c.close(next.request)
            } finally {
                a.complete(result(1)); b.complete(result(2)); c.dispose(); scope.cancel()
            }
        }
    }

    @Test fun delayedFailureAndHigherPriorityPreemptDoNotPublishOrReopen() = runBlocking {
        withTimeout(5_000) {
            val s = snapshot()
            val entered = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            var allows = true
            var calls = 0
            val c = ItemJournalUiController(scope, {
                if (++calls == 1) {
                    entered.complete(Unit)
                    withContext(NonCancellable) { finish.await() }
                    throw IllegalStateException("synthetic")
                }
                result(it)
            }, { s }, { allows })
            c.attach()
            c.resume()
            try {
                c.open(entryFor(c, s))
                val old = c.state.value as ItemJournalUiState.Loading
                entered.await()
                allows = false
                assertFalse(c.isRenderable(old))
                c.preemptIfIneligible()
                assertTrue(c.isClosed())
                c.open(entryFor(c, s, 2))
                assertTrue(c.isClosed())
                allows = true
                c.open(entryFor(c, s, 2))
                yield()
                val fresh = c.state.value as ItemJournalUiState.Terminal
                finish.complete(Unit)
                yield()
                assertSame(fresh, c.state.value)
                c.close(old.request)
                assertSame(fresh, c.state.value)
                c.close(fresh.request)
            } finally { finish.complete(Unit); c.dispose(); scope.cancel() }
        }
    }

    @Test fun unsupportedWrongIdAndReadFailureAreExplicitAndRereadIsNotAutomatic() = runBlocking {
        withTimeout(5_000) {
            val s = snapshot()
            var calls = 0
            val c = ItemJournalUiController(this, {
                when (++calls) {
                    1 -> result(2) // wrong target cannot show another item
                    2 -> throw IllegalStateException("synthetic")
                    3 -> ItemJournalObservation.Unsupported
                    4 -> ItemJournalObservation.DeletedItem
                    else -> result(it)
                }
            }, { s }, { true })
            c.attach()
            c.resume()
            c.open(entryFor(c, s))
            yield()
            val wrong = c.state.value as ItemJournalUiState.Terminal
            assertSame(ItemJournalObservation.Unsupported, wrong.result)
            yield()
            assertEquals(1, calls)
            c.reread(wrong)
            yield()
            val failed = c.state.value as ItemJournalUiState.Terminal
            assertSame(ItemJournalObservation.ReadFailed, failed.result)
            c.reread(failed)
            yield()
            val malformed = c.state.value as ItemJournalUiState.Terminal
            assertSame(ItemJournalObservation.Unsupported, malformed.result)
            c.reread(malformed)
            yield()
            val deleted = c.state.value as ItemJournalUiState.Terminal
            assertSame(ItemJournalObservation.DeletedItem, deleted.result)
            c.reread(deleted)
            yield()
            assertEquals(4, calls)
            assertSame(deleted, c.state.value)
            c.close(deleted.request)
        }
    }

    @Test fun localCancellationAndDisposedLifetimeCannotProduceReady() = runBlocking {
        withTimeout(5_000) {
            val s = snapshot()
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val wait = CompletableDeferred<ItemJournalObservation>()
            val entered = CompletableDeferred<Unit>()
            var calls = 0
            val c = ItemJournalUiController(scope, {
                if (++calls == 1) throw CancellationException("synthetic")
                entered.complete(Unit)
                withContext(NonCancellable) { wait.await() }
            }, { s }, { true })
            c.attach()
            c.resume()
            try {
                c.open(entryFor(c, s))
                yield()
                assertTrue(c.isClosed())
                c.open(entryFor(c, s))
                entered.await()
                c.dispose()
                c.attach()
                assertNull(c.resume())
                c.open(entry(s, 2))
                assertTrue(c.isClosed())
                wait.complete(result(1))
                yield()
                assertTrue(c.isClosed())
                assertEquals(2, calls)
            } finally { wait.complete(result(1)); c.dispose(); scope.cancel() }
        }
    }

    @Test fun pausedEpochRejectsOldRenderedEntryAndLateReadAfterResumeWithSameSnapshot() = runBlocking {
        withTimeout(5_000) {
            val s = snapshot()
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val a = CompletableDeferred<ItemJournalObservation>()
            val b = CompletableDeferred<ItemJournalObservation>()
            val enteredA = CompletableDeferred<Unit>()
            val enteredB = CompletableDeferred<Unit>()
            var calls = 0
            val c = ItemJournalUiController(scope, { id ->
                assertEquals(1L, id)
                if (++calls == 1) {
                    enteredA.complete(Unit)
                    withContext(NonCancellable) { a.await() }
                } else {
                    enteredB.complete(Unit)
                    b.await()
                }
            }, { s }, { true })
            c.attach()
            val oldEpoch = requireNotNull(c.resume())
            assertSame(oldEpoch, c.resume())
            val staleEntry = entry(s, 1, oldEpoch)
            try {
                c.open(staleEntry)
                val old = c.state.value as ItemJournalUiState.Loading
                enteredA.await()
                c.pause()
                assertNull(c.currentEpoch())
                assertTrue(c.isClosed())
                c.open(staleEntry)
                assertTrue(c.isClosed())
                val newEpoch = requireNotNull(c.resume())
                assertNotSame(oldEpoch, newEpoch)
                c.open(staleEntry) // exact same VM snapshot and row, old lifecycle owner
                assertTrue(c.isClosed())
                assertFalse(c.isRenderable(old))
                val freshEntry = entry(s, 1, newEpoch)
                assertSame(staleEntry.displayed, freshEntry.displayed)
                assertSame(staleEntry.row, freshEntry.row)
                c.open(freshEntry)
                val fresh = c.state.value as ItemJournalUiState.Loading
                enteredB.await()
                a.complete(result(1))
                yield()
                c.close(old.request)
                assertSame(fresh, c.state.value)
                assertEquals(2, calls)
                b.complete(result(1))
                yield()
                val terminal = c.state.value as ItemJournalUiState.Terminal
                assertSame(fresh.request, terminal.request)
                assertEquals(result(1), terminal.result)
                c.close(fresh.request)
            } finally { a.complete(result(1)); b.complete(result(1)); c.dispose(); scope.cancel() }
        }
    }

    @Test fun synchronousLoadingObserverCannotAttachOldJobOverReplacement() = runBlocking {
        withTimeout(5_000) {
            val s = snapshot()
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val finish = CompletableDeferred<ItemJournalObservation>()
            var calls = 0
            var old: ItemJournalRequest? = null
            val c = ItemJournalUiController(scope, { calls++; finish.await() }, { s }, { true })
            c.attach()
            c.resume()
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { state ->
                    if (state is ItemJournalUiState.Loading && old == null) {
                        old = state.request
                        c.close(state.request)
                        c.open(entryFor(c, s, 2))
                    }
                }
            }
            try {
                c.open(entryFor(c, s))
                val replacement = c.state.value as ItemJournalUiState.Loading
                assertNotNull(old)
                assertNotSame(old, replacement.request)
                yield()
                assertEquals(1, calls)
                finish.complete(result(2))
                yield()
                val terminal = c.state.value as ItemJournalUiState.Terminal
                assertSame(replacement.request, terminal.request)
                assertEquals(result(2), terminal.result)
            } finally { finish.complete(result(2)); observer.cancel(); c.dispose(); scope.cancel() }
        }
    }

    @Test fun synchronousClosedObserverKeepsNewJobAndAdmissionReentryCannotReviveOldOpen() = runBlocking {
        withTimeout(5_000) {
            val s = snapshot()
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val one = CompletableDeferred<ItemJournalObservation>()
            val two = CompletableDeferred<ItemJournalObservation>()
            val entered = CompletableDeferred<Unit>()
            var calls = 0
            var reopen = false
            val c = ItemJournalUiController(scope, {
                if (++calls == 1) { entered.complete(Unit); one.await() } else two.await()
            }, { s }, { true })
            c.attach()
            c.resume()
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { state ->
                    if (state === ItemJournalUiState.Closed && reopen) {
                        reopen = false
                        c.open(entryFor(c, s, 2))
                    }
                }
            }
            try {
                c.open(entryFor(c, s))
                entered.await()
                reopen = true
                c.preempt()
                val newer = c.state.value as ItemJournalUiState.Loading
                yield()
                assertEquals(2, calls)
                two.complete(result(2))
                yield()
                assertSame(newer.request, (c.state.value as ItemJournalUiState.Terminal).request)
            } finally { one.complete(result(1)); two.complete(result(2)); observer.cancel(); c.dispose(); scope.cancel() }

            lateinit var reentrant: ItemJournalUiController
            var inject = true
            var started = 0
            reentrant = ItemJournalUiController(this, { started++; result(it) }, { s }, {
                if (inject) {
                    inject = false
                    reentrant.open(entryFor(reentrant, s, 2))
                    reentrant.preempt()
                }
                true
            })
            reentrant.attach()
            reentrant.resume()
            reentrant.open(entryFor(reentrant, s))
            yield()
            assertTrue(reentrant.isClosed())
            assertEquals(0, started)
            reentrant.dispose()
        }
    }
}
