package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.launch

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
        for(sdk in listOf(24,28,29,34)){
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
    @Test fun exactMalformedEnvelopePoisonsCurrentBeforeOrDuringCallNeverStaleOrReported() {
        val reserved=gate()
        assertFalse(reserved.malformed(id,"34".repeat(32)))
        assertFalse(reserved.malformed(id+1,nonce))
        assertTrue(reserved.malformed(id,nonce))
        assertEquals(OriginalInstallerCallbackGate.State.Hold,reserved.state())
        assertFalse(reserved.beginCommit())
        val active=gate()
        assertTrue(active.beginCommit())
        assertTrue(active.pending(id,nonce,action()))
        assertFalse(active.malformed(id+1,nonce))
        assertTrue(active.malformed(id,nonce))
        assertFalse(active.commitReturned(true,true))
        assertEquals(OriginalInstallerCallbackGate.State.Hold,active.state())
        val terminal=gate()
        assertTrue(terminal.beginCommit());assertTrue(terminal.terminal(id,nonce,0))
        assertFalse(terminal.terminal(id,nonce,0)) // exact duplicate is inert
        assertTrue(terminal.malformed(id,nonce))
        assertFalse(terminal.commitReturned(true,true))
        assertEquals(OriginalInstallerCallbackGate.State.Hold,terminal.state())
        val reported=gate()
        assertTrue(reported.beginCommit());assertTrue(reported.terminal(id,nonce,0))
        assertTrue(reported.commitReturned(true,true))
        assertFalse(reported.malformed(id,nonce))
        assertEquals(OriginalInstallerCallbackGate.State.Reported(OriginalInstallerCallbackGate.Terminal.SUCCESS_REPORTED),reported.state())
    }
    @Test fun atomicNoCallRetirementCannotRacePastCommitAdmissionOrRepeat() {
        val retired=gate()
        assertTrue(retired.retireReservedNoCall())
        assertFalse(retired.beginCommit());assertFalse(retired.retireReservedNoCall())
        val attempted=gate()
        assertTrue(attempted.beginCommit())
        assertFalse(attempted.retireReservedNoCall())
        attempted.detach()
        assertFalse(attempted.retireReservedNoCall())
        val detached=gate()
        detached.detach()
        assertTrue(detached.retireReservedNoCall())
        assertFalse(detached.retireReservedNoCall());assertFalse(detached.beginCommit())
    }
    @Test fun contradictoryTerminalBeforePhysicalDrainHoldsButExactDuplicateIsInert() {
        val exact=gate()
        assertTrue(exact.beginCommit());assertTrue(exact.terminal(id,nonce,0))
        assertFalse(exact.terminal(id,nonce,0));assertTrue(exact.commitReturned(true,true))
        val contradictory=gate()
        assertTrue(contradictory.beginCommit());assertTrue(contradictory.terminal(id,nonce,1))
        assertFalse(contradictory.terminal(id,nonce,2))
        assertFalse(contradictory.commitReturned(true,true))
        val pendingAfterTerminal=gate()
        assertTrue(pendingAfterTerminal.beginCommit());assertTrue(pendingAfterTerminal.terminal(id,nonce,0))
        assertFalse(pendingAfterTerminal.pending(id,nonce,action()))
        assertFalse(pendingAfterTerminal.commitReturned(true,true))
        for(sdk in listOf(23,35,36,37))assertTrue(runCatching{gate(sdk)}.isFailure)
    }
    @Test fun conflictingExactPendingAfterDrainPoisonsBeforeUserCanConsume() {
        val same=gate()
        assertTrue(same.beginCommit());assertTrue(same.pending(id,nonce,action()))
        assertTrue(same.commitReturned(true,true))
        val exact=(same.state() as OriginalInstallerCallbackGate.State.Pending).exact
        assertFalse(same.pending(id,nonce,action()))
        assertSame(exact,(same.state() as OriginalInstallerCallbackGate.State.Pending).exact)
        val conflict=gate()
        assertTrue(conflict.beginCommit());assertTrue(conflict.pending(id,nonce,action()))
        assertTrue(conflict.commitReturned(true,true))
        val stale=(conflict.state() as OriginalInstallerCallbackGate.State.Pending).exact
        assertFalse(conflict.pending(id,nonce,action().copy(uid=1001)))
        assertEquals(OriginalInstallerCallbackGate.State.Hold,conflict.state())
        assertNull(conflict.consumePending(stale,action(),true))
    }
    @Test fun currentCallbackFatalOrCancellationPoisonsBeforeOriginalThrowableEscapes() {
        for(failure in listOf(AssertionError("synthetic"),java.util.concurrent.CancellationException("synthetic"))){
            val current=gate()
            assertTrue(current.beginCommit());assertTrue(current.terminal(id,nonce,0))
            val thrown=runCatching{
                AndroidOriginalInstallerCallback.captureExactCurrent(current,id,nonce){throw failure}
            }.exceptionOrNull()
            assertSame(failure,thrown)
            assertFalse(current.commitReturned(true,true))
            assertEquals(OriginalInstallerCallbackGate.State.Hold,current.state())
        }
    }
    @Test fun actualCoroutineCancellationDuringBlockedSenderRetrievalPreventsClaimAndCall()=kotlinx.coroutines.runBlocking {
        val inside=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val calls=java.util.concurrent.atomic.AtomicInteger()
        val callback=gate()
        val worker=launch(kotlinx.coroutines.Dispatchers.Default){
            val job=kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!
            // Synthetic blocking sender retrieval, not a real PendingIntent.
            inside.countDown()
            assertTrue(release.await(5,java.util.concurrent.TimeUnit.SECONDS))
            if(callback.beginCommitForActiveJob(job)!=null)calls.incrementAndGet()
        }
        try{
            assertTrue(inside.await(5,java.util.concurrent.TimeUnit.SECONDS))
            worker.cancel()
            release.countDown()
            worker.join()
            assertEquals(0,calls.get())
            assertEquals(OriginalInstallerCallbackGate.State.Reserved,callback.state())
            assertTrue(callback.retireReservedNoCall())
        }finally{release.countDown();worker.cancel()}
    }
    @Test fun fakeGrantReturningConstructedClaimCannotReachModeledCallAndExactOnlyOnce() {
        val actualJob=kotlinx.coroutines.Job()
        val callback=gate()
        try{
            val issued=callback.beginCommitForActiveJob(actualJob)?:error("exact native claim unavailable")
            val fakeGrant:()->OriginalInstallerCallbackGate.NativeClaim={OriginalInstallerCallbackGate.NativeClaim()}
            val calls=java.util.concurrent.atomic.AtomicInteger()
            if(callback.consumeNativeClaim(fakeGrant()))calls.incrementAndGet()
            assertEquals(0,calls.get())
            if(callback.consumeNativeClaim(issued))calls.incrementAndGet()
            assertEquals(1,calls.get())
            assertFalse(callback.consumeNativeClaim(issued))
            assertFalse(callback.retireReservedNoCall())
        }finally{actualJob.cancel()}
    }
    @Test fun unexpectedExactStatusBeforeNativeSenderConsumptionHoldsWithoutCall() {
        val job=kotlinx.coroutines.Job()
        val callback=gate()
        try{
            val claim=callback.beginCommitForActiveJob(job)!!
            assertTrue(callback.terminal(id,nonce,0))
            assertFalse(callback.consumeNativeClaim(claim))
            assertFalse(callback.commitReturned(false,false))
            assertEquals(OriginalInstallerCallbackGate.State.Hold,callback.state())
        }finally{job.cancel()}
    }
    @Test fun actualPendingAdmissionChecksBothJobsAtOneExactGateAndNoReplay() {
        val worker=kotlinx.coroutines.Job();val canceledCaller=kotlinx.coroutines.Job()
        val caller=kotlinx.coroutines.Job();val canceledWorker=kotlinx.coroutines.Job()
        try{
            val g=gate();assertTrue(g.beginCommit());assertTrue(g.pending(id,nonce,action()))
            assertTrue(g.commitReturned(true,true))
            val exact=(g.state() as OriginalInstallerCallbackGate.State.Pending).exact
            canceledCaller.cancel();canceledWorker.cancel()
            assertNull(g.consumePendingForActiveJobs(exact,action(),worker,canceledCaller))
            assertNull(g.consumePendingForActiveJobs(exact,action(),canceledWorker,caller))
            assertNull(g.consumePendingForActiveJobs(OriginalInstallerCallbackGate.PendingAction(action()),action(),worker,caller))
            assertSame(exact,(g.state() as OriginalInstallerCallbackGate.State.Pending).exact)
            assertEquals(action(),g.consumePendingForActiveJobs(exact,action(),worker,caller))
            assertNull(g.consumePendingForActiveJobs(exact,action(),worker,caller))
            val detached=gate();assertTrue(detached.beginCommit());assertTrue(detached.pending(id,nonce,action()))
            assertTrue(detached.commitReturned(true,true))
            val stale=(detached.state() as OriginalInstallerCallbackGate.State.Pending).exact
            detached.detach()
            assertNull(detached.consumePendingForActiveJobs(stale,action(),worker,caller))
        }finally{worker.cancel();caller.cancel()}
    }
    @Test fun exactAdmittedCallerCannotBeReplacedByAnotherActiveJob() {
        val admitted=kotlinx.coroutines.Job();val substitute=kotlinx.coroutines.Job()
        try{
            assertTrue(OriginalInstallerCallbackGate.sameActiveJob(admitted,admitted))
            assertFalse(OriginalInstallerCallbackGate.sameActiveJob(admitted,substitute))
            assertFalse(OriginalInstallerCallbackGate.sameActiveJob(admitted,null))
            admitted.cancel()
            assertFalse(OriginalInstallerCallbackGate.sameActiveJob(admitted,admitted))
            assertTrue(substitute.isActive)
            assertFalse(OriginalInstallerCallbackGate.sameActiveJob(admitted,substitute))
        }finally{admitted.cancel();substitute.cancel()}
    }
}
