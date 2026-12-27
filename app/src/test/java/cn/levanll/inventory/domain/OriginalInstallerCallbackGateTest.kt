package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class OriginalInstallerCallbackGateTest {
    private val nonce="12".repeat(32)
    private val id=42
    private fun gate(sdk:Int=34)=OriginalInstallerCallbackGate(id,nonce,sdk)
    private fun action(sdk:Int=34)=OriginalInstallerCallbackGate.PrivilegedAction(
        if(sdk<=28)"android.content.pm.action.CONFIRM_PERMISSIONS" else "android.content.pm.action.CONFIRM_INSTALL",
        "com.android.packageinstaller","com.android.packageinstaller.InstallStart",1000,id,true,true)
    @Test fun synchronousPendingCannotLaunchBeforeCallAndExactHandleDrain() {
        val g=gate();val a=action()
        assertFalse(g.pending(id,nonce,a));assertTrue(g.beginCommit())
        assertFalse(g.beginCommit());assertFalse(g.pending(id+1,nonce,a))
        assertFalse(g.pending(id,"34".repeat(32),a));assertTrue(g.pending(id,nonce,a))
        assertFalse(g.pending(id,nonce,a))
        assertEquals(OriginalInstallerCallbackGate.State.InFlight,g.state())
        assertTrue(g.commitReturned(true,true))
        val p=(g.state() as OriginalInstallerCallbackGate.State.Pending).exact
        assertNull(g.consumePending(p,a,false))
        assertNull(g.consumePending(OriginalInstallerCallbackGate.PendingAction(a),a,true))
        assertEquals(a,g.consumePending(p,a,true))
        assertNull(g.consumePending(p,a,true))
        assertTrue(g.terminal(id,nonce,0))
        assertEquals(OriginalInstallerCallbackGate.State.Reported(OriginalInstallerCallbackGate.Terminal.SUCCESS_REPORTED),g.state())
        assertFalse(g.terminal(id,nonce,0))
    }
    @Test fun synchronousTerminalNeverOverridesThrowOrUndrainedPhysicalCleanup() {
        for(pair in listOf(false to true,true to false,false to false)){
            val g=gate();assertTrue(g.beginCommit());assertTrue(g.pending(id,nonce,action()))
            assertTrue(g.terminal(id,nonce,0))
            assertEquals(OriginalInstallerCallbackGate.State.InFlight,g.state())
            assertFalse(g.commitReturned(pair.first,pair.second))
            assertEquals(OriginalInstallerCallbackGate.State.Hold,g.state())
            assertFalse(g.terminal(id,nonce,0))
        }
        val g=gate();assertTrue(g.beginCommit());assertTrue(g.pending(id,nonce,action()))
        assertTrue(g.terminal(id,nonce,3));assertTrue(g.commitReturned(true,true))
        assertEquals(OriginalInstallerCallbackGate.State.Reported(OriginalInstallerCallbackGate.Terminal.FAILED_REPORTED),g.state())
    }
    @Test fun wrongActionPrivilegeAndFreshIdentityHoldWithoutAnyLaunch() {
        for(bad in listOf(action(24),action().copy(systemOnly=false),action().copy(installPermission=false),
            action().copy(sessionId=id+1),action().copy(uid=0),action().copy(activityName="not qualified"))){
            val g=gate();assertTrue(g.beginCommit());assertFalse(g.pending(id,nonce,bad))
            assertFalse(g.commitReturned(true,true))
            assertEquals(OriginalInstallerCallbackGate.State.Hold,g.state())
        }
        for(sdk in listOf(24,28,29,34,35,36)){
            val g=gate(sdk);assertTrue(g.beginCommit());assertTrue(g.pending(id,nonce,action(sdk)))
            assertTrue(g.commitReturned(true,true))
            val p=(g.state() as OriginalInstallerCallbackGate.State.Pending).exact
            assertNull(g.consumePending(p,action(sdk).copy(uid=1001),true))
            assertEquals(OriginalInstallerCallbackGate.State.Hold,g.state())
            assertNull(g.consumePending(p,action(sdk),true))
        }
    }
    @Test fun revokeAndUnknownCurrentStatusDoNotInferCommittedCancellationOrSuccess() {
        val g=gate();assertTrue(g.beginCommit());assertTrue(g.pending(id,nonce,action()))
        g.detach();assertFalse(g.commitReturned(true,true));assertFalse(g.terminal(id,nonce,0))
        assertEquals(OriginalInstallerCallbackGate.State.Detached,g.state())
        val h=gate();assertTrue(h.beginCommit());assertFalse(h.terminal(id,nonce,999))
        assertFalse(h.commitReturned(true,true))
        assertEquals(OriginalInstallerCallbackGate.State.Hold,h.state())
    }
}
