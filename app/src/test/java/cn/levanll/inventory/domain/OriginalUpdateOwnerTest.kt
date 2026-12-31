package cn.levanll.inventory.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class OriginalUpdateOwnerTest {
    private val p = OriginalUpdateCheckPolicy
    private val t = OriginalUpdateTrust
    private val manual = OriginalUpdateCheckPolicy.Trigger.MANUAL
    private val auto = OriginalUpdateCheckPolicy.Trigger.AUTO
    private val installed = OriginalUpdateOwner.Installed(t.PACKAGE, "1.4.4", 10)
    private val day = p.INTERVAL_MS
    private fun candidate() = OriginalUpdateTrust.Candidate(
        OriginalUpdateTrust.Descriptor("1.4.5", 11, "12".repeat(20), "InventoryLedger-1.4.5.apk", 12345, "ab".repeat(32)),
        "https://github.com/Levanll/InventoryLedger/releases/download/v1.4.5/InventoryLedger-1.4.5.apk"
    )

    /** Synthetic atomic durable store model; no Android preferences. */
    private class FakeStore(initial: Map<String, Any?>) : OriginalUpdateOwner.Store {
        private val values = initial.toMutableMap()
        private val history = mutableListOf<OriginalUpdateOwner.Mutation>()
        var nextCommit = OriginalUpdateOwner.Commit.DURABLE
        var mutateOnUnverified = false
        var throwSnapshot = false
        var afterMutation: ((OriginalUpdateOwner.Mutation) -> Unit)? = null
        var afterSnapshot: (() -> Unit)? = null
        @Synchronized override fun snapshot(): Map<String, Any?> {
            if (throwSnapshot) throw IllegalStateException("synthetic store")
            val captured = values.toMap()
            afterSnapshot?.invoke()
            return captured
        }
        @Synchronized override fun compareAndCommit(expected: OriginalUpdateCheckPolicy.Observed,
                                                     mutation: OriginalUpdateOwner.Mutation): OriginalUpdateOwner.Commit {
            if (OriginalUpdateCheckPolicy.observe(values) != expected) return OriginalUpdateOwner.Commit.CONFLICT
            val result = nextCommit
            nextCommit = OriginalUpdateOwner.Commit.DURABLE
            history.add(mutation)
            if (result == OriginalUpdateOwner.Commit.DURABLE ||
                (result == OriginalUpdateOwner.Commit.UNVERIFIED && mutateOnUnverified)) {
                when (mutation) {
                    is OriginalUpdateOwner.Mutation.ReserveAttempt ->
                        values[OriginalUpdateCheckPolicy.LAST_CHECK] = mutation.last
                    is OriginalUpdateOwner.Mutation.SetConsent ->
                        values[OriginalUpdateCheckPolicy.ENABLED] = mutation.enabled
                }
            }
            afterMutation?.invoke(mutation)
            return result
        }
        @Synchronized fun history() = history.toList()
        @Synchronized fun external(key: String, value: Any?) { values[key] = value }
    }

    private fun admit(ticket: OriginalUpdateCheckSession.Ticket,
                      gate: OriginalBoundedTransport.CheckOwner): OriginalUpdateTrust.Candidate? {
        if (!gate.authorize(ticket, OriginalUpdateCheckSession.RequestBoundary.LATEST)) return null
        if (!gate.authorize(ticket, OriginalUpdateCheckSession.RequestBoundary.DESCRIPTOR)) return null
        return if (gate.current(ticket)) candidate() else null
    }

    private suspend fun awaitVerified(owner: OriginalUpdateOwner): OriginalUpdateOwner.CandidateReceipt =
        withTimeout(5_000) {
            while (true) {
                val state = owner.state()
                if (state is OriginalUpdateOwner.State.Verified) return@withTimeout state.receipt
                delay(1)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

    private suspend fun awaitSelected(owner: OriginalUpdateOwner, receipt: OriginalUpdateOwner.CandidateReceipt):
        OriginalUpdateOwner.DownloadSelection = withTimeout(5_000) {
        while (true) {
            owner.select(receipt)?.let { return@withTimeout it }
            delay(1)
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    @Test fun exactMissingFalseMalformedConsentNeverWritesOrDispatches() = runBlocking {
        withTimeout(10_000) {
            val calls = AtomicInteger()
            for (raw in listOf(emptyMap(), mapOf(p.ENABLED to false), mapOf(p.ENABLED to "true"),
                mapOf(p.ENABLED to true, p.LAST_CHECK to "0"))) {
                val store = FakeStore(raw)
                val scope = CoroutineScope(coroutineContext + SupervisorJob())
                val owner = OriginalUpdateOwner(scope, Dispatchers.Default, store, { 100L }) { _, _, _ ->
                    calls.incrementAndGet(); candidate()
                }
                try {
                    assertFalse(owner.start(auto, installed)); assertFalse(owner.start(manual, installed))
                    assertTrue(store.history().isEmpty()); assertEquals(raw, store.snapshot())
                } finally { owner.dispose(); scope.cancel() }
            }
            assertEquals(0,calls.get())
        }
    }

    @Test fun persistentCasConflictAndUnverifiedMemoryMutationBlockWithoutRequest() = runBlocking {
        withTimeout(10_000) {
            for (result in listOf(OriginalUpdateOwner.Commit.CONFLICT, OriginalUpdateOwner.Commit.UNVERIFIED)) {
                val store = FakeStore(mapOf(p.ENABLED to true, "unrelated" to "preserve"))
                store.nextCommit = result
                store.mutateOnUnverified = true
                val calls = AtomicInteger()
                val scope = CoroutineScope(coroutineContext + SupervisorJob())
                val owner = OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}) { ticket,gate,_ ->
                    calls.incrementAndGet(); admit(ticket,gate)
                }
                try {
                    assertFalse(owner.start(manual,installed))
                    assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                    assertFalse(owner.start(manual,installed))
                    assertEquals(0,calls.get())
                    assertEquals("preserve",store.snapshot()["unrelated"])
                    assertEquals(1,store.history().size)
                    // Explicit new consent action recovers only after a durable CAS.
                    assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,owner.changeConsent(true))
                    assertTrue(owner.start(manual,installed))
                    awaitVerified(owner)
                    assertEquals(1,calls.get())
                } finally { owner.dispose(); scope.cancel() }
            }
        }
    }

    @Test fun manualAndAutoThrottleExactLegacyFieldsAndBindReceiptToTicketTimestamp() = runBlocking {
        withTimeout(10_000) {
            val store = FakeStore(mapOf(p.ENABLED to true,p.LAST_CHECK to 100L,"other" to 7))
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            var now = 100L + day - 1
            var physicalTicket: OriginalUpdateCheckSession.Ticket? = null
            val owner = OriginalUpdateOwner(scope,Dispatchers.Default,store,{now}) { ticket,gate,_ ->
                physicalTicket=ticket; admit(ticket,gate)
            }
            try {
                assertFalse(owner.start(auto,installed))
                assertEquals(OriginalUpdateOwner.State.Refused(OriginalUpdateCheckPolicy.Denial.THROTTLED),owner.state())
                assertTrue(store.history().isEmpty())
                assertTrue(owner.start(manual,installed))
                val first=awaitVerified(owner)
                assertSame(physicalTicket,first.ticket)
                assertEquals(now,first.reservedLast)
                assertEquals(candidate(),first.completion.candidate)
                val selection=awaitSelected(owner,first)
                assertSame(first,selection.receipt)
                assertTrue(owner.currentSelection(selection))
                assertEquals(7,store.snapshot()["other"])
                assertEquals(listOf(OriginalUpdateOwner.Mutation.ReserveAttempt(now)),store.history())
                now+=day
                assertTrue(owner.start(auto,installed))
                val second=awaitVerified(owner)
                assertNotSame(first,second); assertNotSame(first.ticket,second.ticket)
                assertNull(owner.select(first)); assertFalse(owner.currentSelection(selection))
            } finally { owner.dispose(); scope.cancel() }
        }
    }

    @Test fun consentRevokeThenReenableDrainsPhysicalTaskBeforeTrueAndRejectsLateResult() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val entered=CompletableDeferred<Unit>()
            val release=CompletableDeferred<Unit>()
            val falsePersisted=CompletableDeferred<Unit>()
            store.afterMutation={ m -> if(m==OriginalUpdateOwner.Mutation.SetConsent(false)) falsePersisted.complete(Unit) }
            val calls=AtomicInteger()
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.IO,store,{100L}) { ticket,gate,_ ->
                calls.incrementAndGet()
                assertTrue(gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.LATEST))
                entered.complete(Unit)
                // Deliberately noncooperative blocking physical operation.
                runBlocking { release.await() }
                candidate()
            }
            try {
                assertTrue(owner.start(manual,installed))
                entered.await()
                val off=async(start=CoroutineStart.UNDISPATCHED) { owner.changeConsent(false) }
                falsePersisted.await()
                assertEquals(false,store.snapshot()[p.ENABLED])
                assertFalse(off.isCompleted)
                assertFalse(owner.start(manual,installed))
                val on=async(start=CoroutineStart.UNDISPATCHED) { owner.changeConsent(true) }
                assertFalse(on.isCompleted)
                assertEquals(false,store.snapshot()[p.ENABLED])
                assertFalse(store.history().contains(OriginalUpdateOwner.Mutation.SetConsent(true)))
                release.complete(Unit)
                assertEquals(OriginalUpdateOwner.ConsentResult.DETACHED,off.await())
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,on.await())
                assertEquals(true,store.snapshot()[p.ENABLED])
                assertEquals(OriginalUpdateOwner.State.Idle,owner.state())
                assertEquals(1,calls.get())
            } finally { release.complete(Unit); owner.dispose(); scope.cancel() }
        }
    }

    @Test fun externalAbaEventDetachesEvenWhenObservedValueReturnsToTrue() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.IO,store,{100L}) { ticket,gate,_ ->
                assertTrue(gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.LATEST))
                entered.complete(Unit); runBlocking { release.await() }
                candidate()
            }
            try {
                assertTrue(owner.start(manual,installed)); entered.await()
                store.external(p.ENABLED,false); owner.externalPreferenceMutation()
                store.external(p.ENABLED,true); owner.externalPreferenceMutation()
                assertFalse(owner.start(manual,installed))
                release.complete(Unit)
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertFalse(owner.start(manual,installed))
                assertEquals(listOf(OriginalUpdateOwner.Mutation.ReserveAttempt(100)),store.history())
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,owner.changeConsent(true))
                assertEquals(OriginalUpdateOwner.State.Idle,owner.state())
            } finally { release.complete(Unit); owner.dispose(); scope.cancel() }
        }
    }

    @Test fun exactCancelDetachesBeforePhysicalDrainAndDoesNotWriteConsent() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.IO,store,{100L}) { ticket,gate,_ ->
                assertTrue(gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.LATEST))
                entered.complete(Unit);runBlocking { release.await() }
                candidate()
            }
            try {
                assertTrue(owner.start(manual,installed));entered.await()
                val exact=(owner.state() as OriginalUpdateOwner.State.Checking).ticket
                assertFalse(owner.cancelCheck(OriginalUpdateCheckSession.Ticket()))
                val cancel=async(start=CoroutineStart.UNDISPATCHED){owner.cancelCheck(exact)}
                assertFalse(cancel.isCompleted)
                assertFalse(owner.start(manual,installed))
                release.complete(Unit);assertTrue(cancel.await())
                assertFalse(owner.cancelCheck(exact))
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertEquals(listOf(OriginalUpdateOwner.Mutation.ReserveAttempt(100)),store.history())
            } finally {release.complete(Unit); owner.dispose();scope.cancel()}
        }
    }

    @Test fun freshTimestampMismatchAtBoundaryCannotPublishFabricatedCandidate() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true));val done=CompletableDeferred<Unit>()
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}) {ticket,gate,_ ->
                assertTrue(gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.LATEST))
                store.external(p.LAST_CHECK,101L)
                assertFalse(gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.DESCRIPTOR))
                done.complete(Unit)
                candidate()
            }
            try {
                assertTrue(owner.start(manual,installed));done.await()
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertFalse(owner.start(manual,installed))
            } finally {owner.dispose();scope.cancel()}
        }
    }

    @Test fun revokedCandidateSelectionAndSameValueConsentCannotRebindReceipt() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){ticket,gate,_->admit(ticket,gate)}
            try {
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner);val choice=awaitSelected(owner,receipt)
                assertTrue(owner.currentSelection(choice))
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,owner.changeConsent(true))
                assertFalse(owner.currentSelection(choice));assertNull(owner.select(receipt))
                assertEquals(OriginalUpdateOwner.State.Idle,owner.state())
            } finally {owner.dispose();scope.cancel()}
        }
    }

    @Test fun failedConsentWriteAndStoreReadErrorNeverEnableNetwork() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to false))
            store.nextCommit=OriginalUpdateOwner.Commit.UNVERIFIED
            store.mutateOnUnverified=true
            val calls=AtomicInteger()
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){_,_,_->calls.incrementAndGet();candidate()}
            try {
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(true))
                assertEquals(true,store.snapshot()[p.ENABLED]) // failure may affect memory
                assertFalse(owner.start(manual,installed));assertEquals(0,calls.get())
                store.throwSnapshot=true
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(false))
                assertFalse(owner.start(manual,installed));assertEquals(0,calls.get())
            } finally {owner.dispose();scope.cancel()}
        }
    }

    @Test fun cancelledScopeAfterVerifiedAndDrainedCannotMintOrReuseSelection() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){ticket,gate,_->admit(ticket,gate)}
            try {
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner)
                val choice=awaitSelected(owner,receipt) // physical Job drained
                assertTrue(owner.currentSelection(choice))
                scope.cancel() // no dispose callback
                assertNull(owner.select(receipt))
                assertFalse(owner.currentSelection(choice))
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertFalse(owner.start(manual,installed))
                assertEquals(OriginalUpdateOwner.ConsentResult.DETACHED,owner.changeConsent(true))
            } finally {owner.dispose();scope.cancel()}
        }
    }

    @Test fun scopeCancelledInsideFreshAuthorizationSnapshotCannotReturnPermit() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val attempted=CompletableDeferred<Boolean>()
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){ticket,gate,_->
                // Initial current gate passed; the next fresh snapshot
                // synchronously cancels the parent and returns valid values.
                store.afterSnapshot={scope.cancel()}
                attempted.complete(gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.LATEST))
                candidate()
            }
            try {
                assertTrue(owner.start(manual,installed))
                assertFalse(attempted.await())
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
            } finally {owner.dispose();scope.cancel()}
        }
    }

    @Test fun scopeCancelledDuringReservationCommitCannotAttachOrStartPhysicalJob() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val calls=AtomicInteger()
            store.afterMutation={ mutation ->
                if (mutation is OriginalUpdateOwner.Mutation.ReserveAttempt) scope.cancel()
            }
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){_,_,_->
                calls.incrementAndGet();candidate()
            }
            try {
                assertFalse(owner.start(manual,installed))
                assertEquals(0,calls.get())
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertEquals(100L,store.snapshot()[p.LAST_CHECK])
            } finally {owner.dispose();scope.cancel()}
        }
    }

    @Test fun scopeCancelledInsideSelectionOrConsentSnapshotCannotGrantAuthority() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){ticket,gate,_->admit(ticket,gate)}
            try {
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner);val choice=awaitSelected(owner,receipt)
                store.afterSnapshot={scope.cancel()}
                assertFalse(owner.currentSelection(choice))
                assertNull(owner.select(receipt))
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
            } finally {owner.dispose();scope.cancel()}
            val consentStore=FakeStore(mapOf(p.ENABLED to false))
            val consentScope=CoroutineScope(coroutineContext+SupervisorJob())
            consentStore.afterSnapshot={consentScope.cancel()}
            val other=OriginalUpdateOwner(consentScope,Dispatchers.Default,consentStore,{100L}){_,_,_->candidate()}
            try {
                assertEquals(OriginalUpdateOwner.ConsentResult.DETACHED,other.changeConsent(true))
                assertTrue(consentStore.history().isEmpty())
            } finally {other.dispose();consentScope.cancel()}
        }
    }

    @Test fun initiatingCallerCancelledBySnapshotOrClockCannotReserveOrStart() = runBlocking {
        withTimeout(10_000) {
            for (kind in 0..1) {
                val store=FakeStore(mapOf(p.ENABLED to true))
                val scope=CoroutineScope(coroutineContext+SupervisorJob())
                val calls=AtomicInteger()
                lateinit var command:kotlinx.coroutines.Deferred<Boolean>
                if(kind==0) store.afterSnapshot={command.cancel()}
                val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{
                    if(kind==1) command.cancel()
                    100L
                }){_,_,_->calls.incrementAndGet();candidate()}
                try {
                    command=async(start=CoroutineStart.LAZY){owner.start(manual,installed)}
                    command.start()
                    try {command.await();fail("caller cancellation lost")} catch (_:CancellationException) { }
                    assertTrue(store.history().isEmpty())
                    assertEquals(0,calls.get())
                } finally {owner.dispose();scope.cancel()}
            }
        }
    }

    @Test fun initiatingCallerCancelledDuringDurableReservationCannotAttachWork() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val calls=AtomicInteger()
            lateinit var command:kotlinx.coroutines.Deferred<Boolean>
            store.afterMutation={m->if(m is OriginalUpdateOwner.Mutation.ReserveAttempt) command.cancel()}
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){_,_,_->calls.incrementAndGet();candidate()}
            try {
                command=async(start=CoroutineStart.LAZY){owner.start(manual,installed)}
                command.start()
                try {command.await();fail("caller cancellation lost")} catch (_:CancellationException) { }
                assertEquals(100L,store.snapshot()[p.LAST_CHECK])
                assertEquals(0,calls.get())
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertFalse(owner.start(manual,installed))
            } finally {owner.dispose();scope.cancel()}
        }
    }

    @Test fun initiatingConsentCallerCancelledBeforeOrDuringCommitCannotUnblock() = runBlocking {
        withTimeout(10_000) {
            for (kind in 0..1) {
                val store=FakeStore(mapOf(p.ENABLED to false))
                val scope=CoroutineScope(coroutineContext+SupervisorJob())
                val calls=AtomicInteger()
                lateinit var command:kotlinx.coroutines.Deferred<OriginalUpdateOwner.ConsentResult>
                if(kind==0) store.afterSnapshot={command.cancel()}
                else store.afterMutation={m->if(m==OriginalUpdateOwner.Mutation.SetConsent(true)) command.cancel()}
                val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){_,_,_->calls.incrementAndGet();candidate()}
                try {
                    command=async(start=CoroutineStart.LAZY){owner.changeConsent(true)}
                    command.start()
                    try {command.await();fail("caller cancellation lost")} catch (_:CancellationException) { }
                    assertEquals(kind==1,store.snapshot()[p.ENABLED])
                    assertEquals(if(kind==0)0 else 1,store.history().size)
                    assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                    assertFalse(owner.start(manual,installed));assertEquals(0,calls.get())
                } finally {owner.dispose();scope.cancel()}
            }
        }
    }

    @Test fun localOperationCancellationNoVerifiedUpdateAndNoAutomaticRetry() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val done=CompletableDeferred<Unit>()
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){ticket,gate,_->
                assertTrue(gate.authorize(ticket,OriginalUpdateCheckSession.RequestBoundary.LATEST))
                done.complete(Unit);throw CancellationException("synthetic operation")
            }
            try {
                assertTrue(owner.start(manual,installed));done.await()
                withTimeout(5_000) {while(owner.state() !is OriginalUpdateOwner.State.Unavailable) delay(1)}
                assertFalse(owner.start(auto,installed))
                assertEquals(listOf(OriginalUpdateOwner.Mutation.ReserveAttempt(100)),store.history())
            } finally {owner.dispose();scope.cancel()}
        }
    }

    @Test fun physicalQuarantineClearsReceiptAndAllowsOnlyDurableDisable() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val calls=AtomicInteger()
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){ticket,gate,_ ->
                calls.incrementAndGet(); admit(ticket,gate)
            }
            try {
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner)
                val selection=awaitSelected(owner,receipt)
                owner.quarantinePhysical()
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertNull(owner.select(receipt))
                assertFalse(owner.currentSelection(selection))
                assertFalse(owner.start(manual,installed))
                val before=store.history()
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(true))
                assertEquals(before,store.history())
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,owner.changeConsent(false))
                assertEquals(false,store.snapshot()[p.ENABLED])
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(true))
                assertFalse(owner.start(manual,installed))
                assertEquals(1,calls.get())
            } finally { owner.dispose();scope.cancel() }
        }
    }

    @Test fun quarantineDuringDurableDisableCannotEraseRevocation() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val calls=AtomicInteger()
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){_,_,_ ->
                calls.incrementAndGet(); null
            }
            store.afterMutation={m ->
                if(m==OriginalUpdateOwner.Mutation.SetConsent(false)) owner.quarantinePhysical()
            }
            try {
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,owner.changeConsent(false))
                assertEquals(false,store.snapshot()[p.ENABLED])
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(true))
                assertFalse(owner.start(manual,installed))
                assertEquals(0,calls.get())
            } finally { owner.dispose();scope.cancel() }
        }
    }

    private fun checkedCandidate(): OriginalInstallTrust.Checked {
        val c = candidate()
        val old = OriginalInstallTrust.Identity(t.PACKAGE,"1.4.4",10L,listOf(t.SIGNER),false)
        val newer = OriginalInstallTrust.Identity(t.PACKAGE,"1.4.5",11L,listOf(t.SIGNER),false)
        return OriginalInstallTrust.check(c,old,OriginalInstallTrust.ArchiveObservation(
            c.descriptor.bytes,c.descriptor.sha256,newer,true)) ?: error("invalid synthetic fixture")
    }

    @Test fun onePhysicalDownloadGrantSequenceReceiptAndDrainBeforeNewConsent() = runBlocking {
        withTimeout(10_000) {
            val store = FakeStore(mapOf(p.ENABLED to true))
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val owner = OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}) { ticket,gate,_ -> admit(ticket,gate) }
            val held = CompletableDeferred<OriginalUpdateOwner.DownloadGrant>()
            val cleaning = CompletableDeferred<Unit>()
            val drain = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            try {
                assertTrue(owner.start(manual,installed))
                val receipt = awaitVerified(owner)
                // Pure observation ensures the previous check Job actually drained.
                awaitSelected(owner,receipt)
                assertTrue(owner.beginDownload(receipt) { grant ->
                    calls.incrementAndGet()
                    try {
                        val sel=grant.selection
                        assertTrue(grant.current(sel))
                        assertFalse(grant.authorize(sel,OriginalBoundedTransport.Purpose.APK_CDN))
                        assertFalse(grant.authorize(sel,OriginalBoundedTransport.Purpose.LATEST))
                        assertTrue(grant.authorize(sel,OriginalBoundedTransport.Purpose.APK))
                        assertFalse(grant.authorize(sel,OriginalBoundedTransport.Purpose.APK))
                        assertTrue(grant.authorize(sel,OriginalBoundedTransport.Purpose.APK_CDN))
                        assertFalse(grant.authorize(sel,OriginalBoundedTransport.Purpose.APK_CDN))
                        val checked=checkedCandidate()
                        val token=Any()
                        val bad=OriginalPrivateFileStage.Receipt(sel,token,checked.archive.bytes+1L,checked.archive.sha256)
                        assertFalse(grant.accept(bad,checked))
                        val exact=OriginalPrivateFileStage.Receipt(sel,token,checked.archive.bytes,checked.archive.sha256)
                        assertTrue(grant.accept(exact,checked))
                        assertFalse(grant.accept(exact,checked))
                        assertFalse(grant.authorize(sel,OriginalBoundedTransport.Purpose.APK_CDN))
                        held.complete(grant)
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        cleaning.complete(Unit)
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { drain.await() }
                    }
                })
                val grant=held.await()
                val state=owner.state() as OriginalUpdateOwner.State.Downloaded
                assertSame(grant.selection,state.selection.selection)
                assertFalse(owner.beginDownload(receipt){ error("duplicate worker") })
                assertFalse(owner.start(manual,installed))
                assertNull(owner.select(receipt))
                val disable=async { owner.changeConsent(false) }
                cleaning.await()
                while(store.snapshot()[p.ENABLED] != false) delay(1)
                assertFalse(grant.current(grant.selection))
                val enable=async(start=CoroutineStart.UNDISPATCHED) { owner.changeConsent(true) }
                assertFalse(enable.isCompleted)
                assertEquals(false,store.snapshot()[p.ENABLED])
                assertFalse(owner.start(manual,installed))
                drain.complete(Unit)
                assertEquals(OriginalUpdateOwner.ConsentResult.DETACHED,disable.await())
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,enable.await())
                assertFalse(owner.cancelDownload(state.selection))
                assertFalse(grant.authorize(grant.selection,OriginalBoundedTransport.Purpose.APK))
                assertFalse(owner.beginDownload(receipt){error("stale worker")})
                assertEquals(1,calls.get())
            } finally { drain.complete(Unit);owner.dispose();scope.cancel() }
        }
    }

    @Test fun exactDownloadCancelAndTimestampDriftRejectLateReceipt() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}) { ticket,gate,_ -> admit(ticket,gate) }
            val held=CompletableDeferred<OriginalUpdateOwner.DownloadGrant>()
            val release=CompletableDeferred<Unit>()
            val rejected=CompletableDeferred<Boolean>()
            try {
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner)
                awaitSelected(owner,receipt)
                assertTrue(owner.beginDownload(receipt) { grant ->
                    assertTrue(grant.authorize(grant.selection,OriginalBoundedTransport.Purpose.APK))
                    held.complete(grant)
                    release.await()
                    val checked=checkedCandidate()
                    val exact=OriginalPrivateFileStage.Receipt(grant.selection,Any(),checked.archive.bytes,checked.archive.sha256)
                    rejected.complete(!grant.accept(exact,checked))
                })
                val grant=held.await()
                val state=owner.state() as OriginalUpdateOwner.State.Downloading
                store.external(p.LAST_CHECK,101L)
                release.complete(Unit)
                assertTrue(rejected.await())
                assertFalse(grant.current(grant.selection))
                assertFalse(owner.cancelDownload(state.selection))
                assertEquals(OriginalUpdateOwner.State.Unavailable,owner.state())
                assertFalse(owner.start(manual,installed))
            } finally {release.complete(Unit);owner.dispose();scope.cancel()}
        }
    }

    @Test fun explicitDownloadCancelInvalidatesBeforeOwnedWorkerDrain() = runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}) { ticket,gate,_ -> admit(ticket,gate) }
            val held=CompletableDeferred<OriginalUpdateOwner.DownloadGrant>()
            val cleanup=CompletableDeferred<Unit>()
            val drain=CompletableDeferred<Unit>()
            try {
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner)
                awaitSelected(owner,receipt)
                assertTrue(owner.beginDownload(receipt) { grant ->
                    try {held.complete(grant);kotlinx.coroutines.awaitCancellation()}
                    finally {cleanup.complete(Unit);kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){drain.await()}}
                })
                val grant=held.await()
                val state=owner.state() as OriginalUpdateOwner.State.Downloading
                val cancel=async {owner.cancelDownload(state.selection)}
                cleanup.await()
                assertFalse(cancel.isCompleted)
                assertFalse(grant.current(grant.selection))
                assertFalse(owner.start(manual,installed))
                assertFalse(owner.cancelDownload(state.selection))
                assertEquals(true,store.snapshot()[p.ENABLED])
                drain.complete(Unit)
                assertTrue(cancel.await())
                assertFalse(owner.beginDownload(receipt){error("stale")})
            } finally {drain.complete(Unit);owner.dispose();scope.cancel()}
        }
    }

    @Test fun exactPrepareConfirmDurableReservationAndOneCallbackCapability() = runBlocking {
        withTimeout(15_000) {
          for(naturalReturn in listOf(false,true)){
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}) { ticket,gate,_ -> admit(ticket,gate) }
            val downloaded=CompletableDeferred<OriginalUpdateOwner.DownloadGrant>()
            val staged=CompletableDeferred<Unit>()
            val reserved=CompletableDeferred<OriginalInstallerCallbackGate>()
            val permits=AtomicInteger()
            val release=CompletableDeferred<Unit>()
            try {
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner);awaitSelected(owner,receipt)
                assertTrue(owner.beginDownload(receipt){grant->
                val sel=grant.selection
                assertTrue(grant.authorize(sel,OriginalBoundedTransport.Purpose.APK))
                val checked=checkedCandidate()
                val source=OriginalPrivateFileStage.Receipt(sel,Any(),checked.archive.bytes,checked.archive.sha256)
                assertTrue(grant.accept(source,checked))
                downloaded.complete(grant)
                assertTrue(grant.awaitPrepare())
                val target=OriginalInstallFence.from(checked)!!
                val session=OriginalInstallFence.Session(31,123L)
                val created=OriginalInstallFence.Created(
                    OriginalInstallFence.Record(target,OriginalInstallFence.Phase.CREATED,session),Any()){false}
                val native=AndroidOriginalSessionStager.StagedReceipt(source,checked,created)
                val prepared=OriginalUpdateOwner.PreparedInstall(native,created)
                assertTrue(grant.publishStaged(prepared))
                assertFalse(grant.publishStaged(prepared))
                staged.complete(Unit)
                assertTrue(grant.awaitConfirm())
                val retired=OriginalInstallFence.SourceRetired(
                    OriginalInstallFence.Record(target,OriginalInstallFence.Phase.SOURCE_RETIRED,session),created,
                    OriginalPrivateFileStage.RetirementWitness(source))
                val reservation=OriginalInstallFence.CommitReservation(
                    OriginalInstallFence.Record(target,OriginalInstallFence.Phase.COMMIT_RESERVED,session),retired)
                val cloned=OriginalUpdateOwner.PreparedInstall(native,created)
                assertNull(grant.reserveInstall(cloned,reservation,checked))
                val otherCreated=OriginalInstallFence.Created(created.record,Any()){false}
                val otherRetired=OriginalInstallFence.SourceRetired(retired.record,otherCreated,retired.retirement)
                assertNull(grant.reserveInstall(prepared,
                    OriginalInstallFence.CommitReservation(reservation.record,otherRetired),checked))
                val forgedSource=OriginalPrivateFileStage.Receipt(sel,source.fileToken,source.bytes,source.sha256)
                val forgedRetirement=OriginalInstallFence.SourceRetired(retired.record,created,OriginalPrivateFileStage.RetirementWitness(forgedSource))
                assertNull(grant.reserveInstall(prepared,
                    OriginalInstallFence.CommitReservation(reservation.record,forgedRetirement),checked))
                val permit=grant.reserveInstall(prepared,reservation,checked)?:error("no exact synthetic permit")
                permits.incrementAndGet()
                assertNull(grant.reserveInstall(prepared,reservation,checked))
                assertNull(grant.callbackGate(permit,"not nonce",34))
                // A delegated counterfeit can supply arbitrary virtual
                // results but cannot acquire the real issuer's private type.
                var fakeCalls=0
                val counterfeit=object:OriginalUpdateOwner.DownloadGrant by grant {
                    override fun callbackGate(expected:OriginalUpdateOwner.InstallPermit,nonce:String,sdk:Int):OriginalInstallerCallbackGate? {
                        fakeCalls++
                        return OriginalInstallerCallbackGate(31,"ab".repeat(32),34)
                    }
                }
                assertTrue(OriginalUpdateOwner.hasConcreteIssuer(grant))
                assertFalse(OriginalUpdateOwner.hasConcreteIssuer(counterfeit))
                assertEquals(0,fakeCalls)
                val callback=grant.callbackGate(permit,"ab".repeat(32),34)?:error("no callback")
                assertNull(grant.callbackGate(permit,"ab".repeat(32),34))
                reserved.complete(callback)
                if(naturalReturn)release.await() else kotlinx.coroutines.awaitCancellation()
                })
                downloaded.await()
                val choice=(owner.state() as OriginalUpdateOwner.State.Downloaded).selection
                assertFalse(owner.requestConfirmInstall(choice))
                assertTrue(owner.requestPrepareInstall(choice))
                assertFalse(owner.requestPrepareInstall(choice))
                staged.await()
                assertTrue(owner.requestConfirmInstall(choice))
                assertFalse(owner.requestConfirmInstall(choice))
                val callback=reserved.await()
                assertTrue(owner.state() is OriginalUpdateOwner.State.CommitReserved)
                assertFalse(owner.cancelDownload(choice))
                assertFalse(owner.start(manual,installed))
                assertEquals(OriginalInstallerCallbackGate.State.Reserved,callback.state())
                // Pure gate observations only; no native Session/PI call.
                assertTrue(callback.beginCommit())
                val pending=OriginalInstallerCallbackGate.PrivilegedAction(
                    "android.content.pm.action.CONFIRM_INSTALL","com.android.packageinstaller",
                    "com.android.packageinstaller.InstallStart",1000,31,true,true)
                assertTrue(callback.pending(31,"ab".repeat(32),pending))
                assertEquals(OriginalInstallerCallbackGate.State.InFlight,callback.state())
                assertTrue(callback.commitReturned(true,true))
                assertTrue(callback.state() is OriginalInstallerCallbackGate.State.Pending)
                assertFalse(owner.cancelDownload(choice))
                assertFalse(owner.start(manual,installed))
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(true))
                assertEquals(true,store.snapshot()[p.ENABLED])
                if(naturalReturn){
                release.complete(Unit)
                while(owner.state()!=OriginalUpdateOwner.State.Unavailable)delay(1)
                assertFalse(owner.start(manual,installed))
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(true))
                }
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,owner.changeConsent(false))
                assertEquals(OriginalInstallerCallbackGate.State.Detached,callback.state())
                assertFalse(callback.beginCommit())
                assertEquals(false,store.snapshot()[p.ENABLED])
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(true))
                assertFalse(owner.start(manual,installed))
                assertFalse(owner.beginDownload(receipt){error("unresolved install started another root")})
                store.external(p.ENABLED,true)
                owner.externalPreferenceMutation()
                assertEquals(OriginalUpdateOwner.ConsentResult.UNVERIFIED,owner.changeConsent(true))
                assertFalse(owner.start(manual,installed))
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,owner.changeConsent(false))
                assertEquals(false,store.snapshot()[p.ENABLED])
                assertEquals(1,permits.get())
            } finally {release.complete(Unit);owner.dispose();scope.cancel()}
          }
        }
    }
    @Test fun revokeBeforeFinalReservationRejectsLateDurableMarkerWitness()=runBlocking {
        withTimeout(10_000) {
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}) { ticket,gate,_ -> admit(ticket,gate) }
            val downloaded=CompletableDeferred<Unit>()
            val stageReady=CompletableDeferred<Unit>()
            val beforeReserve=CompletableDeferred<Unit>()
            val lateRejected=CompletableDeferred<Boolean>()
            val release=CompletableDeferred<Unit>()
            try {
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner);awaitSelected(owner,receipt)
                assertTrue(owner.beginDownload(receipt){grant->
                val sel=grant.selection
                assertTrue(grant.authorize(sel,OriginalBoundedTransport.Purpose.APK))
                val checked=checkedCandidate()
                val source=OriginalPrivateFileStage.Receipt(sel,Any(),checked.archive.bytes,checked.archive.sha256)
                assertTrue(grant.accept(source,checked));downloaded.complete(Unit)
                assertTrue(grant.awaitPrepare())
                val target=OriginalInstallFence.from(checked)!!
                val session=OriginalInstallFence.Session(14,111L)
                val created=OriginalInstallFence.Created(
                    OriginalInstallFence.Record(target,OriginalInstallFence.Phase.CREATED,session),Any()){false}
                val prepared=OriginalUpdateOwner.PreparedInstall(
                    AndroidOriginalSessionStager.StagedReceipt(source,checked,created),created)
                assertTrue(grant.publishStaged(prepared));stageReady.complete(Unit)
                assertTrue(grant.awaitConfirm())
                val retired=OriginalInstallFence.SourceRetired(
                    OriginalInstallFence.Record(target,OriginalInstallFence.Phase.SOURCE_RETIRED,session),created,
                    OriginalPrivateFileStage.RetirementWitness(source))
                val durable=OriginalInstallFence.CommitReservation(
                    OriginalInstallFence.Record(target,OriginalInstallFence.Phase.COMMIT_RESERVED,session),retired)
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
                    beforeReserve.complete(Unit);release.await()
                    lateRejected.complete(grant.reserveInstall(prepared,durable,checked)==null)
                }
                })
                downloaded.await()
                val choice=(owner.state() as OriginalUpdateOwner.State.Downloaded).selection
                assertTrue(owner.requestPrepareInstall(choice));stageReady.await()
                assertTrue(owner.requestConfirmInstall(choice));beforeReserve.await()
                val disable=async(start=CoroutineStart.UNDISPATCHED){owner.changeConsent(false)}
                while(store.snapshot()[p.ENABLED]!=false)delay(1)
                release.complete(Unit)
                assertTrue(lateRejected.await())
                assertEquals(OriginalUpdateOwner.ConsentResult.SAVED,disable.await())
                assertFalse(owner.requestConfirmInstall(choice))
                assertFalse(owner.requestPrepareInstall(choice))
            } finally {release.complete(Unit);owner.dispose();scope.cancel()}
        }
    }
    @Test fun cancelledPrepareCommandDuringFreshSnapshotDoesNotSignalWorker()=runBlocking {
        withTimeout(10_000){
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L}){ticket,gate,_->admit(ticket,gate)}
            val downloaded=CompletableDeferred<Unit>()
            val prepared=CompletableDeferred<Unit>()
            try{
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner);awaitSelected(owner,receipt)
                assertTrue(owner.beginDownload(receipt){grant->
                val checked=checkedCandidate()
                assertTrue(grant.authorize(grant.selection,OriginalBoundedTransport.Purpose.APK))
                assertTrue(grant.accept(OriginalPrivateFileStage.Receipt(grant.selection,Any(),
                    checked.archive.bytes,checked.archive.sha256),checked))
                downloaded.complete(Unit)
                assertTrue(grant.awaitPrepare())
                prepared.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
                })
                downloaded.await()
                val choice=(owner.state() as OriginalUpdateOwner.State.Downloaded).selection
                val command=async(start=CoroutineStart.LAZY){owner.requestPrepareInstall(choice)}
                store.afterSnapshot={command.cancel()}
                command.start()
                try{command.await();fail("cancelled command returned")}
                catch(_:CancellationException){}
                store.afterSnapshot=null
                assertFalse(prepared.isCompleted)
                assertSame(choice,(owner.state() as OriginalUpdateOwner.State.Downloaded).selection)
                assertTrue(owner.requestPrepareInstall(choice))
                prepared.await()
                assertTrue(owner.cancelDownload(choice))
            }finally{store.afterSnapshot=null;owner.dispose();scope.cancel()}
        }
    }

    /** Native owner admission only, no Android marker/session or installed APK claim. */
    @Test fun nativePrepareCannotCrossSaveDrainAndExactWorkerDrainRetiresToken() = runBlocking {
        withTimeout(15_000) {
            val shared=processRecoverySaveInstallGate
            val save=requireNotNull(shared.trySave())
            val store=FakeStore(mapOf(p.ENABLED to true))
            val scope=CoroutineScope(coroutineContext+SupervisorJob())
            val owner=OriginalUpdateOwner(scope,Dispatchers.Default,store,{100L},requiresNativeMarker=true) { ticket,gate,_ ->
                admit(ticket,gate)
            }
            val downloaded=CompletableDeferred<Unit>()
            val preparation=CompletableDeferred<Unit>()
            val cleanup=CompletableDeferred<Unit>()
            val drain=CompletableDeferred<Unit>()
            var freshSave:RecoverySaveInstallGate.SaveToken?=null
            try {
                // Existing Check and Download can run during a physically held save.
                assertTrue(owner.start(manual,installed))
                val receipt=awaitVerified(owner)
                awaitSelected(owner,receipt)
                assertTrue(owner.beginDownload(receipt){ grant ->
                    val sel=grant.selection
                    assertTrue(grant.authorize(sel,OriginalBoundedTransport.Purpose.APK))
                    val checked=checkedCandidate()
                    val source=OriginalPrivateFileStage.Receipt(sel,Any(),checked.archive.bytes,checked.archive.sha256)
                    assertTrue(grant.accept(source,checked))
                    downloaded.complete(Unit)
                    try {
                        assertTrue(grant.awaitPrepare())
                        preparation.complete(Unit)
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        cleanup.complete(Unit)
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){drain.await()}
                    }
                })
                downloaded.await()
                val choice=(owner.state() as OriginalUpdateOwner.State.Downloaded).selection
                assertFalse(owner.requestPrepareInstall(choice))
                assertFalse(preparation.isCompleted)
                assertTrue(owner.state() is OriginalUpdateOwner.State.Downloaded)
                assertTrue(shared.releaseSaveAfterDrain(save))
                // Native preparation now acquires the same token atomically.
                assertTrue(owner.requestPrepareInstall(choice))
                preparation.await()
                assertNull(shared.trySave())
                assertFalse(owner.requestPrepareInstall(choice))
                assertFalse(owner.requestConfirmInstall(choice)) // no staged witness
                val canceled=async { owner.cancelDownload(choice) }
                cleanup.await()
                assertFalse(canceled.isCompleted)
                assertNull(shared.trySave()) // UI/owner detached but worker has not drained.
                drain.complete(Unit)
                assertTrue(canceled.await())
                val fresh=withTimeout(5_000) {
                    while (true) {
                        shared.trySave()?.let { return@withTimeout it }
                        delay(1)
                    }
                    @Suppress("UNREACHABLE_CODE") error("unreachable")
                }
                freshSave=fresh
                assertFalse(shared.releaseSaveAfterDrain(save))
                assertNull(shared.tryInstall())
                assertTrue(shared.releaseSaveAfterDrain(fresh))
                freshSave=null
            } finally {
                drain.complete(Unit)
                owner.dispose()
                scope.cancel()
                shared.releaseSaveAfterDrain(save)
                freshSave?.let { shared.releaseSaveAfterDrain(it) }
            }
        }
    }
}
