package cn.levanll.inventory.domain

import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.ui.UpdateSettingsRouteGate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * Inactive serialized owner adapter with injected store/clock/work only.
 * No SharedPreferences implementation, sockets, actual file or UI call site.
 * All future update_check writers must use the same atomic Store owner.
 */
internal class OriginalUpdateOwner(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val store: Store,
    private val clock: () -> Long,
    private val requiresNativeMarker:Boolean=false,
    private val work: CheckWork
) {
    sealed interface Mutation {
        data class ReserveAttempt(val last: Long) : Mutation
        data class SetConsent(val enabled: Boolean) : Mutation
    }
    enum class Commit { DURABLE, CONFLICT, UNVERIFIED }

    interface Store {
        /** Fresh owned typed snapshot, not a cached preference copy. */
        fun snapshot(): Map<String, Any?>
        /**
         * Atomic exact compare of both legacy fields (absence/type/value), and
         * durable commit of ONLY this named mutation. Every writer must share
         * this CAS serialization. UNVERIFIED may have changed memory; no request.
         */
        fun compareAndCommit(expected: OriginalUpdateCheckPolicy.Observed, mutation: Mutation): Commit
    }

    data class Installed(val packageName: String, val versionName: String, val versionCode: Int)
    fun interface CheckWork {
        fun run(ticket: OriginalUpdateCheckSession.Ticket, owner: OriginalBoundedTransport.CheckOwner,
                installed: Installed): OriginalUpdateTrust.Candidate?
    }

    /** Trusted worker only; never accept UI-created file or signature assertions. */
    fun interface DownloadWork {
        suspend fun run(grant: DownloadGrant)
    }

    class CandidateReceipt internal constructor(
        val ticket: OriginalUpdateCheckSession.Ticket,
        val reservedLast: Long,
        val completion: OriginalUpdateCheckSession.Completion.Verified
    )

    class DownloadSelection internal constructor(
        val receipt: CandidateReceipt,
        val selection: OriginalInstallSession.Selection
    )

    /** Trusted native worker's exact D5 receipt and durable CREATED witness. */
    class PreparedInstall internal constructor(internal val staged:AndroidOriginalSessionStager.StagedReceipt,
        internal val marker:OriginalInstallFence.Created)

    /** Eligibility only; no Session.commit call or system action in this slice. */
    class InstallPermit internal constructor(internal val permit:OriginalInstallSession.Permit,
        internal val prepared:PreparedInstall,internal val reservation:OriginalInstallFence.CommitReservation)

    sealed interface State {
        data object Idle : State
        data class Checking(val ticket: OriginalUpdateCheckSession.Ticket) : State
        data object NoVerifiedUpdate : State
        data object Unavailable : State
        data class Refused(val reason: OriginalUpdateCheckPolicy.Denial) : State
        data class Verified(val receipt: CandidateReceipt) : State
        data class Downloading(val selection: DownloadSelection) : State
        data class Downloaded(val selection: DownloadSelection) : State
        data class PreparingInstall(val selection:DownloadSelection):State
        data class InstallReady(val selection:DownloadSelection):State
        data class ConfirmingInstall(val selection:DownloadSelection):State
        data class CommitReserved(val selection:DownloadSelection):State
        data class InstallReported(val terminal:OriginalInstallerCallbackGate.Terminal):State
    }

    class PendingPresentation internal constructor(val selection:DownloadSelection,
        internal val pending:OriginalInstallerCallbackGate.PendingAction)

    enum class ConsentResult { SAVED, UNVERIFIED, DETACHED }
    private class Active(val reservation: OriginalUpdateCheckSession.Reservation)
    private class Prepared(val active: Active, val job: Job)
    private val lock = Any()
    private val session = OriginalUpdateCheckSession()
    private val install = OriginalInstallSession()
    private var state: State = State.Idle
    private var active: Active? = null
    private class DownloadActive(val choice: DownloadSelection) {
        var phase = 0
        var accepted = false
        var source:OriginalPrivateFileStage.Receipt?=null
        var checked:OriginalInstallTrust.Checked?=null
        var installReceipt:OriginalInstallSession.Receipt?=null
        val prepareSignal=CompletableDeferred<Unit>()
        val confirmSignal=CompletableDeferred<Unit>()
        var prepared:PreparedInstall?=null
        var permit:InstallPermit?=null
        val markerAuthority=OriginalInstallFence.WorkerAuthority()
        var markerLease:AndroidOriginalInstallFence.Lease?=null
        var nativeStager:AndroidOriginalSessionStager?=null
        var issuedGrant:OwnedDownloadGrant?=null
        var callbackMade=false
        var callbackGate:OriginalInstallerCallbackGate?=null
        var pendingPresentation:PendingPresentation?=null
        var reported:OriginalInstallerCallbackGate.Terminal?=null
        var workerFinishedNormally=false
        // Native-only install admission, held across logical detachment and
        // pending user action until exact physical Job terminal evidence.
        var recoveryInstallLane: RecoverySaveInstallGate.InstallToken?=null
        var job:Job?=null
    }
    private var download: DownloadActive? = null
    /** Kept until actual Job completion, even when logical owner is detached. */
    private var physical: Job? = null
    private var receipt: CandidateReceipt? = null
    private var selected: DownloadSelection? = null
    private class ConsentCommand(val enabled: Boolean)
    private var transition: ConsentCommand? = null
    private var blocked = false
    private var physicalQuarantined = false
    // A final permit creates unresolved install risk for this process. It
    // survives logical revoke/drain/ABA; no new root until future verified
    // reconciliation. The durable marker must guard a fresh process later.
    private var unresolvedInstall = false
    private var unresolvedPermit:InstallPermit?=null
    private var disposed = false

    fun state(): State = synchronized(lock) { liveScopeLocked(); state }

    /** Read-only UI admission state, no permission/protocol side effect. */
    data class UiAdmission(val held:Boolean,val canStart:Boolean,val canEnableConsent:Boolean)
    fun uiAdmission():UiAdmission=synchronized(lock){
        val live=liveScopeLocked()
        UiAdmission(!live||physicalQuarantined||unresolvedInstall,
            live&&!blocked&&!unresolvedInstall&&transition==null&&active==null&&download==null&&physical?.isCompleted!=false,
            live&&!physicalQuarantined&&!unresolvedInstall&&transition==null)
    }

    fun dismissVerified(expected:CandidateReceipt):Boolean=synchronized(lock){
        if(receipt!==expected||(state as? State.Verified)?.receipt!==expected||download!=null)return@synchronized false
        invalidateLocked(State.Idle)
        true
    }

    /** Exact current pre-staging selection, only for explicit permission settings navigation. */
    fun currentDownloaded(expected:DownloadSelection):Boolean=synchronized(lock){
        val a=download?:return@synchronized false
        val job=a.job?:return@synchronized false
        fun exact()=requiresNativeMarker&&a.choice===expected&&physical===job&&job.isActive&&
            download===a&&selected===expected&&!unresolvedInstall&&(state as? State.Downloaded)?.selection===expected
        exact()&&downloadCurrentLocked(a,job)!=null&&exact()
    }

    /** Explicit manual is still consent=true only. This never enables itself. */
    suspend fun start(trigger: OriginalUpdateCheckPolicy.Trigger, installed: Installed): Boolean = withContext(worker) {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val prepared = synchronized(lock) { prepareLocked(trigger, installed, caller) } ?: return@withContext false
        val admitted = try {
            synchronized(lock) {
                ensureCallerLocked(caller, prepared.active, true)
                liveScopeLocked() && active === prepared.active && physical === prepared.job &&
                    !blocked && !unresolvedInstall && transition == null
                // This final true is the serialized owner launch linearization.
            }
        } catch (e: CancellationException) {
            prepared.job.cancel()
            throw e
        }
        if (!admitted) {
            prepared.job.cancel()
            return@withContext false
        }
        // No lock during work. After linearization the owner may proceed even
        // if the initiating coroutine loses its return receipt. Revoke still
        // detaches and cancels this exact LAZY job before dispatch.
        prepared.job.start()
    }

    private fun prepareLocked(trigger: OriginalUpdateCheckPolicy.Trigger, installed: Installed,
                              caller: CoroutineContext): Prepared? {
        if (!liveScopeLocked() || blocked || unresolvedInstall || transition != null || active != null ||
            physical?.isCompleted == false) return null
        if (installed.packageName != OriginalUpdateTrust.PACKAGE || installed.versionCode !in 1..2_100_000_000 ||
            !installed.versionName.matches(Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})"""))) {
            invalidateLocked(State.Unavailable)
            return null
        }
        ensureCallerLocked(caller)
        // A new deliberate check clears an old candidate/receipt before reserve.
        invalidateLocked(State.Idle)
        val raw = read()
        ensureCallerLocked(caller)
        if (raw == null) { blocked = true; state = State.Unavailable; return null }
        if (!liveScopeLocked() || blocked || unresolvedInstall || transition != null || active != null) return null
        val now = try { clock() } catch (e: CancellationException) { throw e }
            catch (_: RuntimeException) { state = State.Unavailable; return null }
        ensureCallerLocked(caller)
        if (!liveScopeLocked() || blocked || unresolvedInstall || transition != null || active != null) return null
        val result = session.begin(raw, now, trigger)
        if (result is OriginalUpdateCheckSession.Start.Refused) {
            state = State.Refused(result.reason)
            return null
        }
        val reservation = (result as OriginalUpdateCheckSession.Start.Reserve).reservation
        val a = Active(reservation)
        active = a
        val expected = OriginalUpdateCheckPolicy.observe(raw)
        ensureCallerLocked(caller, a, false)
        val commit = try {
            commit(expected, Mutation.ReserveAttempt(reservation.writeLast))
        } catch (error: Throwable) {
            if (active === a) { blocked = true; invalidateLocked(State.Unavailable) }
            throw error
        }
        ensureCallerLocked(caller, a, true)
        if (!liveScopeLocked() || active !== a || blocked || unresolvedInstall || transition != null) return null
        val fresh = try { read() } catch (error: Throwable) {
            if (active === a) { blocked = true; invalidateLocked(State.Unavailable) }
            throw error
        }
        ensureCallerLocked(caller, a, true)
        if (!liveScopeLocked() || active !== a || blocked || unresolvedInstall || transition != null) return null
        if (commit != Commit.DURABLE || fresh == null ||
            !session.acknowledge(reservation.ticket, true, fresh)) {
            blocked = true
            invalidateLocked(State.Unavailable)
            return null
        }
        ensureCallerLocked(caller, a, true)
        if (!liveScopeLocked() || active !== a || blocked || unresolvedInstall || transition != null) return null
        state = State.Checking(reservation.ticket)
        val job = scope.launch(worker, start = CoroutineStart.LAZY) { execute(a, installed) }
        try { ensureCallerLocked(caller, a, true) } catch (e: CancellationException) {
            job.cancel()
            throw e
        }
        if (!liveScopeLocked() || active !== a || blocked || unresolvedInstall || transition != null ||
            physical?.isCompleted == false) {
            job.cancel()
            if (active === a) invalidateLocked(State.Unavailable)
            return null
        }
        physical = job
        job.invokeOnCompletion {
            synchronized(lock) {
                // A completed old Job never clears a newer physical owner.
                if (physical === job) physical = null
                if (active === a) invalidateLocked(State.Unavailable)
            }
        }
        if (!liveScopeLocked() || active !== a || physical !== job || blocked || unresolvedInstall || transition != null) {
            job.cancel()
            if (active === a) invalidateLocked(State.Unavailable)
            return null
        }
        return Prepared(a, job)
    }

    private suspend fun execute(a: Active, installed: Installed) {
        val taskContext = currentCoroutineContext()
        val gate = object : OriginalBoundedTransport.CheckOwner {
            private fun taskLive(): Boolean {
                if (taskContext.isActive) return true
                if (active === a) invalidateLocked(State.Unavailable)
                return false
            }
            override fun current(ticket: OriginalUpdateCheckSession.Ticket): Boolean = synchronized(lock) {
                if (ticket !== a.reservation.ticket || !taskLive()) return@synchronized false
                val raw = currentLocked(a)
                val live = taskLive()
                raw != null && live
            }
            override fun authorize(ticket: OriginalUpdateCheckSession.Ticket,
                                   boundary: OriginalUpdateCheckSession.RequestBoundary): Boolean = synchronized(lock) {
                if (ticket !== a.reservation.ticket || !taskLive()) return@synchronized false
                val raw = currentLocked(a) ?: return@synchronized false
                if (!taskLive()) return@synchronized false
                val permitted = session.authorize(ticket, boundary, raw)
                val live = liveScopeLocked()
                val childLive = taskLive()
                permitted && live && childLive && active === a && !blocked && transition == null
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            if (!gate.current(a.reservation.ticket)) return
            currentCoroutineContext().ensureActive()
            val candidate = work.run(a.reservation.ticket, gate, installed)
            taskContext.ensureActive()
            synchronized(lock) {
                val raw = currentLocked(a) ?: return@synchronized
                taskContext.ensureActive()
                val done = session.finish(a.reservation.ticket, candidate, raw)
                taskContext.ensureActive()
                if (!liveScopeLocked() || active !== a || blocked || transition != null) return@synchronized
                active = null
                state = when (done) {
                    is OriginalUpdateCheckSession.Completion.Verified -> {
                        val value = CandidateReceipt(a.reservation.ticket, a.reservation.writeLast, done)
                        receipt = value
                        State.Verified(value)
                    }
                    OriginalUpdateCheckSession.Completion.NoVerifiedUpdate -> State.NoVerifiedUpdate
                    OriginalUpdateCheckSession.Completion.Detached -> State.Unavailable
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            synchronized(lock) { if (active === a) invalidateLocked(State.Unavailable) }
        } finally {
            synchronized(lock) { if (active === a) invalidateLocked(State.Unavailable) }
        }
    }

    private fun currentLocked(a: Active): Map<String, Any?>? {
        if (!liveScopeLocked() || blocked || transition != null || active !== a) return null
        val raw = read()
        if (!liveScopeLocked() || active !== a || blocked || transition != null) return null
        if (raw == null || !matches(raw, a.reservation.writeLast)) {
            blocked = true
            invalidateLocked(State.Unavailable)
            return null
        }
        return raw
    }

    /**
     * Every explicit consent callback invalidates immediately, even true->true.
     * False persists before draining; true persists only after old physical
     * task completes. Superseded callbacks cannot write after a newer token.
     */
    suspend fun changeConsent(enabled: Boolean): ConsentResult {
        val initiating = currentCoroutineContext()
        initiating.ensureActive()
        val command = ConsentCommand(enabled)
        val old = synchronized(lock) {
            initiating.ensureActive()
            if (!liveScopeLocked()) return ConsentResult.DETACHED
            if ((physicalQuarantined || unresolvedInstall) && enabled) return ConsentResult.UNVERIFIED
            transition = command
            blocked = true
            invalidateLocked(State.Idle)
            physical
        }
        try {
            old?.cancel()
            currentCoroutineContext().ensureActive()
            val falseResult = if (!enabled) withContext(worker) {
                val caller = currentCoroutineContext()
                synchronized(lock) { persistConsentLocked(command, false, caller) }
            } else null
            // No lock while waiting: old task can finish, close and reenter its gate.
            old?.join()
            return withContext(worker) {
                val caller = currentCoroutineContext()
                synchronized(lock) {
                    caller.ensureActive()
                    if (!liveScopeLocked() || transition !== command) return@synchronized ConsentResult.DETACHED
                    val result = if (enabled) persistConsentLocked(command, true, caller) else falseResult!!
                    caller.ensureActive()
                    if (!liveScopeLocked() || transition !== command) return@synchronized ConsentResult.DETACHED
                    // Serialized command linearization. If the caller loses its
                    // return after this point, the owner command still completed.
                    transition = null
                    blocked = physicalQuarantined || unresolvedInstall || result != ConsentResult.SAVED || !enabled
                    state = if (!physicalQuarantined && !unresolvedInstall && result == ConsentResult.SAVED) State.Idle else State.Unavailable
                    result
                }
            }
        } catch (e: CancellationException) {
            synchronized(lock) {
                // Prelinearization interruption: even a durable write may
                // have happened, but no enable/success is inferred.
                if (transition === command) {
                    transition = null
                    blocked = true
                    invalidateLocked(State.Unavailable)
                }
            }
            throw e
        }
    }

    private fun persistConsentLocked(command: ConsentCommand, enabled: Boolean, caller: CoroutineContext): ConsentResult {
        caller.ensureActive()
        if (!liveScopeLocked() || transition !== command) return ConsentResult.DETACHED
        if (enabled && unresolvedInstall) return ConsentResult.UNVERIFIED
        val raw = read()
        caller.ensureActive()
        if (!liveScopeLocked() || transition !== command) return ConsentResult.DETACHED
        if (raw == null) return ConsentResult.UNVERIFIED
        val expected = OriginalUpdateCheckPolicy.observe(raw)
        if (expected.consent == OriginalUpdateCheckPolicy.Consent.INVALID || !expected.validLast)
            return ConsentResult.UNVERIFIED
        caller.ensureActive()
        if (!liveScopeLocked() || transition !== command) return ConsentResult.DETACHED
        val result = commit(expected, Mutation.SetConsent(enabled))
        caller.ensureActive()
        if (!liveScopeLocked() || transition !== command) return ConsentResult.DETACHED
        val fresh = read()
        caller.ensureActive()
        if (!liveScopeLocked() || transition !== command) return ConsentResult.DETACHED
        val observed = fresh?.let(OriginalUpdateCheckPolicy::observe) ?: return ConsentResult.UNVERIFIED
        val target = if (enabled) OriginalUpdateCheckPolicy.Consent.ALLOWED else OriginalUpdateCheckPolicy.Consent.DENIED
        return if (result == Commit.DURABLE && observed.validLast &&
            observed.last == expected.last && observed.consent == target) ConsentResult.SAVED
        else ConsentResult.UNVERIFIED
    }

    /** Exact current user cancel; no preference change, no stale callback authority. */
    suspend fun cancelCheck(expected: OriginalUpdateCheckSession.Ticket): Boolean {
        val old = synchronized(lock) {
            if (active?.reservation?.ticket !== expected) return false
            invalidateLocked(State.Unavailable)
            physical
        }
        old?.cancel()
        old?.join()
        return true
    }

    /** Any external mutation event, even same observable value after an ABA, invalidates. */
    fun externalPreferenceMutation() {
        val old = synchronized(lock) {
            if (disposed) return
            blocked = true
            transition = null
            invalidateLocked(State.Unavailable)
            physical
        }
        old?.cancel()
    }

    /**
     * Permanent process-owner refusal after an observed physical cleanup
     * uncertainty. No consent command or stale completion can clear this.
     * Exact old physical Job is cancelled but not claimed drained here.
     */
    fun quarantinePhysical() {
        val old = synchronized(lock) {
            physicalQuarantined = true
            blocked = true
            // A pending explicit disable remains allowed to durably persist.
            if (transition?.enabled != false) transition = null
            invalidateLocked(State.Unavailable)
            physical
        }
        old?.cancel()
    }

    /** Exact admitted B2 ticket+timestamp+completion provenance, no value recreation. */
    suspend fun select(expected: CandidateReceipt): DownloadSelection? = withContext(worker) {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        synchronized(lock) {
            if (!liveScopeLocked() || blocked || unresolvedInstall || transition != null || download != null || receipt !== expected || physical?.isCompleted == false)
                return@synchronized null
            val raw = read()
            caller.ensureActive()
            if (!liveScopeLocked() || receipt !== expected || blocked || unresolvedInstall || transition != null) return@synchronized null
            if (raw == null || !matches(raw, expected.reservedLast)) {
                blocked = true
                invalidateLocked(State.Unavailable)
                return@synchronized null
            }
            val choice = install.select(expected.completion, expected.completion, raw) ?: return@synchronized null
            try { caller.ensureActive() } catch (e: CancellationException) {
                install.cancel(choice)
                selected = null
                throw e
            }
            if (!liveScopeLocked() || receipt !== expected || blocked || transition != null) {
                install.cancel(choice)
                return@synchronized null
            }
            DownloadSelection(expected, choice).also { selected = it }
        }
    }

    /** Legacy pure selection observation; no authority for an active physical worker. */
    suspend fun currentSelection(expected: DownloadSelection): Boolean = withContext(worker) {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        synchronized(lock) {
            if (!liveScopeLocked() || blocked || unresolvedInstall || transition != null || selected !== expected ||
                receipt !== expected.receipt || physical?.isCompleted == false) return@synchronized false
            val raw = read()
            caller.ensureActive()
            if (!liveScopeLocked() || selected !== expected || blocked || unresolvedInstall || transition != null) return@synchronized false
            if (raw == null || !matches(raw, expected.receipt.reservedLast)) {
                blocked = true
                invalidateLocked(State.Unavailable)
                false
            } else {
                caller.ensureActive()
                liveScopeLocked() && selected === expected && !blocked && transition == null
            }
        }
    }

    /**
     * One exact selected check receipt, one physical worker from download to
     * explicit cancellation/cleanup. No later work may start until its actual
     * Job completes. This phase exposes no installer permit or path.
     */
    suspend fun beginDownload(expected: CandidateReceipt, workerWork: DownloadWork): Boolean = withContext(worker) {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val prepared = synchronized(lock) {
            if (!liveScopeLocked() || blocked || unresolvedInstall || transition != null || active != null ||
                download != null || receipt !== expected || state !is State.Verified ||
                physical?.isCompleted == false) return@synchronized null
            val raw = read()
            caller.ensureActive()
            if (!liveScopeLocked() || blocked || unresolvedInstall || transition != null || active != null ||
                download != null || receipt !== expected || physical?.isCompleted == false)
                return@synchronized null
            if (raw == null || !matches(raw, expected.reservedLast)) {
                blocked = true
                invalidateLocked(State.Unavailable)
                return@synchronized null
            }
            val choice = install.select(expected.completion, expected.completion, raw)
                ?: return@synchronized null
            val a = DownloadActive(DownloadSelection(expected, choice))
            selected = a.choice
            download = a
            state = State.Downloading(a.choice)
            val job = scope.launch(worker, start = CoroutineStart.LAZY) { executeDownload(a, workerWork) }
            try { caller.ensureActive() } catch (e: CancellationException) {
                if (download === a) invalidateLocked(State.Unavailable)
                job.cancel()
                throw e
            }
            if (!liveScopeLocked() || download !== a || selected !== a.choice ||
                blocked || unresolvedInstall || transition != null || physical?.isCompleted == false) {
                if (download === a) invalidateLocked(State.Unavailable)
                job.cancel()
                return@synchronized null
            }
            physical = job
            a.job=job
            job.invokeOnCompletion { cause ->
                synchronized(lock) {
                    // Native actor's existing finally discharges known
                    // pre-commit cleanup or sets quarantine/unresolved risk.
                    // Even a logically detached selection still owns its exact
                    // old physical token. Unknown/unresolved stays held.
                    a.recoveryInstallLane?.let { lane ->
                        if (a.job===job && !physicalQuarantined && !unresolvedInstall) {
                            if (processRecoverySaveInstallGate.releaseInstallAfterKnownDrain(lane))
                                a.recoveryInstallLane=null
                        }
                    }
                    if (physical === job) physical = null
                    if (download === a){
                        val terminal=a.reported
                        val next=if(cause==null&&a.workerFinishedNormally&&terminal!=null&&scope.isActive&&
                            !blocked&&!physicalQuarantined&&transition==null&&unresolvedInstall&&unresolvedPermit===a.permit)
                            State.InstallReported(terminal) else State.Unavailable
                        invalidateLocked(next)
                    }
                }
            }
            if (!liveScopeLocked() || download !== a || physical !== job || blocked || unresolvedInstall || transition != null) {
                if (download === a) invalidateLocked(State.Unavailable)
                job.cancel()
                return@synchronized null
            }
            a to job
        } ?: return@withContext false
        val (a, job) = prepared
        val admitted = try {
            synchronized(lock) {
                caller.ensureActive()
                liveScopeLocked() && download === a && selected === a.choice && physical === job &&
                    !blocked && !unresolvedInstall && transition == null
            }
        } catch (e: CancellationException) {
            synchronized(lock) { if (download === a) invalidateLocked(State.Unavailable) }
            job.cancel()
            throw e
        }
        if (!admitted) {
            synchronized(lock) { if (download === a) invalidateLocked(State.Unavailable) }
            job.cancel()
            return@withContext false
        }
        // Same launch linearization as check: subsequent revoke detaches and
        // cancels this exact LAZY Job before it can perform a gated operation.
        job.start()
    }

    /** Synthetic owners preserve their existing pure behavior; native admission must own the shared token. */
    private fun ownsRecoveryInstallLane(a: DownloadActive): Boolean =
        !requiresNativeMarker || processRecoverySaveInstallGate.ownsInstall(a.recoveryInstallLane)

    private fun downloadCurrentLocked(a: DownloadActive, task: CoroutineContext): Map<String, Any?>? {
        if (!task.isActive || !liveScopeLocked() || blocked || transition != null ||
            download !== a || selected !== a.choice || receipt !== a.choice.receipt) return null
        val raw = read()
        if (!task.isActive || !liveScopeLocked() || blocked || transition != null ||
            download !== a || selected !== a.choice || receipt !== a.choice.receipt) return null
        if (raw == null || !matches(raw, a.choice.receipt.reservedLast)) {
            blocked = true
            invalidateLocked(State.Unavailable)
            return null
        }
        return raw
    }

    /** Worker capability interface. A counterfeit implementation is not
     * native authority; only the private original owner mint is admitted. */
    interface DownloadGrant:OriginalBoundedTransport.DownloadOwner {
        val selection:OriginalInstallSession.Selection
        val markerAuthority:OriginalInstallFence.WorkerAuthority
        fun accept(source:OriginalPrivateFileStage.Receipt,checked:OriginalInstallTrust.Checked):Boolean
        suspend fun awaitPrepare():Boolean
        fun publishStaged(expected:PreparedInstall):Boolean
        suspend fun awaitConfirm():Boolean
        fun reserveInstall(expected:PreparedInstall,reservation:OriginalInstallFence.CommitReservation,
            fresh:OriginalInstallTrust.Checked):InstallPermit?
        /** Pure synthetic model only; production mint is not virtual. */
        fun callbackGate(expected:InstallPermit,nonce:String,sdk:Int):OriginalInstallerCallbackGate?
        fun reconcileBeforeCommit(expected:InstallPermit,cleared:OriginalInstallFence.ClearedBeforeCommit):Boolean
    }

    /** Inaccessible concrete grant mint; all privileged closures are created
     * by this owner, not constructor-visible to callers or tests. */
    private class OwnedDownloadGrant(
        override val selection: OriginalInstallSession.Selection,
        override val markerAuthority:OriginalInstallFence.WorkerAuthority,
        private val currentGate: (OriginalInstallSession.Selection) -> Boolean,
        private val requestGate: (OriginalInstallSession.Selection, OriginalBoundedTransport.Purpose) -> Boolean,
        private val receiptGate: (OriginalPrivateFileStage.Receipt, OriginalInstallTrust.Checked) -> Boolean,
        private val awaitPrepareGate:suspend ()->Boolean,
        private val nativeMarkerGate:(OwnedDownloadGrant,AndroidOriginalInstallFence.Lease,AndroidOriginalSessionStager)->Boolean,
        private val stagedGate:(PreparedInstall)->Boolean,
        private val awaitConfirmGate:suspend ()->Boolean,
        private val reserveGate:(PreparedInstall,OriginalInstallFence.CommitReservation,OriginalInstallTrust.Checked)->InstallPermit?,
        private val callbackFactory:(InstallPermit,String,Int)->OriginalInstallerCallbackGate?,
        private val nativeCallbackFactory:(OwnedDownloadGrant,InstallPermit,AndroidOriginalSessionStager,Job,String,Int)->OriginalInstallerCallbackGate?,
        private val nativeCommitClaim:(OwnedDownloadGrant,InstallPermit,AndroidOriginalInstallerCallback.Registration,
            AndroidOriginalInstallerCallback.PreparedSender)->OriginalInstallerCallbackGate.NativeClaim?,
        private val reconcileNoCallGate:(InstallPermit,OriginalInstallFence.ClearedBeforeCommit)->Boolean
    ) : DownloadGrant {
        override fun current(selection: OriginalInstallSession.Selection): Boolean = currentGate(selection)
        override fun authorize(selection: OriginalInstallSession.Selection,
                               purpose: OriginalBoundedTransport.Purpose): Boolean = requestGate(selection,purpose)
        override fun accept(source:OriginalPrivateFileStage.Receipt,checked:OriginalInstallTrust.Checked):Boolean=
            receiptGate(source,checked)
        override suspend fun awaitPrepare():Boolean=awaitPrepareGate()
        fun bindNative(lease:AndroidOriginalInstallFence.Lease,issuer:AndroidOriginalSessionStager):Boolean=
            nativeMarkerGate(this,lease,issuer)
        override fun publishStaged(expected:PreparedInstall):Boolean=stagedGate(expected)
        override suspend fun awaitConfirm():Boolean=awaitConfirmGate()
        override fun reserveInstall(expected:PreparedInstall,reservation:OriginalInstallFence.CommitReservation,
            fresh:OriginalInstallTrust.Checked):InstallPermit?=reserveGate(expected,reservation,fresh)
        override fun callbackGate(expected:InstallPermit,nonce:String,sdk:Int):OriginalInstallerCallbackGate?=
            callbackFactory(expected,nonce,sdk)
        fun nativeCallback(expected:InstallPermit,issuer:AndroidOriginalSessionStager,job:Job,nonce:String,sdk:Int):OriginalInstallerCallbackGate?=
            nativeCallbackFactory(this,expected,issuer,job,nonce,sdk)
        fun claimNative(expected:InstallPermit,registration:AndroidOriginalInstallerCallback.Registration,
            prepared:AndroidOriginalInstallerCallback.PreparedSender):OriginalInstallerCallbackGate.NativeClaim?=
            nativeCommitClaim(this,expected,registration,prepared)
        override fun reconcileBeforeCommit(expected:InstallPermit,cleared:OriginalInstallFence.ClearedBeforeCommit):Boolean=
            reconcileNoCallGate(expected,cleared)
    }

    companion object {
        private fun concrete(grant:DownloadGrant):OwnedDownloadGrant?=grant as? OwnedDownloadGrant
        /** Native preflight only; real actor/genuine native binding still
         * checked under owner lock at every privileged issuer entry. */
        internal fun hasConcreteIssuer(grant:DownloadGrant):Boolean=concrete(grant)!=null
        internal fun bindNativeStager(grant:DownloadGrant,lease:AndroidOriginalInstallFence.Lease,
            issuer:AndroidOriginalSessionStager):Boolean=concrete(grant)?.bindNative(lease,issuer)==true
        internal fun registerNativeCallback(grant:DownloadGrant,expected:InstallPermit,issuer:AndroidOriginalSessionStager,
            job:Job,nonce:String,sdk:Int):OriginalInstallerCallbackGate?=
            concrete(grant)?.nativeCallback(expected,issuer,job,nonce,sdk)
        internal fun claimNativeCommit(grant:DownloadGrant,expected:InstallPermit,
            registration:AndroidOriginalInstallerCallback.Registration,
            prepared:AndroidOriginalInstallerCallback.PreparedSender):OriginalInstallerCallbackGate.NativeClaim?=
            concrete(grant)?.claimNative(expected,registration,prepared)
    }

    private fun downloadGrant(a: DownloadActive, task: CoroutineContext):DownloadGrant {
        val issued=OwnedDownloadGrant(a.choice.selection,a.markerAuthority,
        currentGate = { selection -> synchronized(lock) {
            selection === a.choice.selection && downloadCurrentLocked(a, task) != null
        } },
        requestGate = { selection, purpose -> synchronized(lock) {
            if (selection !== a.choice.selection || a.accepted || downloadCurrentLocked(a, task) == null || a.accepted)
                return@synchronized false
            val next = when {
                a.phase == 0 && purpose == OriginalBoundedTransport.Purpose.APK -> 1
                a.phase == 1 && purpose == OriginalBoundedTransport.Purpose.APK_CDN -> 2
                else -> return@synchronized false
            }
            a.phase = next
            true
        } },
        receiptGate = { source, checked -> synchronized(lock) {
            // Structural and exact provenance bindings, not independent
            // signature or bytes verification of an arbitrary worker result.
            if (a.accepted || a.phase !in 1..2 || source.selection !== a.choice.selection ||
                source.bytes != checked.archive.bytes || source.sha256 != checked.archive.sha256)
                return@synchronized false
            val raw = downloadCurrentLocked(a, task) ?: return@synchronized false
            if (a.accepted || a.phase !in 1..2) return@synchronized false
            val accepted = install.acceptReceipt(a.choice.selection, a.choice.receipt.completion,
                source.fileToken, checked.installed, checked.archive, raw)
            if (accepted == null || accepted.checked != checked || !task.isActive ||
                !liveScopeLocked() || download !== a || selected !== a.choice || blocked || transition != null) {
                if (download === a) invalidateLocked(State.Unavailable)
                return@synchronized false
            }
            a.accepted = true
            a.source=source
            a.checked=checked
            a.installReceipt=accepted
            state = State.Downloaded(a.choice)
            true
        } },
        awaitPrepareGate = {
            a.prepareSignal.await()
            synchronized(lock) {
                state is State.PreparingInstall && ownsRecoveryInstallLane(a) &&
                    downloadCurrentLocked(a,task)!=null && ownsRecoveryInstallLane(a) && state is State.PreparingInstall
            }
        },
        nativeMarkerGate = { realGrant,lease,issuer -> synchronized(lock) {
            if(!requiresNativeMarker||!ownsRecoveryInstallLane(a)||a.issuedGrant!==realGrant||a.markerLease!=null||a.nativeStager!=null||
                state !is State.PreparingInstall||downloadCurrentLocked(a,task)==null||!ownsRecoveryInstallLane(a)||state !is State.PreparingInstall||
                a.issuedGrant!==realGrant||a.markerLease!=null||a.nativeStager!=null||
                lease.currentRecord(a.markerAuthority)?.phase!=OriginalInstallFence.Phase.CREATING||
                !lease.bindStager(a.markerAuthority,issuer))
                return@synchronized false
            a.markerLease=lease
            a.nativeStager=issuer
            true
        } },
        stagedGate = { expected -> synchronized(lock) {
            if(state !is State.PreparingInstall||!ownsRecoveryInstallLane(a)||a.prepared!=null||
                expected.staged.source!==a.source||expected.staged.checked!=a.checked||expected.staged.created!==expected.marker||
                (requiresNativeMarker&&a.markerLease?.ownsCreated(a.markerAuthority,expected.marker)!=true)||
                OriginalInstallFence.from(expected.staged.checked)!=expected.marker.record.target||
                downloadCurrentLocked(a,task)==null||!ownsRecoveryInstallLane(a)||state !is State.PreparingInstall||a.prepared!=null)
                return@synchronized false
            a.prepared=expected
            state=State.InstallReady(a.choice)
            true
        } },
        awaitConfirmGate = {
            a.confirmSignal.await()
            synchronized(lock) {
                state is State.ConfirmingInstall && ownsRecoveryInstallLane(a) &&
                    downloadCurrentLocked(a,task)!=null && ownsRecoveryInstallLane(a) &&
                    state is State.ConfirmingInstall && a.prepared!=null
            }
        },
        reserveGate = { expected,reservation,fresh -> synchronized(lock) {
            if(state !is State.ConfirmingInstall||!ownsRecoveryInstallLane(a)||a.prepared!==expected||a.permit!=null||
                reservation.retired.created!==expected.marker||reservation.retired.source!==a.source||
                (requiresNativeMarker&&a.markerLease?.ownsReservation(a.markerAuthority,reservation)!=true)||
                reservation.record.target!=expected.marker.record.target||
                reservation.record.session!=expected.marker.record.session||fresh!=a.checked)
                return@synchronized null
            val raw=downloadCurrentLocked(a,task)?:return@synchronized null
            if(state !is State.ConfirmingInstall||!ownsRecoveryInstallLane(a)||a.prepared!==expected||a.permit!=null)
                return@synchronized null
            val source=a.source?:return@synchronized null
            val accepted=a.installReceipt?:return@synchronized null
            val permit=install.confirm(accepted,a.choice.receipt.completion,source.fileToken,
                fresh.installed,fresh.archive,raw,explicitUserAction=true)
            if(permit==null||!task.isActive||!liveScopeLocked()||download!==a||selected!==a.choice||
                blocked||transition!=null||!ownsRecoveryInstallLane(a)||state !is State.ConfirmingInstall){
                if(download===a)invalidateLocked(State.Unavailable)
                return@synchronized null
            }
            // Serialized final eligibility linearization. Revocation before
            // this point prevents a permit. Later real OS-call race must be
            // handled by exact native worker, not a cancellation promise.
            unresolvedInstall=true
            InstallPermit(permit,expected,reservation).also{
                a.permit=it
                unresolvedPermit=it
                state=State.CommitReserved(a.choice)
            }
        } },
        callbackFactory = { expected,nonce,sdk -> synchronized(lock) {
            if(requiresNativeMarker||state !is State.CommitReserved||a.permit!==expected||a.callbackMade||
                nonce.length!=64||!nonce.matches(Regex("[0-9a-f]{64}"))||sdk !in 24..34||downloadCurrentLocked(a,task)==null||
                state !is State.CommitReserved||a.permit!==expected||a.callbackMade)return@synchronized null
            val id=expected.reservation.record.session?.id?:return@synchronized null
            OriginalInstallerCallbackGate(id,nonce,sdk).also{a.callbackMade=true;a.callbackGate=it}
        } },
        nativeCallbackFactory = { realGrant,expected,issuer,job,nonce,sdk -> synchronized(lock) {
            // Only private real owner grant with independently bound native
            // stager/marker and exact physical coroutine may mint the gate.
            if(!requiresNativeMarker||!ownsRecoveryInstallLane(a)||a.issuedGrant!==realGrant||a.nativeStager!==issuer||a.markerLease==null||
                state !is State.CommitReserved||!unresolvedInstall||unresolvedPermit!==expected||a.permit!==expected||a.callbackMade||
                physical!==job||a.job!==job||task[Job]!==job||!job.isActive||
                nonce.length!=64||!nonce.matches(Regex("[0-9a-f]{64}"))||sdk !in 24..34||
                downloadCurrentLocked(a,task)==null||state !is State.CommitReserved||a.permit!==expected||a.callbackMade||
                !ownsRecoveryInstallLane(a)||a.issuedGrant!==realGrant||a.nativeStager!==issuer||physical!==job||!job.isActive)
                return@synchronized null
            val id=expected.reservation.record.session?.id?:return@synchronized null
            OriginalInstallerCallbackGate(id,nonce,sdk).also{a.callbackMade=true;a.callbackGate=it}
        } },
        nativeCommitClaim = { realGrant,expected,registration,prepared -> synchronized(lock) {
            // Sender retrieval already happened under the registry's own lock.
            // Recheck exact current actor and actual Job after that boundary.
            val job=a.job?:return@synchronized null
            if(!requiresNativeMarker||!ownsRecoveryInstallLane(a)||a.issuedGrant!==realGrant||a.nativeStager!==registration.issuer||
                registration.grant!==realGrant||a.markerLease==null||state !is State.CommitReserved||
                !unresolvedInstall||unresolvedPermit!==expected||a.permit!==expected||
                registration.permit!==expected||a.callbackGate!==registration.gate||
                prepared.registration!==registration||registration.job!==job||physical!==job||task[Job]!==job||!job.isActive||
                downloadCurrentLocked(a,task)==null)return@synchronized null
            if(!requiresNativeMarker||!ownsRecoveryInstallLane(a)||a.issuedGrant!==realGrant||a.nativeStager!==registration.issuer||
                registration.grant!==realGrant||state !is State.CommitReserved||a.permit!==expected||
                !unresolvedInstall||unresolvedPermit!==expected||a.callbackGate!==registration.gate||
                physical!==job||task[Job]!==job||!job.isActive||!liveScopeLocked()||
                download!==a||selected!==a.choice||blocked||transition!=null)return@synchronized null
            // Owner -> registry only, no Binder call. Gate reads actual Job
            // again immediately at begin; a later race may win.
            AndroidOriginalInstallerCallback.claimPreparedForOwner(registration,prepared,expected,job)
        } },
        reconcileNoCallGate = { expected,cleared -> synchronized(lock) {
            // The exact physical old actor may finish known no-call cleanup
            // even after revoke. No generic current-state/boolean waiver.
            if(!unresolvedInstall||unresolvedPermit!==expected||a.permit!==expected||
                physical!==a.job||physical?.isCompleted!=false||
                cleared.record!==expected.reservation.record||cleared.created!==expected.prepared.marker||
                cleared.session!=expected.reservation.record.session||
                cleared.retirement!==expected.reservation.retired.retirement||
                cleared.markerToken!==expected.prepared.marker.markerToken)return@synchronized false
            // Exact issuing lease, exact stored proof reference, one consume.
            // Field equality alone is not evidence of physical marker clear.
            val consumed=if(requiresNativeMarker)
                a.markerLease?.consumeCleared(a.markerAuthority,cleared)==true
            else expected.prepared.marker.consumeSyntheticClear(cleared)
            if(!consumed)return@synchronized false
            if(!unresolvedInstall||unresolvedPermit!==expected||a.permit!==expected||
                physical!==a.job||physical?.isCompleted!=false)return@synchronized false
            unresolvedPermit=null
            unresolvedInstall=false
            a.callbackGate?.detach()
            if(download===a)invalidateLocked(State.Unavailable)
            // Do not re-enable consent or clear any independent process
            // quarantine. Actual physical Job remains until completion.
            true
        } }
    )
        synchronized(lock){
            if(download===a&&a.issuedGrant==null&&physical===a.job&&task[Job]===a.job&&task.isActive)
                a.issuedGrant=issued
        }
        return issued
    }

    /** Exact post-permit native ownership, with fresh legacy consent. */
    private fun pendingCurrentLocked(a:DownloadActive):Boolean {
        val job=a.job?:return false
        val permit=a.permit?:return false
        fun exact()=requiresNativeMarker&&ownsRecoveryInstallLane(a)&&download===a&&selected===a.choice&&physical===job&&job.isActive&&
            a.issuedGrant!=null&&a.nativeStager!=null&&a.callbackGate!=null&&a.markerLease!=null&&
            unresolvedInstall&&unresolvedPermit===permit&&(state as? State.CommitReserved)?.selection===a.choice
        return exact()&&downloadCurrentLocked(a,job)!=null&&exact()
    }

    /** Pure presentation of the real drained callback; no launch by observation. */
    fun pendingPresentation():PendingPresentation?=synchronized(lock){
        val a=download?:return@synchronized null
        if(!pendingCurrentLocked(a))return@synchronized null
        val pending=AndroidOriginalInstallerCallback.pendingForOwner(a.issuedGrant!!,a.permit!!,a.nativeStager!!,
            a.job!!,a.callbackGate!!)
        if(pending==null){a.pendingPresentation=null;return@synchronized null}
        val prior=a.pendingPresentation
        if(prior?.pending===pending)prior
        else PendingPresentation(a.choice,pending).also{a.pendingPresentation=it}
    }

    /** Explicit actual foreground click; caller does not supply target metadata. */
    internal suspend fun claimPendingLaunch(expected:PendingPresentation,activity:MainActivity,
        lease:UpdateSettingsRouteGate.Lease):AndroidOriginalInstallerCallback.LaunchClaim? {
        val callerJob=currentCoroutineContext()[Job]?:return null
        return synchronized(lock){
            val a=download?:return@synchronized null
            if(!callerJob.isActive||!activity.ownsUpdateSettingsLease(lease)||a.pendingPresentation!==expected||
                a.choice!==expected.selection||!pendingCurrentLocked(a))return@synchronized null
            val grant=a.issuedGrant!!;val permit=a.permit!!;val issuer=a.nativeStager!!
            val job=a.job!!;val gate=a.callbackGate!!
            val prepared=AndroidOriginalInstallerCallback.preparePendingForOwner(grant,permit,issuer,job,gate,
                expected.pending,activity,lease)?:return@synchronized null
            var claimed=false
            try{
                // Same physical actor and fresh consent after native PM calls.
                if(!callerJob.isActive||!activity.ownsUpdateSettingsLease(lease)||a.pendingPresentation!==expected||
                    !pendingCurrentLocked(a)||a.issuedGrant!==grant||a.permit!==permit||a.nativeStager!==issuer||
                    a.job!==job||a.callbackGate!==gate)return@synchronized null
                val result=AndroidOriginalInstallerCallback.claimPreparedPending(grant,permit,issuer,job,gate,
                    prepared,callerJob)?:return@synchronized null
                claimed=true
                a.pendingPresentation=null
                result
            }finally{
                if(!claimed)AndroidOriginalInstallerCallback.discardPreparedPending(prepared)
            }
        }
    }

    /** Exact real registry report only, retained until actual worker completion. */
    internal suspend fun recordNativeReported(grant:DownloadGrant,
        registration:AndroidOriginalInstallerCallback.Registration):Boolean {
        val task=currentCoroutineContext()
        val job=task[Job]?:return false
        return synchronized(lock){
            val a=download?:return@synchronized false
            if(a.issuedGrant!==grant||a.job!==job||a.reported!=null||
                a.permit!==registration.permit||a.nativeStager!==registration.issuer||
                a.callbackGate!==registration.gate||!pendingCurrentLocked(a))return@synchronized false
            val terminal=AndroidOriginalInstallerCallback.takeRetiredReportForOwner(registration,grant,
                a.permit!!,a.nativeStager!!,job)?:return@synchronized false
            if(!pendingCurrentLocked(a)||a.issuedGrant!==grant||a.job!==job)return@synchronized false
            a.reported=terminal
            true
        }
    }

    private suspend fun executeDownload(a: DownloadActive, workerWork: DownloadWork) {
        val task = currentCoroutineContext()
        val grant = downloadGrant(a, task)
        var normal=false
        try {
            task.ensureActive()
            if (!grant.current(a.choice.selection)) return
            workerWork.run(grant)
            normal=true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A trusted worker owns physical cleanup in finally, and must
            // quarantine observable uncertainty before returning.
        } finally {
            synchronized(lock) {
                if(download===a){
                    if(normal&&a.reported!=null&&!blocked&&!physicalQuarantined&&transition==null&&unresolvedInstall)
                        a.workerFinishedNormally=true
                    else invalidateLocked(State.Unavailable)
                }
            }
        }
    }

    /** Explicit exact UI commands; once each, no queued/replayed install request. */
    suspend fun requestPrepareInstall(expected:DownloadSelection):Boolean=installCommand(expected,true)
    suspend fun requestConfirmInstall(expected:DownloadSelection):Boolean=installCommand(expected,false)

    private suspend fun installCommand(expected:DownloadSelection,prepare:Boolean):Boolean=withContext(worker){
        val caller=currentCoroutineContext()
        caller.ensureActive()
        val signal=synchronized(lock){
            val a=download?:return@synchronized null
            fun phase()=if(prepare)state is State.Downloaded else state is State.InstallReady
            if(a.choice!==expected||!phase()||physical?.isActive!=true||
                downloadCurrentLocked(a,caller)==null||!phase()||physical?.isActive!=true)
                return@synchronized null
            caller.ensureActive()
            if(!liveScopeLocked()||download!==a||selected!==expected||blocked||transition!=null||!phase())
                return@synchronized null
            // Native preparation admission is the only new cross-feature
            // reservation; Check/Download and permission settings are unchanged.
            // The atomic token is acquired under the same exact owner lock,
            // before publishing PreparingInstall or signalling physical work.
            if(requiresNativeMarker){
                if(prepare){
                    if(a.recoveryInstallLane!=null)return@synchronized null
                    a.recoveryInstallLane=processRecoverySaveInstallGate.tryInstall()?:return@synchronized null
                }else if(!ownsRecoveryInstallLane(a))return@synchronized null
            }
            // Command linearization before notifying exact worker. After
            // publication a lost caller receipt does not create another command.
            if(prepare){state=State.PreparingInstall(expected);a.prepareSignal}
            else {state=State.ConfirmingInstall(expected);a.confirmSignal}
        }?:return@withContext false
        signal.complete(Unit)
    }

    /** Exact explicit cancel detaches immediately before final permit; no post-reservation cancellation claim. */
    suspend fun cancelDownload(expected: DownloadSelection): Boolean {
        val old = synchronized(lock) {
            if (download?.choice !== expected || state is State.CommitReserved) return false
            invalidateLocked(State.Unavailable)
            physical
        }
        old?.cancel()
        old?.join()
        return true
    }

    suspend fun dispose() {
        val old = synchronized(lock) {
            disposed = true
            blocked = true
            transition = null
            invalidateLocked(State.Idle)
            session.dispose()
            install.dispose()
            physical
        }
        old?.cancel()
        old?.join()
    }

    /** A caller interrupted before owner linearization cannot leave a launchable reservation. */
    private fun ensureCallerLocked(caller: CoroutineContext, expected: Active? = null,
                                   persistenceUncertain: Boolean = false) {
        try { caller.ensureActive() } catch (e: CancellationException) {
            if (expected != null && active === expected) {
                if (persistenceUncertain) blocked = true
                invalidateLocked(State.Unavailable)
            }
            throw e
        }
    }

    /** Scope can be cancelled by an injected call without a dispose callback. */
    private fun liveScopeLocked(): Boolean {
        if (disposed) return false
        if (scope.isActive) return true
        blocked = true
        transition = null
        invalidateLocked(State.Unavailable)
        return false
    }

    private fun invalidateLocked(next: State) {
        active?.let { session.cancel(it.reservation.ticket) }
        active = null
        download?.callbackGate?.detach()
        download = null
        selected?.let { install.cancel(it.selection) }
        selected = null
        receipt = null
        state = next
    }

    private fun matches(raw: Map<String, Any?>, last: Long): Boolean =
        OriginalUpdateCheckPolicy.observe(raw).let {
            it.consent == OriginalUpdateCheckPolicy.Consent.ALLOWED && it.validLast && it.last == last
        }

    private fun read(): Map<String, Any?>? = try {
        store.snapshot().toMap()
    } catch (e: CancellationException) { throw e }
    catch (_: RuntimeException) { null }

    private fun commit(expected: OriginalUpdateCheckPolicy.Observed, mutation: Mutation): Commit = try {
        store.compareAndCommit(expected, mutation)
    } catch (e: CancellationException) { throw e }
    catch (_: RuntimeException) { Commit.UNVERIFIED }
}
