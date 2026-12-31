package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.AndroidOriginalUpdateRuntime
import cn.levanll.inventory.domain.OriginalUpdateOwner
import cn.levanll.inventory.domain.RecoverySaveInstallGate
import cn.levanll.inventory.domain.recovery.RecoveryUriGrant
import org.junit.Assert.*
import org.junit.Test

class RecoverySaveAdmissionTest {
    @Test fun pickerResultStagesOnlyAndReplayCannotReplaceSelection() {
        val gate = RecoverySaveDrainGate()
        val owner = RecoverySaveAdmission<Any>(gate)
        val consent = owner.phase
        val pick = requireNotNull(owner.begin(consent) { true })
        assertNull(owner.begin(consent) { true })
        assertTrue(owner.canLaunch(pick) { true })
        val value = Any()
        assertTrue(owner.returned(pick, value) { true })
        val selected = owner.phase
        assertTrue(selected is RecoverySaveAdmission.Phase.Selected)
        assertFalse(owner.returned(pick, Any()) { true })
        assertSame(selected, owner.phase)
        assertNull(owner.reserve(selected, { false }) { true }) // Must be fresh foreground / priority.
        val writing = requireNotNull(owner.reserve(selected, { true }) { true })
        assertSame(value, writing.value)
        assertNull(owner.reserve(selected, { true }) { true })
        owner.finish(writing, RecoverySaveAdmission.Phase.Terminal(
            RecoverySaveAdmission.Result.VERIFIED, 123, true)) { true }
        val terminal = owner.phase as RecoverySaveAdmission.Phase.Terminal
        assertEquals(RecoverySaveAdmission.Result.VERIFIED, terminal.result)
        assertEquals(123, terminal.bytes)
        assertTrue(terminal.hasBlockers)
        owner.drained(writing)
        assertNull(owner.reserve(selected, { true }) { true })
    }

    @Test fun cancelAndRetiredPickerHaveNoWriteAuthority() {
        val owner = RecoverySaveAdmission<String>(RecoverySaveDrainGate())
        val pick = requireNotNull(owner.begin(owner.phase) { true })
        assertTrue(owner.returned(pick, null) { true })
        assertEquals(RecoverySaveAdmission.Result.CANCELLED,
            (owner.phase as RecoverySaveAdmission.Phase.Terminal).result)
        assertFalse(owner.returned(pick, "stale") { true })
        assertNull(owner.reserve(owner.phase, { true }) { true })

        val gone = RecoverySaveAdmission<String>(RecoverySaveDrainGate())
        val old = requireNotNull(gone.begin(gone.phase) { true })
        gone.retire()
        assertFalse(gone.returned(old, "late") { true })
        assertFalse(gone.canLaunch(old) { true })
        assertNull(gone.reserve(gone.phase, { true }) { true })
    }

    @Test fun exactDrainSurvivesRouteCancellationAndRejectsReplay() {
        val gate = RecoverySaveDrainGate()
        fun selected(): RecoverySaveAdmission<String> {
            val owner = RecoverySaveAdmission<String>(gate)
            val pick = requireNotNull(owner.begin(owner.phase) { true })
            assertTrue(owner.returned(pick, "fixture") { true })
            return owner
        }
        val a = selected()
        val first = requireNotNull(a.reserve(a.phase, { true }) { true })
        a.retire() // Cancels UI permission, not proof of worker closure.
        assertFalse(a.canWrite(first) { true })
        val b = selected()
        assertNull(b.reserve(b.phase, { true }) { true })
        assertEquals(RecoverySaveAdmission.Result.BUSY,
            (b.phase as RecoverySaveAdmission.Phase.Terminal).result)
        a.finish(first, RecoverySaveAdmission.Phase.Terminal(RecoverySaveAdmission.Result.VERIFIED)) { true }
        assertEquals(RecoverySaveAdmission.Result.UNVERIFIED,
            (a.phase as RecoverySaveAdmission.Phase.Terminal).result)

        a.drained(first)
        val c = selected()
        val third = requireNotNull(c.reserve(c.phase, { true }) { true })
        a.drained(first) // stale release cannot release current physical writer
        val d = selected()
        assertNull(d.reserve(d.phase, { true }) { true })
        c.drained(third)
        val e = selected()
        val fifth = requireNotNull(e.reserve(e.phase, { true }) { true })
        e.drained(fifth)
    }

    @Test fun reentrantGateCannotAdmitStaleConsentSelectionOrResult() {
        val gate = RecoverySaveDrainGate()
        val a = RecoverySaveAdmission<String>(gate)
        assertNull(a.begin(a.phase) { a.retire(); true })
        val b = RecoverySaveAdmission<String>(gate)
        val old = requireNotNull(b.begin(b.phase) { true })
        assertFalse(b.returned(old, "fixture") { b.preempt(); true })
        val c = RecoverySaveAdmission<String>(gate)
        val pick = requireNotNull(c.begin(c.phase) { true })
        assertTrue(c.returned(pick, "fixture") { true })
        assertNull(c.reserve(c.phase, { c.preempt(); true }) { true })
        val d = RecoverySaveAdmission<String>(gate)
        val second = requireNotNull(d.begin(d.phase) { true })
        assertTrue(d.returned(second, "fixture") { true })
        val permit = requireNotNull(d.reserve(d.phase, { true }) { true })
        d.finish(permit, RecoverySaveAdmission.Phase.Terminal(RecoverySaveAdmission.Result.VERIFIED)) {
            d.preempt(); true
        }
        assertEquals(RecoverySaveAdmission.Result.UNVERIFIED,
            (d.phase as RecoverySaveAdmission.Phase.Terminal).result)
        d.drained(permit)
    }

    @Test fun lostGrantAtExplicitSaveConsumesSelectionWithoutAcquiringDrain() {
        val combinations = listOf(false to true, true to false, false to false)
        for ((read, write) in combinations) {
            val shared = RecoverySaveInstallGate()
            val owner = RecoverySaveAdmission<RecoveryUriGrant>(RecoverySaveDrainGate(shared))
            var canRead = true
            var canWrite = true
            var reads = 0
            var writes = 0
            val witness = RecoveryUriGrant({ reads++; canRead }, { writes++; canWrite })
            assertTrue(witness.current()) // selected result was initially granted
            val pick = requireNotNull(owner.begin(owner.phase) { true })
            assertTrue(owner.returned(pick, witness) { true })
            val selected = owner.phase
            canRead = read
            canWrite = write
            assertNull(owner.reserve(selected, { true }) { it.current() })
            assertEquals(RecoverySaveAdmission.Result.UNAVAILABLE,
                (owner.phase as RecoverySaveAdmission.Phase.Terminal).result)
            assertEquals(2, reads)
            assertEquals(2, writes)
            canRead = true
            canWrite = true
            assertNull(owner.reserve(selected, { true }) { it.current() }) // no replay on regrant
            val install = requireNotNull(shared.tryInstall()) // no stale save drain claim
            assertTrue(shared.releaseInstallAfterKnownDrain(install))
        }
        val exception = RecoveryUriGrant({ throw SecurityException("private") }, { true })
        assertFalse(exception.current())
        val throwingWrite = RecoveryUriGrant({ true }, { throw IllegalStateException("private") })
        assertFalse(throwingWrite.current())
    }

    @Test fun actualSaveReservationAndInstallerTokenAreReciprocalAcrossCancelledVisit() {
        val shared = RecoverySaveInstallGate()
        val gate = RecoverySaveDrainGate(shared)
        fun selected(): RecoverySaveAdmission<String> {
            val owner = RecoverySaveAdmission<String>(gate)
            val pick = requireNotNull(owner.begin(owner.phase) { true })
            assertTrue(owner.returned(pick, "fixture") { true })
            return owner
        }
        val heldInstall = requireNotNull(shared.tryInstall())
        val a = selected()
        assertNull(a.reserve(a.phase, { true }) { true })
        assertTrue(shared.ownsInstall(heldInstall))
        assertTrue(shared.releaseInstallAfterKnownDrain(heldInstall))
        val b = selected()
        val save = requireNotNull(b.reserve(b.phase, { true }) { true })
        b.retire()
        assertNull(shared.tryInstall()) // UI disposed, physical worker may still drain.
        assertFalse(shared.releaseInstallAfterKnownDrain(heldInstall))
        assertNull(shared.tryInstall())
        b.drained(save)
        val nextInstall = requireNotNull(shared.tryInstall())
        b.drained(save) // stale completion does not release the new installer.
        assertTrue(shared.ownsInstall(nextInstall))
        assertNull(shared.trySave())
        assertTrue(shared.releaseInstallAfterKnownDrain(nextInstall))
    }

    @Test fun selectedWitnessRechecksEachBoundaryAndDenialConsumesAllLaterPhases() {
        for (deniedPhase in 0..3) for (deniedRead in listOf(false, true)) {
            var read = true
            var write = true
            var captures = 0
            var opens = 0
            var readbacks = 0
            val witness = RecoveryUriGrant({ read }, { write })
            assertTrue(witness.current())
            fun deny(phase: Int) {
                if (phase == deniedPhase) {
                    if (deniedRead) read = false else write = false
                }
            }
            deny(0)
            val claimed = witness.claim()
            if (claimed) {
                deny(1)
                if (runCatching { witness.beforeCapture(); captures++ }.isSuccess) {
                    deny(2)
                    if (runCatching { witness.beforeWrite(); opens++ }.isSuccess) {
                        deny(3)
                        runCatching { witness.beforeReadback(); readbacks++ }
                    }
                }
            }
            assertEquals(if (deniedPhase >= 2) 1 else 0, captures)
            assertEquals(if (deniedPhase == 3) 1 else 0, opens)
            assertEquals(0, readbacks)
            read = true; write = true
            assertFalse(witness.claim())
            assertTrue(runCatching { witness.beforeCapture() }.isFailure)
            assertTrue(runCatching { witness.beforeWrite() }.isFailure)
            assertTrue(runCatching { witness.beforeReadback() }.isFailure)
        }
        val good = RecoveryUriGrant({ true }, { true })
        assertTrue(good.claim())
        good.beforeCapture()
        good.beforeWrite()
        good.beforeReadback()
        assertTrue(runCatching { good.beforeReadback() }.isFailure)
    }

    @Test fun updaterIdleFallbackAndUnknownLocalInstallStateNeverAuthorizeSave() {
        // Genuine typed observation shape; this is not a native PM/marker test.
        val observed = AndroidOriginalUpdateRuntime.Bound.UiObservation(
            state = OriginalUpdateOwner.State.Idle,
            admission = OriginalUpdateOwner.UiAdmission(held = false, canStart = true, canEnableConsent = true),
            consent = null, trusted = true, restartPending = false, permissionAllowed = null, pending = null
        )
        val ready = OriginalUpdateUiState(loaded = true, channelReady = true, observed = observed)
        assertTrue(recoverySaveUpdaterReady(ready))
        val missing = ready.copy(observed = null)
        // Old UI projection reports Idle even for a missing native observation.
        assertSame(OriginalUpdateOwner.State.Idle, missing.state)
        assertFalse(recoverySaveUpdaterReady(missing))
        assertFalse(recoverySaveUpdaterReady(missing.copy(channelReady = false)))
        assertFalse(recoverySaveUpdaterReady(ready.copy(channelReady = false)))
        assertFalse(recoverySaveUpdaterReady(ready.copy(loaded = false)))
        assertFalse(recoverySaveUpdaterReady(ready.copy(busy = true)))
        assertFalse(recoverySaveUpdaterReady(ready.copy(observed = observed.copy(trusted = false))))
        assertFalse(recoverySaveUpdaterReady(ready.copy(observed = observed.copy(restartPending = true))))
        assertFalse(recoverySaveUpdaterReady(ready.copy(observed = observed.copy(
            admission = OriginalUpdateOwner.UiAdmission(held = true, canStart = false, canEnableConsent = false)))))
        assertFalse(recoverySaveUpdaterReady(ready.copy(observed = observed.copy(state = OriginalUpdateOwner.State.Unavailable))))
    }
}
