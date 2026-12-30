package cn.levanll.inventory.domain

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Pure exact no-call reconciliation model; no APK, Session or marker I/O. */
class OriginalPrecommitReconciliationTest {
    private val policy=OriginalUpdateCheckPolicy
    private val trigger=OriginalUpdateCheckPolicy.Trigger.MANUAL
    private val installed=OriginalUpdateOwner.Installed(OriginalUpdateTrust.PACKAGE,"1.4.4",10)
    private val candidate=OriginalUpdateTrust.Candidate(
        OriginalUpdateTrust.Descriptor("1.4.5",11,"12".repeat(20),"InventoryLedger-1.4.5.apk",12345L,"ab".repeat(32)),
        "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/InventoryLedger-1.4.5.apk")
    private class Store:OriginalUpdateOwner.Store {
        private val values=mutableMapOf<String,Any?>(OriginalUpdateCheckPolicy.ENABLED to true)
        @Synchronized override fun snapshot():Map<String,Any?> = values.toMap()
        @Synchronized override fun compareAndCommit(expected:OriginalUpdateCheckPolicy.Observed,
            mutation:OriginalUpdateOwner.Mutation):OriginalUpdateOwner.Commit {
            if(OriginalUpdateCheckPolicy.observe(values)!=expected)return OriginalUpdateOwner.Commit.CONFLICT
            when(mutation){
                is OriginalUpdateOwner.Mutation.ReserveAttempt->values[OriginalUpdateCheckPolicy.LAST_CHECK]=mutation.last
                is OriginalUpdateOwner.Mutation.SetConsent->values[OriginalUpdateCheckPolicy.ENABLED]=mutation.enabled
            }
            return OriginalUpdateOwner.Commit.DURABLE
        }
    }
    private fun checked():OriginalInstallTrust.Checked {
        val p=OriginalUpdateTrust.PACKAGE;val signer=listOf(OriginalUpdateTrust.SIGNER)
        return OriginalInstallTrust.check(candidate,OriginalInstallTrust.Identity(p,"1.4.4",10L,signer,false),
            OriginalInstallTrust.ArchiveObservation(candidate.descriptor.bytes,candidate.descriptor.sha256,
                OriginalInstallTrust.Identity(p,"1.4.5",11L,signer,false),true))!!
    }

    @Test fun exactKnownNoCallClearReconcilesOnlyItsReservedActorAfterRevocationAndDrain()=runBlocking{
        withTimeout(15_000){
            val store=Store()
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){ticket,gate,_->
                if(gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.LATEST)&&
                    gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.DESCRIPTOR)&&gate.current(ticket))
                    candidate else null
            }
            val downloaded=CompletableDeferred<Unit>()
            val ready=CompletableDeferred<Unit>()
            val reserved=CompletableDeferred<Unit>()
            val release=CompletableDeferred<Unit>()
            val reconciled=CompletableDeferred<Boolean>()
            try{
                assertTrue(owner.start(trigger,installed))
                val receipt=withTimeout(5000){
                    while(true){
                        val s=owner.state()
                        if(s is OriginalUpdateOwner.State.Verified)return@withTimeout s.receipt
                        delay(1)
                    }
                    @Suppress("UNREACHABLE_CODE") error("unreachable")
                }
                while(owner.select(receipt)==null)delay(1)
                assertTrue(owner.beginDownload(receipt){grant->
                    val checked=checked()
                    assertTrue(grant.authorize(grant.selection,OriginalBoundedTransport.Purpose.APK))
                    val source=OriginalPrivateFileStage.Receipt(grant.selection,Any(),checked.archive.bytes,checked.archive.sha256)
                    assertTrue(grant.accept(source,checked));downloaded.complete(Unit)
                    assertTrue(grant.awaitPrepare())
                    val target=OriginalInstallFence.from(checked)!!
                    val session=OriginalInstallFence.Session(32,456L)
                    val token=Any()
                    var issued:OriginalInstallFence.ClearedBeforeCommit?=null
                    val created=OriginalInstallFence.Created(
                        OriginalInstallFence.Record(target,OriginalInstallFence.Phase.CREATED,session),token){proof->
                        if(issued===proof){issued=null;true}else false
                    }
                    val prepared=OriginalUpdateOwner.PreparedInstall(
                        AndroidOriginalSessionStager.StagedReceipt(source,checked,created),created)
                    assertTrue(grant.publishStaged(prepared));ready.complete(Unit)
                    assertTrue(grant.awaitConfirm())
                    val retirement=OriginalPrivateFileStage.RetirementWitness(source)
                    val retired=OriginalInstallFence.SourceRetired(
                        OriginalInstallFence.Record(target,OriginalInstallFence.Phase.SOURCE_RETIRED,session),created,retirement)
                    val reservation=OriginalInstallFence.CommitReservation(
                        OriginalInstallFence.Record(target,OriginalInstallFence.Phase.COMMIT_RESERVED,session),retired)
                    val permit=grant.reserveInstall(prepared,reservation,checked)!!
                    reserved.complete(Unit)
                    withContext(NonCancellable){
                        release.await()
                        val wrong=OriginalInstallFence.ClearedBeforeCommit(reservation.record,created,session,retirement,Any())
                        assertFalse(grant.reconcileBeforeCommit(permit,wrong))
                        val forged=OriginalPrivateFileStage.RetirementWitness(source)
                        assertFalse(grant.reconcileBeforeCommit(permit,
                            OriginalInstallFence.ClearedBeforeCommit(reservation.record,created,session,forged,token)))
                        val clear=OriginalInstallFence.ClearedBeforeCommit(reservation.record,created,session,retirement,token)
                        issued=clear
                        val sameFields=OriginalInstallFence.ClearedBeforeCommit(reservation.record,created,session,retirement,token)
                        assertFalse(grant.reconcileBeforeCommit(permit,sameFields))
                        val exact=grant.reconcileBeforeCommit(permit,clear)
                        assertNull(issued)
                        assertFalse(grant.reconcileBeforeCommit(permit,clear))
                        reconciled.complete(exact)
                    }
                })
                downloaded.await()
                val choice=(owner.state() as OriginalUpdateOwner.State.Downloaded).selection
                assertTrue(owner.requestPrepareInstall(choice));ready.await()
                assertTrue(owner.requestConfirmInstall(choice));reserved.await()
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(true))
                val disable=async(start=CoroutineStart.UNDISPATCHED){owner.changeConsent(false)}
                while(store.snapshot()[policy.ENABLED]!=false)delay(1)
                assertFalse(owner.start(trigger,installed))
                release.complete(Unit)
                assertTrue(reconciled.await())
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,disable.await())
                assertEquals(false,store.snapshot()[policy.ENABLED])
                // Exact no-call clear is not consent. Explicit re-enable only
                // after actual old Job drain permits a later independent check.
                assertFalse(owner.start(trigger,installed))
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,owner.changeConsent(true))
                assertTrue(owner.start(trigger,installed))
            }finally{release.complete(Unit);owner.dispose();scope.cancel()}
        }
    }
    @Test fun productionOwnerCannotPublishFakeCreatedEvenWithAlwaysTrueConsumer()=runBlocking{
        withTimeout(15_000){
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,Store(),{100L},requiresNativeMarker=true){ticket,gate,_->
                if(gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.LATEST)&&
                    gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.DESCRIPTOR)&&gate.current(ticket))
                    candidate else null
            }
            val downloaded=CompletableDeferred<Unit>()
            val rejected=CompletableDeferred<Boolean>()
            try{
                assertTrue(owner.start(trigger,installed))
                val receipt=withTimeout(5000){
                    while(true){
                        val s=owner.state()
                        if(s is OriginalUpdateOwner.State.Verified)return@withTimeout s.receipt
                        delay(1)
                    }
                    @Suppress("UNREACHABLE_CODE") error("unreachable")
                }
                while(owner.select(receipt)==null)delay(1)
                assertTrue(owner.beginDownload(receipt){grant->
                    val check=checked()
                    assertTrue(grant.authorize(grant.selection,OriginalBoundedTransport.Purpose.APK))
                    val source=OriginalPrivateFileStage.Receipt(grant.selection,Any(),check.archive.bytes,check.archive.sha256)
                    assertTrue(grant.accept(source,check));downloaded.complete(Unit)
                    assertTrue(grant.awaitPrepare())
                    var invoked=false
                    val fake=OriginalInstallFence.Created(OriginalInstallFence.Record(
                        OriginalInstallFence.from(check)!!,OriginalInstallFence.Phase.CREATED,
                        OriginalInstallFence.Session(32,456L)),Any()){invoked=true;true}
                    val prepared=OriginalUpdateOwner.PreparedInstall(
                        AndroidOriginalSessionStager.StagedReceipt(source,check,fake),fake)
                    rejected.complete(!grant.publishStaged(prepared)&&!invoked)
                })
                downloaded.await()
                val choice=(owner.state() as OriginalUpdateOwner.State.Downloaded).selection
                assertTrue(owner.requestPrepareInstall(choice))
                assertTrue(rejected.await())
                assertFalse(owner.requestConfirmInstall(choice))
            }finally{owner.dispose();scope.cancel()}
        }
    }
}
