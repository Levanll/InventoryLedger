package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.recovery.RecoveryDocumentWriteResult
import cn.levanll.inventory.domain.recovery.RecoveryPreflightReport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class RecoveryExportUiControllerTest {
    private val verified = RecoveryDocumentWriteResult.Verified(123, "synthetic-private-hash",
        RecoveryPreflightReport(emptyMap(), emptyMap()))

    private class FakePicker : RecoveryPicker<String> {
        val callbacks = mutableListOf<(String?) -> Unit>()
        var registers = 0
        var launches = 0
        var retires = 0
        var duringRegister: ((String?) -> Unit) -> Unit = {}
        var duringLaunch: ((String?) -> Unit) -> Unit = {}
        override fun register(result: (String?) -> Unit): RecoveryPickerHandle {
            registers++
            callbacks.add(result)
            duringRegister(result)
            return object : RecoveryPickerHandle {
                override fun launch() { launches++; duringLaunch(result) }
                override fun retire() { retires++ }
            }
        }
        // Intentionally permits stale/duplicate delivery from a retired fake.
        fun deliver(index: Int, value: String?) = callbacks[index](value)
    }

    private inner class Fixture(scope: CoroutineScope) {
        val picker = FakePicker()
        var route = true
        var resumed = true
        var io = true
        var reviewIdle = true
        var preparations = 0
        var writes = 0
        var afterPrepare: () -> Unit = {}
        var onWrite: suspend (String) -> RecoveryDocumentWriteResult = { verified }
        val c = RecoveryExportUiController(scope, picker, { destination ->
            preparations++
            afterPrepare()
            destination.takeUnless { it == "denied" }
        }, { target -> writes++; onWrite(target) }, { route }, { resumed }, { io })
        fun open() = c.open(c.state.value) { reviewIdle }
        fun choose() = c.choose(c.state.value)
        fun terminal(): RecoveryExportUiState.Terminal = c.state.value as RecoveryExportUiState.Terminal
    }

    @Test fun noAutomaticActionAndOneExactManualResultAfterResume() = runBlocking {
        val f = Fixture(this)
        val closed = f.c.state.value
        f.reviewIdle = false
        f.open()
        assertSame(closed, f.c.state.value)
        f.reviewIdle = true
        f.open()
        val disclosure = f.c.state.value
        assertTrue(disclosure is RecoveryExportUiState.Disclosure)
        assertEquals(0, f.picker.registers)
        f.choose()
        f.c.choose(disclosure)
        assertEquals(1, f.picker.launches)
        f.resumed = false
        f.c.reconcile()
        f.picker.deliver(0, "private-uri")
        f.picker.deliver(0, "duplicate")
        assertTrue(f.c.state.value is RecoveryExportUiState.WaitingResume)
        yield()
        assertEquals(0, f.preparations)
        f.resumed = true
        f.c.reconcile()
        yield()
        assertEquals(1, f.preparations)
        assertEquals(1, f.writes)
        assertEquals(1, f.picker.retires)
        assertEquals(RecoveryExportStatus.VERIFIED, f.terminal().status)
        assertEquals(123, f.terminal().bytes ?: -1)
        assertFalse(f.terminal().toString().contains("private"))
        f.c.dispose()
    }

    @Test fun oldResultCannotBindToNewPickerAndNullDoesNotCapture() = runBlocking {
        val f = Fixture(this)
        f.open(); f.choose()
        val old = f.c.state.value
        f.c.close(old)
        f.open(); f.choose()
        val current = f.c.state.value
        f.picker.deliver(0, "old")
        yield()
        assertSame(current, f.c.state.value)
        f.picker.deliver(1, null)
        assertEquals(RecoveryExportStatus.CANCELLED, f.terminal().status)
        assertEquals(2, f.picker.launches)
        assertEquals(2, f.picker.retires)
        assertEquals(0, f.preparations)
        assertEquals(0, f.writes)
        f.c.dispose()
    }

    @Test fun synchronousResultDuringLaunchWaitsForNormalReturnAndIsConsumedOnce() = runBlocking {
        val f = Fixture(this)
        f.picker.duringRegister = { it("before-launch") }
        f.picker.duringLaunch = { callback ->
            callback("actual")
            callback("duplicate")
            assertEquals(0, f.preparations)
            assertEquals(0, f.writes)
        }
        f.onWrite = { assertEquals("actual", it); verified }
        f.open(); f.choose(); yield()
        assertEquals(RecoveryExportStatus.VERIFIED, f.terminal().status)
        assertEquals(1, f.writes)
        assertEquals(1, f.picker.retires)
        f.c.dispose()
    }

    @Test fun launchExceptionAfterSynchronousResultCannotExport() = runBlocking {
        val f = Fixture(this)
        f.picker.duringLaunch = { it("private-uri"); error("private picker error") }
        f.open(); f.choose(); yield()
        assertEquals(RecoveryExportStatus.PICKER_FAILED, f.terminal().status)
        assertEquals(1, f.picker.retires)
        assertEquals(0, f.preparations)
        assertEquals(0, f.writes)
        f.c.dispose()
    }

    @Test fun observedPriorityLossAndFreshRouteGateRejectPendingResults() = runBlocking {
        val f = Fixture(this)
        f.open(); f.choose()
        f.c.reconcile(observedRouteAllowed = false) // fresh state can already be allowed
        f.picker.deliver(0, "old")
        assertEquals(RecoveryExportStatus.CANCELLED, f.terminal().status)
        f.c.close(f.c.state.value)
        f.open(); f.choose()
        f.route = false
        f.picker.deliver(1, "new")
        yield()
        assertEquals(RecoveryExportStatus.CANCELLED, f.terminal().status)
        assertEquals(0, f.preparations)
        assertEquals(0, f.writes)
        f.c.dispose()
    }

    @Test fun selectionDenialAndRouteLossDuringPreparationNeverInvokeWorker() = runBlocking {
        val f = Fixture(this)
        f.open(); f.choose(); f.picker.deliver(0, "denied"); yield()
        assertEquals(RecoveryExportStatus.SELECTION_UNAVAILABLE, f.terminal().status)
        assertEquals(1, f.preparations)
        assertEquals(0, f.writes)
        f.c.close(f.c.state.value)
        f.open(); f.choose()
        f.afterPrepare = { f.route = false; f.c.reconcile() }
        f.picker.deliver(1, "valid"); yield()
        assertEquals(RecoveryExportStatus.UNVERIFIED, f.terminal().status)
        assertEquals(2, f.preparations)
        assertEquals(0, f.writes)
        f.c.dispose()
    }

    @Test fun waitingUriCannotSurviveRouteOwnerDisposalOrRecreation() = runBlocking {
        val old = Fixture(this)
        old.open(); old.choose()
        old.resumed = false
        old.picker.deliver(0, "old")
        assertTrue(old.c.state.value is RecoveryExportUiState.WaitingResume)
        old.c.dispose()
        val fresh = Fixture(this)
        fresh.open(); fresh.choose()
        old.resumed = true
        old.c.reconcile()
        old.picker.deliver(0, "orphan")
        yield()
        assertTrue(fresh.c.state.value is RecoveryExportUiState.Picking)
        assertEquals(0, old.preparations)
        assertEquals(0, fresh.preparations)
        fresh.picker.deliver(0, "fresh"); yield()
        assertEquals(1, fresh.writes)
        fresh.c.dispose()
    }

    @Test fun reentrantPickingInvalidationDoesNotRegisterOrLaunch() = runBlocking {
        val f = Fixture(this)
        f.open()
        val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            f.c.state.collect { state ->
                if (state is RecoveryExportUiState.Picking) f.c.close(state)
            }
        }
        try {
            f.choose()
            assertTrue(f.c.state.value is RecoveryExportUiState.Closed)
            assertEquals(0, f.picker.registers)
            assertEquals(0, f.picker.launches)
        } finally {
            watcher.cancelAndJoin()
            f.c.dispose()
        }
    }

    @Test fun pauseWhileWritingSuppressesLateSuccessAndRequiresFreshPicker() = runBlocking {
        withTimeout(5_000) {
            val f = Fixture(this)
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            f.onWrite = {
                started.complete(Unit)
                withContext(NonCancellable) { finish.await() }
                verified
            }
            try {
                f.open(); f.choose(); f.picker.deliver(0, "first")
                started.await()
                f.resumed = false
                f.c.reconcile()
                assertEquals(RecoveryExportStatus.UNVERIFIED, f.terminal().status)
                val terminal = f.c.state.value
                f.resumed = true
                finish.complete(Unit)
                yield()
                assertSame(terminal, f.c.state.value)
                assertEquals(1, f.writes)
                f.c.close(terminal)
                f.open()
                assertTrue(f.c.state.value is RecoveryExportUiState.Disclosure)
                assertEquals(1, f.picker.launches)
            } finally {
                finish.complete(Unit)
                f.c.dispose()
            }
        }
    }

    @Test fun ioUnavailableCannotStartAnotherPickerOrConsumeSelectedUri() = runBlocking {
        val f = Fixture(this)
        f.io = false
        f.open()
        assertTrue(f.c.state.value is RecoveryExportUiState.Closed)
        f.io = true
        f.open(); f.choose()
        f.resumed = false
        f.picker.deliver(0, "private-uri")
        f.io = false
        f.resumed = true
        f.c.reconcile()
        assertEquals(RecoveryExportStatus.CAPTURE_UNAVAILABLE, f.terminal().status)
        assertEquals(1, f.picker.launches)
        assertEquals(0, f.preparations)
        assertEquals(0, f.writes)
        f.c.dispose()
    }
}
