package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.UpdateInfo
import cn.levanll.inventory.domain.recovery.RecoveryLocalObservation
import cn.levanll.inventory.domain.recovery.RecoveryPreflightReport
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class RecoveryReviewUiControllerTest {
    private val report = RecoveryLocalObservation.Ready(RecoveryPreflightReport(emptyMap(), emptyMap()))
    private val readySettings = SettingsUiState(consentLoaded = true, currentVersion = "1.4.0")

    @Test fun gateRequiresStartupVersionConsentAndNoHigherPriorityUpdateOrCount() {
        fun allowed(st: SettingsUiState = readySettings, download: DownloadUiState = DownloadUiState.Idle,
            startup: Boolean = true, count: Boolean = true) = recoveryReviewAllowed(st, download, startup, count)
        assertTrue(allowed())
        assertFalse(allowed(startup = false))
        assertFalse(allowed(count = false))
        assertFalse(allowed(readySettings.copy(consentLoaded = false)))
        assertFalse(allowed(readySettings.copy(currentVersion = "")))
        assertFalse(allowed(readySettings.copy(checking = true)))
        assertFalse(allowed(readySettings.copy(updateChannelAvailable = true, updateCheckEnabled = null)))
        assertTrue(allowed(readySettings.copy(updateChannelAvailable = true, updateCheckEnabled = false)))
        val offered = UpdateInfo("synthetic", "https://example.invalid", 1, "synthetic")
        assertFalse(allowed(readySettings.copy(updateChannelAvailable = true, updateCheckEnabled = true, newVersion = offered)))
        assertTrue(allowed(readySettings.copy(updateChannelAvailable = false, updateCheckEnabled = true, newVersion = offered)))
        for (download in listOf(DownloadUiState.Running(0,0,1), DownloadUiState.Verifying,
            DownloadUiState.NeedInstallPermission, DownloadUiState.Failed("synthetic"))) {
            assertFalse(allowed(download = download))
        }
    }

    @Test fun noAutomaticReadExactManualStartAndRefreshOnly() = runBlocking {
        withTimeout(5_000) {
            var reads = 0
            val pending = CompletableDeferred<RecoveryLocalObservation>()
            val c = RecoveryReviewUiController(this, {
                if (++reads == 1) report else pending.await()
            }, { true })
            val idle = c.state.value
            yield()
            assertEquals(0, reads)
            c.check(idle)
            c.check(idle)
            yield()
            val first = c.state.value as RecoveryReviewUiState.Terminal
            assertEquals(report, first.observation)
            assertEquals(1, reads)
            c.check(first)
            val loading = c.state.value as RecoveryReviewUiState.Loading
            c.check(first)
            c.check(loading)
            yield()
            assertEquals(2, reads)
            assertSame(loading, c.state.value)
            pending.complete(RecoveryLocalObservation.Unavailable)
            yield()
            val second = c.state.value as RecoveryReviewUiState.Terminal
            assertSame(RecoveryLocalObservation.Unavailable, second.observation)
            c.check(first)
            yield()
            assertEquals(2, reads)
            assertSame(second, c.state.value)
            c.dispose()
        }
    }

    @Test fun immutableDisplayedCallbackCannotReadNewlyPublishedIdleOrTerminal() = runBlocking {
        withTimeout(5_000) {
            var reads = 0
            val c = RecoveryReviewUiController(this, { reads++; report }, { true })
            // Mirrors the actual composable: callback captures a rendered value,
            // never a delegated getter which can read a later state at click time.
            val displayedIdle = c.state.value
            val staleIdleClick = { c.check(displayedIdle) }
            c.preempt()
            staleIdleClick()
            yield()
            assertEquals(0, reads)
            c.check(c.state.value)
            yield()
            val displayedTerminal = c.state.value
            val staleTerminalClick = { c.check(displayedTerminal) }
            c.preempt()
            c.check(c.state.value)
            yield()
            val freshTerminal = c.state.value
            staleTerminalClick()
            yield()
            assertEquals(2, reads)
            assertSame(freshTerminal, c.state.value)
            c.dispose()
        }
    }

    @Test fun preemptionInvalidatesIdleAndTerminalCallbacksAndNeverAutoStarts() = runBlocking {
        withTimeout(5_000) {
            var permitted = false
            var reads = 0
            val c = RecoveryReviewUiController(this, { reads++; report }, { permitted })
            val original = c.state.value
            c.check(original)
            val blocked = c.state.value
            assertNotSame(original, blocked)
            permitted = true
            c.check(original)
            yield()
            assertEquals(0, reads)
            c.check(blocked)
            yield()
            val terminal = c.state.value as RecoveryReviewUiState.Terminal
            permitted = false
            c.preempt()
            permitted = true
            c.check(terminal)
            yield()
            assertEquals(1, reads)
            assertTrue(c.state.value is RecoveryReviewUiState.Idle)
            c.dispose()
        }
    }

    @Test fun lateCancelledReadCannotPublishOverNewManualCheck() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val entered = CompletableDeferred<Unit>()
            val old = CompletableDeferred<RecoveryLocalObservation>()
            val fresh = CompletableDeferred<RecoveryLocalObservation>()
            var reads = 0
            val c = RecoveryReviewUiController(scope, {
                if (++reads == 1) {
                    entered.complete(Unit)
                    withContext(NonCancellable) { old.await() }
                } else fresh.await()
            }, { true })
            try {
                c.check(c.state.value)
                entered.await()
                c.preempt()
                c.check(c.state.value)
                yield()
                val loading = c.state.value as RecoveryReviewUiState.Loading
                old.complete(report)
                yield()
                assertSame(loading, c.state.value)
                fresh.complete(RecoveryLocalObservation.Unavailable)
                yield()
                assertSame(RecoveryLocalObservation.Unavailable,
                    (c.state.value as RecoveryReviewUiState.Terminal).observation)
            } finally {
                old.complete(report)
                fresh.complete(report)
                c.dispose()
                scope.cancel()
            }
        }
    }

    @Test fun freshGatePreemptsBeforeLatePublicationEvenWithoutObserver() = runBlocking {
        withTimeout(5_000) {
            var permitted = true
            var reads = 0
            val pending = CompletableDeferred<RecoveryLocalObservation>()
            val c = RecoveryReviewUiController(this, { reads++; pending.await() }, { permitted })
            c.check(c.state.value)
            yield()
            permitted = false
            pending.complete(report)
            yield()
            assertTrue(c.state.value is RecoveryReviewUiState.Idle)
            permitted = true
            yield()
            assertEquals(1, reads)
            assertTrue(c.state.value is RecoveryReviewUiState.Idle)
            c.dispose()
        }
    }

    @Test fun localCancellationClearsAndOrdinaryExceptionIsGenericUnavailable() = runBlocking {
        withTimeout(5_000) {
            var reads = 0
            val c = RecoveryReviewUiController(this, {
                if (++reads == 1) throw CancellationException("synthetic")
                throw IllegalStateException("private synthetic detail")
            }, { true })
            c.check(c.state.value)
            yield()
            assertTrue(c.state.value is RecoveryReviewUiState.Idle)
            c.check(c.state.value)
            yield()
            val terminal = c.state.value as RecoveryReviewUiState.Terminal
            assertSame(RecoveryLocalObservation.Unavailable, terminal.observation)
            assertFalse(terminal.observation.toString().contains("private synthetic detail"))
            assertEquals(2, reads)
            c.dispose()
        }
    }

    @Test fun reentrantLoadingObserverCannotStartStaleJob() = runBlocking {
        withTimeout(5_000) {
            var calls = 0
            var replaced = false
            val c = RecoveryReviewUiController(this, { calls++; report }, { true })
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                c.state.collect { state ->
                    if (state is RecoveryReviewUiState.Loading && !replaced) {
                        replaced = true
                        c.preempt()
                        c.check(c.state.value)
                    }
                }
            }
            try {
                c.check(c.state.value)
                assertTrue(replaced)
                yield()
                assertEquals(1, calls)
                assertEquals(report, (c.state.value as RecoveryReviewUiState.Terminal).observation)
            } finally {
                observer.cancel()
                c.dispose()
            }
        }
    }

    @Test fun reentrantCancellationOnlyCancelsOldJobNotReplacement() = runBlocking {
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            var calls = 0
            var reopened = false
            lateinit var c: RecoveryReviewUiController
            c = RecoveryReviewUiController(this, {
                if (++calls == 1) suspendCancellableCoroutine<RecoveryLocalObservation> {
                    it.invokeOnCancellation {
                        reopened = true
                        c.check(c.state.value)
                    }
                    entered.complete(Unit)
                } else report
            }, { true })
            c.check(c.state.value)
            entered.await()
            c.preempt()
            assertTrue(reopened)
            yield()
            assertEquals(2, calls)
            assertEquals(report, (c.state.value as RecoveryReviewUiState.Terminal).observation)
            c.dispose()
        }
    }

    @Test fun disposedOwnerRejectsEvenDelayedCallbacksAndLateResult() = runBlocking {
        withTimeout(5_000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val entered = CompletableDeferred<Unit>()
            val pending = CompletableDeferred<RecoveryLocalObservation>()
            var calls = 0
            val c = RecoveryReviewUiController(scope, {
                calls++
                entered.complete(Unit)
                withContext(NonCancellable) { pending.await() }
            }, { true })
            try {
                val idle = c.state.value
                c.check(idle)
                entered.await()
                c.dispose()
                val disposed = c.state.value
                c.check(idle)
                c.check(disposed)
                pending.complete(report)
                yield()
                assertSame(disposed, c.state.value)
                assertEquals(1, calls)
            } finally {
                pending.complete(report)
                c.dispose()
                scope.cancel()
            }
        }
    }
}
