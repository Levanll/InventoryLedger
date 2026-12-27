package cn.levanll.inventory.domain

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

/**
 * Inactive native legacy-setting adapter. This must be the sole process writer
 * of the two update_check keys when activation is reviewed. SharedPreferences
 * is not a cross-process CAS or proof against an uncooperative same-UID writer.
 * No Activity holds the owner; no preference listener is treated as a write
 * detector. Explicit same-value commands go through OriginalUpdateOwner.
 */
internal object AndroidOriginalUpdateRuntime {
    private val lock = Any()
    private var instance: Bound? = null

    /** One owned cancellable Wire per exact check attempt, never reused. */
    internal interface CheckWire : OriginalBoundedTransport.Wire, java.io.Closeable {
        val cleanupUnconfirmed: Boolean
    }
    internal fun interface CheckWireFactory {
        // Construction only, no request; the returned object owns one attempt.
        fun create(current: () -> Boolean): CheckWire
    }
    internal val apacheFactory = CheckWireFactory { current -> ApacheOriginalUpdateWire(current) }

    internal class Bound internal constructor(
        internal val factory: CheckWireFactory,
        private val store: LegacyStore
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private lateinit var ownerRef: OriginalUpdateOwner
        val owner: OriginalUpdateOwner get() = ownerRef
        init {
            ownerRef = OriginalUpdateOwner(scope, Dispatchers.IO, store, System::currentTimeMillis) { ticket, gate, installed ->
                // Trusted concrete/fake factory creates one wire for this
                // exact ticket. No stopped singleton may serve a later check.
                val wire = try { factory.create { gate.current(ticket) } }
                    catch (failure: Throwable) {
                        try { ownerRef.quarantinePhysical() } catch (closing: Throwable) {
                            if (rank(closing) > rank(failure)) throw closing
                        }
                        throw failure
                    }
                var primary: Throwable? = null
                try {
                    if (!gate.current(ticket)) null
                    else OriginalBoundedTransport(wire).inspect(ticket, gate, installed.packageName,
                        installed.versionName, installed.versionCode)
                } catch (failure: Throwable) {
                    primary = failure
                    throw failure
                } finally {
                    // Actual worker finally, even when D1 converts ordinary
                    // rejection to null. No after-drain success inferred.
                    var terminal = primary
                    fun record(t: Throwable) {
                        if (terminal == null || rank(t) > rank(terminal!!)) terminal = t
                    }
                    fun quarantine() {
                        try { ownerRef.quarantinePhysical() } catch (t: Throwable) { record(t) }
                    }
                    try { wire.close() } catch (t: Throwable) { record(t); quarantine() }
                    try { if (wire.cleanupUnconfirmed) quarantine() }
                    catch (t: Throwable) { record(t); quarantine() }
                    terminal?.let { throw it }
                }
            }
        }

        private fun rank(t: Throwable): Int = when (t) {
            is Error -> 3
            is java.util.concurrent.CancellationException -> 2
            else -> 1
        }

        /**
         * Future owned physical task must call the corresponding observer in
         * finally after its actual drain, even if a protocol returns null or
         * cancellation/fatal escapes. This is a one-way refusal, not authority.
         */
        fun observePhysicalCleanup(inspector: AndroidOriginalArchiveInspector) {
            if (inspector.cleanupUnconfirmed) owner.quarantinePhysical()
        }
        fun observePhysicalCleanup(stager: AndroidOriginalSessionStager) {
            if (stager.cleanupUnconfirmed) owner.quarantinePhysical()
        }
        fun observePhysicalCleanup(wire: ApacheOriginalUpdateWire) {
            if (wire.cleanupUnconfirmed) owner.quarantinePhysical()
        }

        suspend fun observed(): OriginalUpdateCheckPolicy.Observed = withContext(Dispatchers.IO) {
            OriginalUpdateCheckPolicy.observe(store.snapshot())
        }
    }

    /**
     * Binding is deliberately inactive: no production caller. Future activation
     * binds only the reviewed singleton factory, never User/Activity-provided
     * transport. Each exact check creates a fresh owned wire. No different
     * factory or new owner can replace a process instance.
     */
    fun bind(context: Context, factory: CheckWireFactory): Bound = synchronized(lock) {
        val app = context.applicationContext
        check(app.packageName == OriginalUpdateTrust.PACKAGE)
        val old = instance
        if (old != null) {
            check(old.factory === factory)
            return@synchronized old
        }
        val prefs = app.getSharedPreferences(OriginalUpdateCheckPolicy.PREF, Context.MODE_PRIVATE)
        Bound(factory, LegacyStore(prefs)).also { instance = it }
    }

    internal class LegacyStore internal constructor(
        private val prefs: SharedPreferences
    ) : OriginalUpdateOwner.Store {
        private val lock = Any()

        // Copy only both exact legacy keys, including absent and wrong types.
        // Do not normalize malformed preferences or touch unrelated keys.
        override fun snapshot(): Map<String, Any?> = synchronized(lock) { snapshotLocked() }

        private fun snapshotLocked(): Map<String, Any?> {
            val all = prefs.all
            val result = LinkedHashMap<String, Any?>(2)
            for (key in listOf(OriginalUpdateCheckPolicy.ENABLED, OriginalUpdateCheckPolicy.LAST_CHECK)) {
                if (all.containsKey(key)) result[key] = all[key]
            }
            return result
        }

        override fun compareAndCommit(
            expected: OriginalUpdateCheckPolicy.Observed,
            mutation: OriginalUpdateOwner.Mutation
        ): OriginalUpdateOwner.Commit = synchronized(lock) {
            val actual = OriginalUpdateCheckPolicy.observe(snapshotLocked())
            if (!actual.validLast || actual.consent == OriginalUpdateCheckPolicy.Consent.INVALID ||
                expected != actual) return@synchronized OriginalUpdateOwner.Commit.CONFLICT
            val editor = prefs.edit()
            val wanted = when (mutation) {
                is OriginalUpdateOwner.Mutation.ReserveAttempt -> {
                    if (actual.consent != OriginalUpdateCheckPolicy.Consent.ALLOWED ||
                        mutation.last <= 0 || mutation.last < (actual.last ?: 0L))
                        return@synchronized OriginalUpdateOwner.Commit.CONFLICT
                    editor.putLong(OriginalUpdateCheckPolicy.LAST_CHECK, mutation.last)
                    actual.copy(last = mutation.last)
                }
                is OriginalUpdateOwner.Mutation.SetConsent -> {
                    editor.putBoolean(OriginalUpdateCheckPolicy.ENABLED, mutation.enabled)
                    actual.copy(consent = if (mutation.enabled)
                        OriginalUpdateCheckPolicy.Consent.ALLOWED else OriginalUpdateCheckPolicy.Consent.DENIED)
                }
            }
            // commit is synchronous here, on the owner's worker. Even false
            // may update in-process memory. Never infer durable success from it.
            if (!editor.commit()) return@synchronized OriginalUpdateOwner.Commit.UNVERIFIED
            val fresh = OriginalUpdateCheckPolicy.observe(snapshotLocked())
            if (fresh == wanted) OriginalUpdateOwner.Commit.DURABLE
            else OriginalUpdateOwner.Commit.UNVERIFIED
        }
    }
}
