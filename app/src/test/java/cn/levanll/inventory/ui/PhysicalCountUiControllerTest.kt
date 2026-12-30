package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.CountApplyResult
import cn.levanll.inventory.domain.CountItemSnapshot
import cn.levanll.inventory.domain.CountLedgerSnapshot
import cn.levanll.inventory.domain.CountNumeric
import cn.levanll.inventory.domain.CountPreview
import cn.levanll.inventory.domain.CountPreviewResult
import cn.levanll.inventory.domain.CountRefusal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test

class PhysicalCountUiControllerTest {
    private fun p(id: Long, cents: Long = 500, expiry: Boolean = false,
        updated: Long = 2L): CountPreview {
        val item = CountItemSnapshot(id, "Item $id", "spec", "件", cents,
            CountNumeric.Real((cents / 100.0).toRawBits()), expiry, 1L, updated, "synthetic-$id")
        return CountPreview(item, CountLedgerSnapshot(1, id, updated, "synthetic-ledger-$updated"))
    }

    @Test fun cancelledDelayedPreviewAndOldCallbacksCannotOwnOtherItem() = runBlocking {
        val a = p(1)
        val b = p(2)
        val waitA = CompletableDeferred<CountPreviewResult>()
        val waitB = CompletableDeferred<CountPreviewResult>()
        var applies = 0
        val c = PhysicalCountUiController(this, { id ->
            if (id == 1L) waitA.await() else waitB.await()
        }, { _, _ -> applies++; CountApplyResult.NoChange }, { CountRefreshStatus.DONE })
        c.open(CountEntry.from(a))
        val first = c.state.value as CountDialogState.Loading
        yield()
        c.close(first.owner)
        c.open(CountEntry.from(b))
        val second = c.state.value as CountDialogState.Loading
        assertNotEquals(first.owner, second.owner)
        waitA.complete(CountPreviewResult.Ready(a))
        yield()
        assertSame(second, c.state.value)
        waitB.complete(CountPreviewResult.Ready(b))
        yield()
        val ready = c.state.value as CountDialogState.Ready
        assertEquals(2L, ready.entry.id)
        c.edit(first.owner, "7")
        c.close(first.owner)
        assertSame(ready, c.state.value)
        assertEquals(0, applies)
        c.close(ready.owner)
        assertSame(CountDialogState.Closed, c.state.value)
    }

    @Test fun exactReadyInputDoubleConfirmAndCloseWhileSubmittingAreSafe() = runBlocking {
        val p = p(1)
        val completion = CompletableDeferred<CountApplyResult>()
        var calls = 0
        var savedRefresh = 0
        val c = PhysicalCountUiController(this, { CountPreviewResult.Ready(p) }, { expected, cents ->
            assertEquals(p, expected)
            assertEquals(325L, cents)
            calls++
            completion.await()
        }, { savedRefresh++; CountRefreshStatus.DONE })
        c.open(CountEntry.from(p))
        yield()
        val open = c.state.value as CountDialogState.Ready
        assertEquals("", open.input)
        assertFalse(open.canConfirm)
        c.edit(open.owner, "4")
        val stale = c.state.value as CountDialogState.Ready
        c.edit(open.owner, "3.25")
        c.confirm(stale)
        yield()
        assertEquals(0, calls)
        c.edit(open.owner, "9".repeat(100))
        val tooLong = c.state.value as CountDialogState.Ready
        assertTrue(tooLong.tooLong)
        assertFalse(tooLong.canConfirm)
        assertEquals("", tooLong.input)
        c.edit(open.owner, "3,25")
        val confirm = c.state.value as CountDialogState.Ready
        assertEquals(325L, confirm.countedCents)
        c.confirm(confirm)
        val pending = c.state.value as CountDialogState.Submitting
        c.confirm(confirm)
        c.close(confirm.owner)
        c.open(CountEntry.from(this@PhysicalCountUiControllerTest.p(2)))
        assertSame(pending, c.state.value)
        yield()
        assertEquals(1, calls)
        completion.complete(CountApplyResult.Saved(20, 500, 325))
        yield()
        val saved = c.state.value as CountDialogState.Saved
        assertEquals(325L, saved.result.afterCents)
        yield()
        assertEquals(1, savedRefresh)
        c.confirm(confirm)
        assertEquals(saved.result, (c.state.value as CountDialogState.Saved).result)
        assertEquals(1, calls)
    }

    @Test fun staleRefusalRequiresExplicitNewPreviewBlankInputAndNewOwner() = runBlocking {
        val first = p(1)
        val fresh = p(1, 600, updated = 3)
        var previews = 0
        var calls = 0
        val c = PhysicalCountUiController(this, {
            CountPreviewResult.Ready(if (previews++ == 0) first else fresh)
        }, { expected, target ->
            calls++
            if (calls == 1) {
                assertEquals(first, expected); assertEquals(400L, target)
                CountApplyResult.Refused(CountRefusal.STALE)
            } else {
                assertEquals(fresh, expected); assertEquals(600L, target)
                CountApplyResult.NoChange
            }
        }, { fail("NoChange must not refresh as saved"); CountRefreshStatus.FAILED })
        c.open(CountEntry.from(first))
        yield()
        val initial = c.state.value as CountDialogState.Ready
        c.edit(initial.owner, "4")
        val old = c.state.value as CountDialogState.Ready
        c.confirm(old)
        yield()
        val refused = c.state.value as CountDialogState.Refused
        assertEquals(CountRefusal.STALE, refused.reason)
        assertEquals(400L, refused.previousCountCents)
        assertEquals(1, calls)
        c.recheck(refused)
        yield()
        val new = c.state.value as CountDialogState.Ready
        assertNotEquals(old.owner, new.owner)
        assertEquals(fresh, new.preview)
        assertEquals("", new.input)
        c.edit(old.owner, "99")
        c.close(old.owner)
        c.confirm(old)
        assertSame(new, c.state.value)
        c.edit(new.owner, "6")
        c.confirm(c.state.value as CountDialogState.Ready)
        yield()
        assertTrue(c.state.value is CountDialogState.NoChange)
        assertEquals(2, calls)
    }

    @Test fun unknownOutcomeNoRetryAndKnownSavedRefreshFailureRemainDistinct() = runBlocking {
        val p = p(1)
        var calls = 0
        val c = PhysicalCountUiController(this, { CountPreviewResult.Ready(p) }, { _, _ ->
            calls++
            if (calls == 1) throw IllegalStateException("synthetic unknown")
            CountApplyResult.Saved(21, 500, 450)
        }, { throw IllegalStateException("synthetic refresh failure") })
        c.open(CountEntry.from(p)); yield()
        var ready = c.state.value as CountDialogState.Ready
        c.edit(ready.owner, "4.5")
        ready = c.state.value as CountDialogState.Ready
        c.confirm(ready); yield()
        val unknown = c.state.value as CountDialogState.Unknown
        c.confirm(ready)
        c.open(CountEntry.from(p))
        assertEquals(unknown.owner, c.state.value.owner)
        assertEquals(1, calls)
        c.close(unknown.owner)
        c.open(CountEntry.from(p)); yield()
        ready = c.state.value as CountDialogState.Ready
        c.edit(ready.owner, "4.5")
        c.confirm(c.state.value as CountDialogState.Ready); yield()
        val saved = c.state.value as CountDialogState.Saved
        yield()
        assertEquals(CountRefreshStatus.FAILED, (c.state.value as CountDialogState.Saved).refreshStatus)
        assertEquals(450L, saved.result.afterCents)
        assertEquals(2, calls)
    }

    @Test fun visibleIdentityChangeAndExpiryIncreaseAreNotSilentlyApplied() = runBlocking {
        val old = p(1)
        val actual = p(1, 600, expiry = true, updated = 5)
        var applies = 0
        val c = PhysicalCountUiController(this, { CountPreviewResult.Ready(actual) },
            { _, _ -> applies++; CountApplyResult.Saved(1, 600, 0) }, { CountRefreshStatus.DONE })
        c.open(CountEntry.from(old)); yield()
        val refused = c.state.value as CountDialogState.Refused
        assertEquals(CountRefusal.STALE, refused.reason)
        assertTrue(refused.metadataChanged)
        c.recheck(refused); yield()
        assertSame(refused, c.state.value)
        c.close(refused.owner)
        c.open(CountEntry.from(actual)); yield()
        val ready = c.state.value as CountDialogState.Ready
        c.edit(ready.owner, "7")
        val increased = c.state.value as CountDialogState.Ready
        assertTrue(increased.expiryIncrease)
        assertFalse(increased.canConfirm)
        c.confirm(increased)
        yield()
        assertEquals(0, applies)
        c.edit(ready.owner, "0")
        val zero = c.state.value as CountDialogState.Ready
        assertTrue(zero.canConfirm)
        c.close(zero.owner)
        assertEquals(0, applies)
        assertSame(CountDialogState.Closed, c.state.value)
    }

    @Test fun directOperationCancellationWithActiveParentAndStaleOwnerIsRecoverable() = runBlocking {
        val a = p(1)
        val b = p(2)
        val delayed = CompletableDeferred<Unit>()
        var applies = 0
        var refreshes = 0
        val c = PhysicalCountUiController(this, { id ->
            if (id == 1L) { delayed.await(); throw CancellationException("synthetic preview cancellation") }
            CountPreviewResult.Ready(b)
        }, { _, _ -> applies++; throw CancellationException("synthetic apply cancellation") },
            { refreshes++; CountRefreshStatus.DONE })
        c.open(CountEntry.from(a)); yield()
        val first = c.state.value as CountDialogState.Loading
        c.close(first.owner)
        c.open(CountEntry.from(b)); yield()
        val ready = c.state.value as CountDialogState.Ready
        delayed.complete(Unit); yield()
        assertSame(ready, c.state.value)
        c.edit(ready.owner, "4")
        c.confirm(c.state.value as CountDialogState.Ready); yield(); yield()
        val unknown = c.state.value as CountDialogState.Unknown
        assertEquals(CountRefreshStatus.DONE, unknown.refreshStatus)
        assertEquals(1, applies)
        assertEquals(1, refreshes)
        c.close(unknown.owner)
        c.open(CountEntry.from(a)); yield()
        assertTrue(c.state.value is CountDialogState.PreviewFailed)
        c.close(c.state.value.owner)
        assertSame(CountDialogState.Closed, c.state.value)
    }

    @Test fun disposedOwnerCannotPublishCancellationFallbackOrOpenAgain() = runBlocking {
        val owner = CoroutineScope(coroutineContext + SupervisorJob())
        val entered = CompletableDeferred<Unit>()
        val blocker = CompletableDeferred<CountPreviewResult>()
        val x = p(1)
        val c = PhysicalCountUiController(owner, { entered.complete(Unit); blocker.await() },
            { _, _ -> fail("No apply"); CountApplyResult.NoChange }, { CountRefreshStatus.DONE })
        c.open(CountEntry.from(x))
        entered.await()
        val loading = c.state.value
        owner.cancel()
        yield()
        assertSame(loading, c.state.value)
        c.close(loading.owner)
        c.open(CountEntry.from(x))
        assertSame(CountDialogState.Closed, c.state.value)

        val submitOwner = CoroutineScope(coroutineContext + SupervisorJob())
        val submitEntered = CompletableDeferred<Unit>()
        val applyBlocker = CompletableDeferred<CountApplyResult>()
        val d = PhysicalCountUiController(submitOwner, { CountPreviewResult.Ready(x) },
            { _, _ -> submitEntered.complete(Unit); applyBlocker.await() }, { fail("Disposed owner must not refresh"); CountRefreshStatus.FAILED })
        d.open(CountEntry.from(x)); yield()
        d.edit(d.state.value.owner, "4")
        d.confirm(d.state.value as CountDialogState.Ready)
        submitEntered.await()
        val pending = d.state.value
        submitOwner.cancel()
        yield()
        assertSame(pending, d.state.value)
    }

    @Test fun asyncReadFailureAfterKnownCommitAndExplicitReadRetryNeverResubmit() = runBlocking {
        val p = p(1)
        val refreshGate = CompletableDeferred<Unit>()
        var applies = 0
        var reads = 0
        val c = PhysicalCountUiController(this, { CountPreviewResult.Ready(p) },
            { _, _ -> applies++; CountApplyResult.Saved(1, 500, 400) },
            { reads++; if (reads == 1) { refreshGate.await(); throw CancellationException("read interrupted") }; CountRefreshStatus.DONE })
        c.open(CountEntry.from(p)); yield()
        c.edit(c.state.value.owner, "4")
        c.confirm(c.state.value as CountDialogState.Ready); yield(); yield()
        val pending = c.state.value as CountDialogState.Saved
        assertEquals(CountRefreshStatus.PENDING, pending.refreshStatus)
        c.refresh(pending)
        refreshGate.complete(Unit); yield(); yield()
        val failed = c.state.value as CountDialogState.Saved
        assertEquals(CountRefreshStatus.FAILED, failed.refreshStatus)
        assertEquals(400L, failed.result.afterCents)
        c.refresh(failed); c.refresh(failed); yield()
        assertEquals(CountRefreshStatus.DONE, (c.state.value as CountDialogState.Saved).refreshStatus)
        assertEquals(2, reads)
        assertEquals(1, applies)
    }

    @Test fun sameTimestampCategoryAndExpiryMismatchRequiresRefreshAndReopen() = runBlocking {
        val old = p(1)
        for (changed in listOf(old.item.copy(categoryId = 2L), old.item.copy(expiryAt = 123L))) {
            val fresh = old.copy(item = changed)
            val c = PhysicalCountUiController(this, { CountPreviewResult.Ready(fresh) },
                { _, _ -> fail("No apply"); CountApplyResult.NoChange }, { CountRefreshStatus.DONE })
            c.open(CountEntry.from(old)); yield()
            val refused = c.state.value as CountDialogState.Refused
            assertTrue(refused.metadataChanged)
            c.recheck(refused)
            assertSame(refused, c.state.value)
            c.refresh(refused); yield()
            assertEquals(CountRefreshStatus.DONE, (c.state.value as CountDialogState.Refused).refreshStatus)
            c.close(refused.owner)
            c.open(CountEntry.from(fresh)); yield()
            assertTrue(c.state.value is CountDialogState.Ready)
        }
    }

    @Test fun delayedInventoryReadCannotAdoptNewOwnerOrStatsSelection() = runBlocking {
        val x = p(1)
        for (detach in listOf(true, false)) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var selection = 1
            var statsReads = 0
            var statsPublishes = 0
            var warnings = 0
            var applies = 0
            val c = PhysicalCountUiController(this, { CountPreviewResult.Ready(p(it)) },
                { _, _ -> applies++; CountApplyResult.Saved(1, 500, 400) },
                { ownsPhase ->
                    val expectedSelection = selection
                    refreshCountOwnedReads(
                        isCurrent = { ownsPhase() && selection == expectedSelection },
                        readInventory = { entered.complete(Unit); release.await(); true },
                        readStats = { statsReads++; "synthetic" },
                        publishStats = { statsPublishes++ },
                        onCurrentFailure = { warnings++ }
                    )
                })
            c.open(CountEntry.from(x)); yield()
            c.edit(c.state.value.owner, "4")
            c.confirm(c.state.value as CountDialogState.Ready)
            entered.await()
            val saved = c.state.value as CountDialogState.Saved
            assertEquals(CountRefreshStatus.PENDING, saved.refreshStatus)
            if (detach) {
                c.close(saved.owner)
                c.open(CountEntry.from(p(2))); yield()
            } else selection++
            release.complete(Unit); yield(); yield()
            if (detach) {
                assertEquals(2L, (c.state.value as CountDialogState.Ready).entry.id)
            } else {
                val current = c.state.value as CountDialogState.Saved
                assertEquals(saved.result, current.result)
                assertEquals(CountRefreshStatus.SUPERSEDED, current.refreshStatus)
            }
            assertEquals(0, statsReads)
            assertEquals(0, statsPublishes)
            assertEquals(0, warnings)
            assertEquals(1, applies)
        }
    }

    @Test fun delayedStatsReadCannotPublishIntoNewSelectionOrWarnDetachedOwner() = runBlocking {
        for (failure in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var current = true
            var publishes = 0
            var warnings = 0
            val result = CompletableDeferred<CountRefreshStatus>()
            val work = kotlinx.coroutines.CoroutineScope(coroutineContext).launch {
                result.complete(refreshCountOwnedReads(
                    isCurrent = { current },
                    readInventory = { true },
                    readStats = {
                        entered.complete(Unit); release.await()
                        if (failure) throw IllegalStateException("synthetic detached read")
                        "synthetic"
                    },
                    publishStats = { publishes++ },
                    onCurrentFailure = { warnings++ }
                ))
            }
            entered.await()
            current = false
            release.complete(Unit)
            assertEquals(CountRefreshStatus.SUPERSEDED, result.await())
            work.join()
            assertEquals(0, publishes)
            assertEquals(0, warnings)
        }
    }

    @Test fun centsFormattingNeverConvertsThroughDouble() {
        assertEquals("0", fmtCountCents(0, true))
        assertEquals("0.01", fmtCountCents(1))
        assertEquals("-1.75", fmtCountCents(-175, true))
        assertEquals("+4.2", fmtCountCents(420, true))
        assertEquals("999999", fmtCountCents(99_999_900))
    }
}
