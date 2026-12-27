package cn.levanll.inventory.domain

import kotlinx.coroutines.CancellationException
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

    class CandidateReceipt internal constructor(
        val ticket: OriginalUpdateCheckSession.Ticket,
        val reservedLast: Long,
        val completion: OriginalUpdateCheckSession.Completion.Verified
    )

    class DownloadSelection internal constructor(
        val receipt: CandidateReceipt,
        val selection: OriginalInstallSession.Selection
    )

    sealed interface State {
        data object Idle : State
        data class Checking(val ticket: OriginalUpdateCheckSession.Ticket) : State
        data object NoVerifiedUpdate : State
        data object Unavailable : State
        data class Refused(val reason: OriginalUpdateCheckPolicy.Denial) : State
        data class Verified(val receipt: CandidateReceipt) : State
    }

    enum class ConsentResult { SAVED, UNVERIFIED, DETACHED }
    private class Active(val reservation: OriginalUpdateCheckSession.Reservation)
    private class Prepared(val active: Active, val job: Job)
    private val lock = Any()
    private val session = OriginalUpdateCheckSession()
    private val install = OriginalInstallSession()
    private var state: State = State.Idle
    private var active: Active? = null
    /** Kept until actual Job completion, even when logical owner is detached. */
    private var physical: Job? = null
    private var receipt: CandidateReceipt? = null
    private var selected: DownloadSelection? = null
    private class ConsentCommand(val enabled: Boolean)
    private var transition: ConsentCommand? = null
    private var blocked = false
    private var physicalQuarantined = false
    private var disposed = false

    fun state(): State = synchronized(lock) { liveScopeLocked(); state }

    /** Explicit manual is still consent=true only. This never enables itself. */
    suspend fun start(trigger: OriginalUpdateCheckPolicy.Trigger, installed: Installed): Boolean = withContext(worker) {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val prepared = synchronized(lock) { prepareLocked(trigger, installed, caller) } ?: return@withContext false
        val admitted = try {
            synchronized(lock) {
                ensureCallerLocked(caller, prepared.active, true)
                liveScopeLocked() && active === prepared.active && physical === prepared.job &&
                    !blocked && transition == null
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
        if (!liveScopeLocked() || blocked || transition != null || active != null ||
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
        if (!liveScopeLocked() || blocked || transition != null || active != null) return null
        val now = try { clock() } catch (e: CancellationException) { throw e }
            catch (_: RuntimeException) { state = State.Unavailable; return null }
        ensureCallerLocked(caller)
        if (!liveScopeLocked() || blocked || transition != null || active != null) return null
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
        if (!liveScopeLocked() || active !== a || blocked || transition != null) return null
        val fresh = try { read() } catch (error: Throwable) {
            if (active === a) { blocked = true; invalidateLocked(State.Unavailable) }
            throw error
        }
        ensureCallerLocked(caller, a, true)
        if (!liveScopeLocked() || active !== a || blocked || transition != null) return null
        if (commit != Commit.DURABLE || fresh == null ||
            !session.acknowledge(reservation.ticket, true, fresh)) {
            blocked = true
            invalidateLocked(State.Unavailable)
            return null
        }
        ensureCallerLocked(caller, a, true)
        if (!liveScopeLocked() || active !== a || blocked || transition != null) return null
        state = State.Checking(reservation.ticket)
        val job = scope.launch(worker, start = CoroutineStart.LAZY) { execute(a, installed) }
        try { ensureCallerLocked(caller, a, true) } catch (e: CancellationException) {
            job.cancel()
            throw e
        }
        if (!liveScopeLocked() || active !== a || blocked || transition != null ||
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
        if (!liveScopeLocked() || active !== a || physical !== job || blocked || transition != null) {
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
            if (physicalQuarantined && enabled) return ConsentResult.UNVERIFIED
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
                    blocked = physicalQuarantined || result != ConsentResult.SAVED || !enabled
                    state = if (!physicalQuarantined && result == ConsentResult.SAVED) State.Idle else State.Unavailable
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
            if (!liveScopeLocked() || blocked || transition != null || receipt !== expected || physical?.isCompleted == false)
                return@synchronized null
            val raw = read()
            caller.ensureActive()
            if (!liveScopeLocked() || receipt !== expected || blocked || transition != null) return@synchronized null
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

    /** Later D3 must also reserve/attach its own physical task in this same owner. */
    suspend fun currentSelection(expected: DownloadSelection): Boolean = withContext(worker) {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        synchronized(lock) {
            if (!liveScopeLocked() || blocked || transition != null || selected !== expected ||
                receipt !== expected.receipt || physical?.isCompleted == false) return@synchronized false
            val raw = read()
            caller.ensureActive()
            if (!liveScopeLocked() || selected !== expected || blocked || transition != null) return@synchronized false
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
