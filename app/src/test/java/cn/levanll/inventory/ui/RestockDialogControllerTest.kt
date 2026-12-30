package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.RestockLevel
import cn.levanll.inventory.domain.RestockNeed
import cn.levanll.inventory.domain.RestockObservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class RestockDialogControllerTest {
    private fun need(id: Long) = RestockObservation.Ready(listOf(
        RestockNeed(id, "QA", "", "件", 0, 100, 100, RestockLevel.DEPLETED)
    ))

    @Test fun priorityKeepsExistingCountDeleteAndExpiryDecisions() {
        for (count in listOf(false, true)) for (zero in listOf(false, true))
            for (used in listOf(false, true)) for (expired in listOf(false, true)) {
                val expected = when {
                    count -> InventoryModalPriority.COUNT
                    zero -> InventoryModalPriority.ZERO_DELETE
                    used -> InventoryModalPriority.USED_DELETE
                    expired -> InventoryModalPriority.EXPIRED
                    else -> InventoryModalPriority.NONE
                }
                assertEquals(expected, inventoryModalPriority(count, zero, used, expired))
            }
    }

    @Test fun delayedOldReadAndCallbackCannotOwnNewDialog() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val a = CompletableDeferred<RestockObservation>()
            val b = CompletableDeferred<RestockObservation>()
            val enteredA = CompletableDeferred<Unit>()
            val enteredB = CompletableDeferred<Unit>()
            var calls = 0
            val c = RestockDialogController(scope, {
                if (++calls == 1) {
                    enteredA.complete(Unit)
                    withContext(NonCancellable) { a.await() }
                } else {
                    enteredB.complete(Unit)
                    b.await()
                }
            }, { true })
            try {
                c.open()
                val first = c.state.value as RestockDialogState.Loading
                enteredA.await()
                c.close(first.owner)
                c.open()
                val second = c.state.value as RestockDialogState.Loading
                enteredB.await()
                assertNotSame(first.owner, second.owner)
                a.complete(need(1))
                yield()
                assertSame(second, c.state.value)
                c.close(first.owner)
                assertSame(second, c.state.value)
                b.complete(need(2))
                yield()
                val terminal = c.state.value as RestockDialogState.Terminal
                assertEquals(need(2), terminal.result)
                c.close(first.owner)
                assertSame(terminal, c.state.value)
                c.close(second.owner)
                assertTrue(c.isClosed())
            } finally {
                a.complete(need(1)); b.complete(need(2))
                c.dispose(); scope.cancel()
            }
        }
    }

    @Test fun refreshClearsOldRowsAndRequiresExactTerminalWithoutAutoRetry() = runBlocking {
        withTimeout(5_000) {
            val next = CompletableDeferred<RestockObservation>()
            var calls = 0
            val c = RestockDialogController(this, {
                if (++calls == 1) RestockObservation.ReadFailed else next.await()
            }, { true })
            c.open()
            yield()
            val failed = c.state.value as RestockDialogState.Terminal
            assertSame(RestockObservation.ReadFailed, failed.result)
            yield()
            assertEquals(1, calls)
            c.refresh(failed)
            val loading = c.state.value as RestockDialogState.Loading
            assertSame(failed.owner, loading.owner)
            c.refresh(failed) // old callback cannot launch a duplicate or restore old rows
            c.open()
            assertSame(loading, c.state.value)
            yield()
            assertEquals(2, calls)
            next.complete(RestockObservation.Ready(emptyList()))
            yield()
            val empty = c.state.value as RestockDialogState.Terminal
            assertEquals(RestockObservation.Ready(emptyList()), empty.result)
            c.refresh(failed)
            assertSame(empty, c.state.value)
            c.close(loading.owner)
            assertTrue(c.isClosed())
        }
    }

    @Test fun freshPriorityRefusesOpenAndPreemptsBeforeDelayedPublication() = runBlocking {
        withTimeout(5_000) {
            val wait = CompletableDeferred<RestockObservation>()
            var priority = InventoryModalPriority.EXPIRED
            var calls = 0
            val c = RestockDialogController(this, {
                calls++
                if (calls == 1) wait.await() else RestockObservation.Ready(emptyList())
            }, { priority == InventoryModalPriority.NONE })
            c.open()
            assertTrue(c.isClosed())
            assertEquals(0, calls)
            priority = InventoryModalPriority.NONE
            c.open()
            yield()
            val old = c.state.value as RestockDialogState.Loading
            priority = InventoryModalPriority.ZERO_DELETE
            // Simulate the VM decision arriving before the Compose observer.
            wait.complete(need(1))
            yield()
            assertTrue(c.isClosed())
            c.open()
            assertTrue(c.isClosed())
            assertEquals(1, calls)
            priority = InventoryModalPriority.NONE
            c.open()
            yield()
            val fresh = c.state.value as RestockDialogState.Terminal
            c.close(old.owner)
            assertSame(fresh, c.state.value)
            priority = InventoryModalPriority.EXPIRED
            c.refresh(fresh)
            assertTrue(c.isClosed())
            assertEquals(2, calls)
        }
    }

    @Test fun synchronousPreemptionRejectsOldCallbacksAndDoesNotReopen() = runBlocking {
        withTimeout(5_000) {
            val wait = CompletableDeferred<RestockObservation>()
            var calls = 0
            var blocked = false
            val c = RestockDialogController(this, {
                calls++
                wait.await()
            }, { !blocked })
            c.open()
            yield()
            val old = c.state.value as RestockDialogState.Loading
            c.preempt() // authorized existing async stock callback immediately before pendingDelete
            blocked = true
            wait.complete(need(8))
            yield()
            assertTrue(c.isClosed())
            c.open()
            assertTrue(c.isClosed())
            assertEquals(1, calls)
            blocked = false
            c.open()
            yield()
            val new = c.state.value as RestockDialogState.Terminal
            assertNotSame(old.owner, new.owner)
            c.close(old.owner)
            assertSame(new, c.state.value)
            c.close(new.owner)
        }
    }

    @Test fun activeOperationCancellationAndExpectedFailuresAreRetryableNotEmpty() = runBlocking {
        withTimeout(5_000) {
            var calls = 0
            val outcomes = listOf(RestockObservation.TooManyConfigured, RestockObservation.TooMuchText,
                RestockObservation.Unsupported, RestockObservation.ReadFailed, need(9))
            val c = RestockDialogController(this, {
                when (val index = calls++) {
                    0 -> throw CancellationException("synthetic local operation")
                    1 -> throw IllegalStateException("synthetic private detail")
                    else -> outcomes[index - 2]
                }
            }, { true })
            c.open()
            yield()
            assertSame(RestockObservation.ReadFailed, (c.state.value as RestockDialogState.Terminal).result)
            c.refresh(c.state.value as RestockDialogState.Terminal)
            yield()
            assertSame(RestockObservation.ReadFailed, (c.state.value as RestockDialogState.Terminal).result)
            for (expected in outcomes) {
                c.refresh(c.state.value as RestockDialogState.Terminal)
                yield()
                val actual = c.state.value as RestockDialogState.Terminal
                assertEquals(expected, actual.result)
            }
            c.close((c.state.value as RestockDialogState.Terminal).owner)
        }
    }

    @Test fun disposalCancelsReadAndDetachedScopeCannotPublishEvenAfterLateCompletion() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val wait = CompletableDeferred<RestockObservation>()
            val entered = CompletableDeferred<Unit>()
            val c = RestockDialogController(scope, {
                entered.complete(Unit)
                withContext(NonCancellable) { wait.await() }
            }, { true })
            try {
                c.open()
                entered.await()
                c.dispose()
                scope.cancel()
                wait.complete(need(7))
                yield()
                assertTrue(c.isClosed())
                c.open()
                assertTrue(c.isClosed())
            } finally {
                wait.complete(need(7))
                c.dispose(); scope.cancel()
            }
        }
    }

    @Test fun reentrantLoadingObserverCannotAttachStaleRequestOverReplacement() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val completion = CompletableDeferred<RestockObservation>()
            var calls = 0
            var oldOwner: Any? = null
            val c = RestockDialogController(scope, { calls++; completion.await() }, { true })
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { state ->
                    if (state is RestockDialogState.Loading && oldOwner == null) {
                        oldOwner = state.owner
                        c.close(state.owner)
                        c.open()
                    }
                }
            }
            try {
                c.open()
                assertNotNull("observer must run synchronously during Loading publication", oldOwner)
                val replacement = c.state.value as RestockDialogState.Loading
                assertNotSame(oldOwner, replacement.owner)
                yield()
                assertEquals("stale outer request never starts", 1, calls)
                completion.complete(need(10))
                yield()
                val result = c.state.value as RestockDialogState.Terminal
                assertSame(replacement.owner, result.owner)
                assertEquals(need(10), result.result)
            } finally {
                completion.complete(need(10)); observer.cancel(); c.dispose(); scope.cancel()
            }
        }
    }

    @Test fun reentrantClosedObserverKeepsNewOwnerJobAndCancelsOnlyOld() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val entered = CompletableDeferred<Unit>()
            val second = CompletableDeferred<RestockObservation>()
            var oldCancelled = false
            var calls = 0
            val c = RestockDialogController(scope, {
                if (++calls == 1) suspendCancellableCoroutine<RestockObservation> { continuation ->
                    continuation.invokeOnCancellation { oldCancelled = true }
                    entered.complete(Unit)
                } else second.await()
            }, { true })
            var reopen = false
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { state ->
                    if (reopen && state === RestockDialogState.Closed) {
                        reopen = false
                        c.open()
                    }
                }
            }
            try {
                c.open()
                entered.await()
                val old = c.state.value as RestockDialogState.Loading
                reopen = true
                c.close(old.owner)
                assertFalse("observer must synchronously reopen from Closed", reopen)
                assertTrue("old, not replacement, is cancelled", oldCancelled)
                val replacement = c.state.value as RestockDialogState.Loading
                assertNotSame(old.owner, replacement.owner)
                yield()
                assertEquals(2, calls)
                second.complete(need(11))
                yield()
                val result = c.state.value as RestockDialogState.Terminal
                assertSame(replacement.owner, result.owner)
                assertEquals(need(11), result.result)
            } finally {
                second.complete(need(11)); observer.cancel(); c.dispose(); scope.cancel()
            }
        }
    }

    @Test fun reentrantCancellationHandlerCanOpenNewOwnerWithoutBeingOverwritten() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val entered = CompletableDeferred<Unit>()
            val second = CompletableDeferred<RestockObservation>()
            var calls = 0
            var reopened = false
            lateinit var c: RestockDialogController
            c = RestockDialogController(scope, {
                if (++calls == 1) suspendCancellableCoroutine<RestockObservation> { continuation ->
                    continuation.invokeOnCancellation {
                        reopened = true
                        c.open()
                    }
                    entered.complete(Unit)
                } else second.await()
            }, { true })
            try {
                c.open()
                entered.await()
                val old = c.state.value as RestockDialogState.Loading
                c.close(old.owner)
                assertTrue("old cancellation handler reentered synchronously", reopened)
                val replacement = c.state.value as RestockDialogState.Loading
                assertNotSame(old.owner, replacement.owner)
                yield()
                assertEquals(2, calls)
                second.complete(need(12))
                yield()
                val result = c.state.value as RestockDialogState.Terminal
                assertSame(replacement.owner, result.owner)
                assertEquals(need(12), result.result)
            } finally {
                second.complete(need(12)); c.dispose(); scope.cancel()
            }
        }
    }

    @Test fun reentrantGateBeforeLazyAttachCancelsOnlyStaleUnstartedJob() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val completion = CompletableDeferred<RestockObservation>()
            var checks = 0
            var oldOwner: Any? = null
            var calls = 0
            lateinit var c: RestockDialogController
            c = RestockDialogController(scope, { calls++; completion.await() }, {
                // Open gate, post-publication gate, then pre-LAZY-attach gate.
                if (++checks == 3) {
                    val old = c.state.value as RestockDialogState.Loading
                    oldOwner = old.owner
                    c.close(old.owner)
                    c.open()
                }
                true
            })
            try {
                c.open()
                assertNotNull(oldOwner)
                val replacement = c.state.value as RestockDialogState.Loading
                assertNotSame(oldOwner, replacement.owner)
                yield()
                assertEquals("only the replacement read may start", 1, calls)
                completion.complete(need(13))
                yield()
                val result = c.state.value as RestockDialogState.Terminal
                assertSame(replacement.owner, result.owner)
                assertEquals(need(13), result.result)
            } finally {
                completion.complete(need(13)); c.dispose(); scope.cancel()
            }
        }
    }

    @Test fun exactLongCentsNeverRoundsOrOverflows() {
        assertEquals("0", fmtRestockCents(0))
        assertEquals("0.01", fmtRestockCents(1))
        assertEquals("0.1", fmtRestockCents(10))
        assertEquals("2.5", fmtRestockCents(250))
        assertEquals("92233720368547758.07", fmtRestockCents(Long.MAX_VALUE))
        try {
            fmtRestockCents(-1)
            fail("negative cents accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
