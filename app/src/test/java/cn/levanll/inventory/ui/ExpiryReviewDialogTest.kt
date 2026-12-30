package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.ExpiryReviewBand
import cn.levanll.inventory.domain.ExpiryReviewObservation
import cn.levanll.inventory.domain.ExpiryReviewTiming
import cn.levanll.inventory.domain.RestockObservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ExpiryReviewDialogTest {
    private val restock = RestockObservation.Ready(emptyList())
    private val expiry = ExpiryReviewObservation.Ready(123L, emptyList())

    @Test fun legacyConstructorRejectsExpiryWithoutStateOrJob() = runBlocking {
        withTimeout(5_000) {
            var reads = 0
            var gateChecks = 0
            val c = RestockDialogController(this, { reads++; restock }, { gateChecks++; true })
            val observed = mutableListOf<RestockDialogState>()
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { observed.add(it) }
            }
            try {
                val before = coroutineContext[Job]!!.children.toList()
                c.openExpiry()
                yield()
                assertEquals(listOf(RestockDialogState.Closed), observed)
                assertEquals(before, coroutineContext[Job]!!.children.toList())
                assertEquals(0, reads)
                assertEquals(0, gateChecks)
                assertTrue(c.isClosed())
            } finally {
                observer.cancel()
                c.dispose()
            }
        }
    }

    @Test fun sharedOwnerRejectsOppositeOpenAndStaleCallbacks() = runBlocking {
        withTimeout(5_000) {
            var restockCalls = 0
            var expiryCalls = 0
            val c = RestockDialogController(this, { restockCalls++; restock }, { expiryCalls++; expiry }, { true })
            c.open()
            c.openExpiry()
            yield()
            val first = c.state.value as RestockDialogState.Terminal
            assertEquals(1, restockCalls)
            assertEquals(0, expiryCalls)
            c.close(first.owner)
            c.openExpiry()
            c.open()
            yield()
            val second = c.state.value as RestockDialogState.ExpiryTerminal
            assertNotSame(first.owner, second.owner)
            c.refresh(first)
            c.close(first.owner)
            assertSame(second, c.state.value)
            assertEquals(expiry, second.result)
            c.close(second.owner)
            c.open()
            yield()
            val third = c.state.value as RestockDialogState.Terminal
            c.refresh(second)
            c.close(second.owner)
            assertSame(third, c.state.value)
            assertEquals(2, restockCalls)
            assertEquals(1, expiryCalls)
            c.dispose()
        }
    }

    @Test fun expiryRefreshClearsRowsAndRequiresExactTerminal() = runBlocking {
        withTimeout(5_000) {
            val pending = CompletableDeferred<ExpiryReviewObservation>()
            var calls = 0
            val c = RestockDialogController(this, { restock }, {
                if (++calls == 1) expiry else pending.await()
            }, { true })
            c.openExpiry()
            yield()
            val old = c.state.value as RestockDialogState.ExpiryTerminal
            c.refresh(old)
            val loading = c.state.value as RestockDialogState.ExpiryLoading
            assertSame(old.owner, loading.owner)
            c.refresh(old)
            c.open()
            c.openExpiry()
            yield()
            assertEquals(2, calls)
            assertSame(loading, c.state.value)
            pending.complete(ExpiryReviewObservation.TooManyConfigured)
            yield()
            val fresh = c.state.value as RestockDialogState.ExpiryTerminal
            assertSame(old.owner, fresh.owner)
            assertSame(ExpiryReviewObservation.TooManyConfigured, fresh.result)
            c.refresh(old)
            yield()
            assertEquals(2, calls)
            assertSame(fresh, c.state.value)
            c.close(loading.owner)
            assertTrue(c.isClosed())
        }
    }

    @Test fun cancelledOldExpiryCannotPublishIntoRestock() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val entered = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<ExpiryReviewObservation>()
            val c = RestockDialogController(scope, { restock }, {
                entered.complete(Unit)
                withContext(NonCancellable) { finish.await() }
            }, { true })
            try {
                c.openExpiry()
                entered.await()
                val old = c.state.value as RestockDialogState.ExpiryLoading
                c.close(old.owner)
                c.open()
                yield()
                val current = c.state.value as RestockDialogState.Terminal
                finish.complete(expiry)
                yield()
                c.close(old.owner)
                assertSame(current, c.state.value)
                assertEquals(restock, current.result)
            } finally {
                finish.complete(expiry)
                c.dispose()
                scope.cancel()
            }
        }
    }

    @Test fun gateBlocksExpiryOpenAndLatePublicationWithoutRetry() = runBlocking {
        withTimeout(5_000) {
            val pending = CompletableDeferred<ExpiryReviewObservation>()
            var allowed = false
            var calls = 0
            val c = RestockDialogController(this, { restock }, { calls++; pending.await() }, { allowed })
            c.openExpiry()
            assertTrue(c.isClosed())
            assertEquals(0, calls)
            allowed = true
            c.openExpiry()
            yield()
            assertEquals(1, calls)
            allowed = false
            pending.complete(expiry)
            yield()
            assertTrue(c.isClosed())
            allowed = true
            yield()
            assertTrue(c.isClosed())
            assertEquals(1, calls)
        }
    }

    @Test fun reentrantExpiryLoadingCanReplaceWithRestock() = runBlocking {
        withTimeout(5_000) {
            var expiryCalls = 0
            var restockCalls = 0
            val c = RestockDialogController(this, { restockCalls++; restock }, { expiryCalls++; expiry }, { true })
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { state ->
                    if (state is RestockDialogState.ExpiryLoading) {
                        c.close(state.owner)
                        c.open()
                    }
                }
            }
            try {
                c.openExpiry()
                yield()
                assertEquals(0, expiryCalls)
                assertEquals(1, restockCalls)
                assertEquals(restock, (c.state.value as RestockDialogState.Terminal).result)
            } finally {
                observer.cancel()
                c.dispose()
            }
        }
    }

    @Test fun localExpiryCancellationAndExceptionAreTypedFailure() = runBlocking {
        withTimeout(5_000) {
            var calls = 0
            val c = RestockDialogController(this, { restock }, {
                when (++calls) {
                    1 -> throw CancellationException("local operation")
                    2 -> throw IllegalStateException("private detail")
                    else -> expiry
                }
            }, { true })
            c.openExpiry()
            yield()
            repeat(2) {
                val failed = c.state.value as RestockDialogState.ExpiryTerminal
                assertSame(ExpiryReviewObservation.ReadFailed, failed.result)
                c.refresh(failed)
                yield()
            }
            assertEquals(expiry, (c.state.value as RestockDialogState.ExpiryTerminal).result)
            assertEquals(3, calls)
            c.dispose()
        }
    }

    @Test fun previewsBoundLongFieldsAndPreserveCodePointBoundaries() {
        val value = "a".repeat(23) + "\uD83D\uDE00" + "tail".repeat(1000)
        val preview = expiryReviewTextPreview(value)
        assertEquals("a".repeat(23) + "\uD83D\uDE00", preview.text)
        assertTrue(preview.incomplete)
        assertEquals(ExpiryReviewTextPreview("abc", false), expiryReviewTextPreview("abc"))
        assertEquals(ExpiryReviewTextPreview("a\uFFFDb\uFFFDc", true), expiryReviewTextPreview("a\nb\u202Ec"))
        assertEquals(ExpiryReviewTextPreview("x".repeat(24), false), expiryReviewTextPreview("x".repeat(24)))
    }

    @Test fun relativeTimingDistinguishesEqualityAndBothSidesOfZeroWholeDays() {
        val now = 100L
        fun time(at: Long, days: Long, band: ExpiryReviewBand) = expiryReviewTimingForTest(at, days, band)
        assertEquals(ExpiryReviewRelative.EXPIRED_UNDER_DAY, expiryReviewRelative(time(99, 0, ExpiryReviewBand.EXPIRED), now))
        assertEquals(ExpiryReviewRelative.AT_EXPIRY, expiryReviewRelative(time(100, 0, ExpiryReviewBand.URGENT), now))
        assertEquals(ExpiryReviewRelative.FUTURE_UNDER_DAY, expiryReviewRelative(time(101, 0, ExpiryReviewBand.URGENT), now))
        assertEquals(ExpiryReviewRelative.EXPIRED_DAYS, expiryReviewRelative(time(-86_400_000, 1, ExpiryReviewBand.EXPIRED), now))
        assertEquals(ExpiryReviewRelative.FUTURE_DAYS, expiryReviewRelative(time(604_800_100, 7, ExpiryReviewBand.SOON), now))
    }
    private fun expiryReviewTimingForTest(at: Long, days: Long, band: ExpiryReviewBand) = ExpiryReviewTiming(at, days, band)
}
