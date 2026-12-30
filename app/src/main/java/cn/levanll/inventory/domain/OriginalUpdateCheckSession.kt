package cn.levanll.inventory.domain

/**
 * Pure original updater consent/throttle/owner gate. No preferences adapter,
 * clock, coroutine, HTTP, UI or installer. All calls must be serialized by the
 * future owner; that owner supplies fresh typed preference snapshots and does
 * persistence/dispatch/cancellation separately. The legacy keys are preserved.
 */
internal object OriginalUpdateCheckPolicy {
    const val PREF = "update_check"
    const val ENABLED = "enabled"
    const val LAST_CHECK = "last_check_at"
    const val INTERVAL_MS = 24L * 60 * 60 * 1000

    enum class Consent { MISSING, DENIED, ALLOWED, INVALID }
    enum class Trigger { AUTO, MANUAL }
    enum class Denial { CONSENT_MISSING, CONSENT_DENIED, INVALID_PREFERENCES, INVALID_CLOCK, THROTTLED, BUSY, DISPOSED }

    data class Observed(val consent: Consent, val last: Long?, val validLast: Boolean)

    fun observe(raw: Map<String, Any?>): Observed {
        val snapshot = raw.toMap()
        val enabled = snapshot[ENABLED]
        val consent = when {
            !snapshot.containsKey(ENABLED) -> Consent.MISSING
            enabled !is Boolean -> Consent.INVALID
            enabled -> Consent.ALLOWED
            else -> Consent.DENIED
        }
        val last = snapshot[LAST_CHECK] as? Long
        val validLast = !snapshot.containsKey(LAST_CHECK) || (last != null && last >= 0L)
        return Observed(consent, last, validLast)
    }
}

internal class OriginalUpdateCheckSession {
    // Identity, not a counter that can wrap or be guessed.
    class Ticket internal constructor()

    data class Reservation(
        val ticket: Ticket,
        /** Exact legacy Boolean true and absent/Long previous value are CAS preconditions. */
        val previousLast: Long?,
        val writeLast: Long
    )
    sealed interface Start {
        data class Reserve(val reservation: Reservation) : Start
        data class Refused(val reason: OriginalUpdateCheckPolicy.Denial) : Start
    }

    enum class RequestBoundary { LATEST, DESCRIPTOR, DESCRIPTOR_CDN }
    sealed interface Completion {
        /** No current verified update; not proof that the installed app is latest. */
        data object NoVerifiedUpdate : Completion
        data class Verified(val candidate: OriginalUpdateTrust.Candidate) : Completion
        data object Detached : Completion
    }

    private data class Active(
        val reservation: Reservation,
        val acknowledged: Boolean = false,
        val boundary: RequestBoundary? = null
    )
    private var current: Active? = null
    private var disposed = false

    /**
     * No request is allowed until a persistence adapter has atomically reserved
     * the attempt against the exact enabled=true/previousLast and acknowledged
     * the durable write. Failure must not silently proceed or normalize prefs.
     */
    fun begin(
        raw: Map<String, Any?>,
        now: Long,
        trigger: OriginalUpdateCheckPolicy.Trigger
    ): Start {
        if (disposed) return Start.Refused(OriginalUpdateCheckPolicy.Denial.DISPOSED)
        if (current != null) return Start.Refused(OriginalUpdateCheckPolicy.Denial.BUSY)
        val observed = OriginalUpdateCheckPolicy.observe(raw)
        when (observed.consent) {
            OriginalUpdateCheckPolicy.Consent.MISSING -> return Start.Refused(OriginalUpdateCheckPolicy.Denial.CONSENT_MISSING)
            OriginalUpdateCheckPolicy.Consent.DENIED -> return Start.Refused(OriginalUpdateCheckPolicy.Denial.CONSENT_DENIED)
            OriginalUpdateCheckPolicy.Consent.INVALID -> return Start.Refused(OriginalUpdateCheckPolicy.Denial.INVALID_PREFERENCES)
            OriginalUpdateCheckPolicy.Consent.ALLOWED -> Unit
        }
        if (!observed.validLast) return Start.Refused(OriginalUpdateCheckPolicy.Denial.INVALID_PREFERENCES)
        if (now <= 0L) return Start.Refused(OriginalUpdateCheckPolicy.Denial.INVALID_CLOCK)
        val last = observed.last
        if (trigger == OriginalUpdateCheckPolicy.Trigger.AUTO && last != null &&
            (now < last || now - last < OriginalUpdateCheckPolicy.INTERVAL_MS)) {
            return Start.Refused(OriginalUpdateCheckPolicy.Denial.THROTTLED)
        }
        // Manual still requires consent, but bypasses the period. Never lower
        // the stored timestamp if the wall clock moved backwards.
        val reservation = Reservation(Ticket(), last, maxOf(now, last ?: 0L))
        current = Active(reservation)
        return Start.Reserve(reservation)
    }

    fun acknowledge(ticket: Ticket, persisted: Boolean, fresh: Map<String, Any?>): Boolean {
        val active = owned(ticket) ?: return false
        if (active.acknowledged) return false
        if (!persisted || !matches(active.reservation.writeLast, fresh)) {
            current = null
            return false
        }
        current = active.copy(acknowledged = true)
        return true
    }

    /**
     * Consume one boundary once. The actual adapter must freshly gate dispatch
     * and cancel the old operation on revocation. An already-dispatched
     * request cannot be guaranteed unsent; this prevents later/stale dispatch
     * permission and publication. Stage A independently validates redirects.
     */
    fun authorize(ticket: Ticket, next: RequestBoundary, fresh: Map<String, Any?>): Boolean {
        val active = owned(ticket) ?: return false
        if (!matches(active.reservation.writeLast, fresh)) {
            current = null
            return false
        }
        if (!active.acknowledged) return false
        val expected = when (active.boundary) {
            null -> RequestBoundary.LATEST
            RequestBoundary.LATEST -> RequestBoundary.DESCRIPTOR
            RequestBoundary.DESCRIPTOR -> RequestBoundary.DESCRIPTOR_CDN
            RequestBoundary.DESCRIPTOR_CDN -> null
        }
        if (next != expected) return false
        current = active.copy(boundary = next)
        return true
    }

    /**
     * The owner calls this and publishes on its serialized UI context without
     * a suspension, with fresh preferences. It must discard/clear results on
     * revocation and use a separate Stage C gate before download/installation.
     */
    fun finish(ticket: Ticket, candidate: OriginalUpdateTrust.Candidate?, fresh: Map<String, Any?>): Completion {
        val active = owned(ticket) ?: return Completion.Detached
        if (!matches(active.reservation.writeLast, fresh) || !active.acknowledged || active.boundary == null) {
            current = null
            return Completion.Detached
        }
        current = null
        if (candidate == null) return Completion.NoVerifiedUpdate
        return if (active.boundary == RequestBoundary.DESCRIPTOR || active.boundary == RequestBoundary.DESCRIPTOR_CDN) {
            Completion.Verified(candidate)
        } else Completion.NoVerifiedUpdate
    }

    /** Return the detached ticket for the caller to cancel, after invalidation. */
    fun preferencesChanged(fresh: Map<String, Any?>): Ticket? {
        val active = current ?: return null
        val observed = OriginalUpdateCheckPolicy.observe(fresh)
        val reservation = active.reservation
        val valid = observed.consent == OriginalUpdateCheckPolicy.Consent.ALLOWED &&
            observed.validLast &&
            (if (active.acknowledged) observed.last == reservation.writeLast
            else observed.last == reservation.previousLast || observed.last == reservation.writeLast)
        if (valid) return null
        current = null
        return reservation.ticket
    }

    fun cancel(ticket: Ticket): Boolean {
        if (owned(ticket) == null) return false
        current = null
        return true
    }

    fun dispose(): Ticket? {
        disposed = true
        val ticket = current?.reservation?.ticket
        current = null
        return ticket
    }

    private fun owned(ticket: Ticket): Active? =
        current?.takeIf { !disposed && it.reservation.ticket === ticket }

    private fun matches(last: Long, fresh: Map<String, Any?>): Boolean {
        val observed = OriginalUpdateCheckPolicy.observe(fresh)
        return observed.consent == OriginalUpdateCheckPolicy.Consent.ALLOWED &&
            observed.validLast && observed.last == last
    }
}
