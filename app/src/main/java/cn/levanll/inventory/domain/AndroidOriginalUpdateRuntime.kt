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

    internal class Bound internal constructor(
        internal val wire: OriginalBoundedTransport.Wire,
        private val store: LegacyStore
    ) {
        // One process lifetime, not a ViewModel scope. No automatic request.
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val transport = OriginalBoundedTransport(wire)
        val owner = OriginalUpdateOwner(
            scope, Dispatchers.IO, store, System::currentTimeMillis
        ) { ticket, gate, installed ->
            transport.inspect(ticket, gate, installed.packageName,
                installed.versionName, installed.versionCode)
        }

        suspend fun observed(): OriginalUpdateCheckPolicy.Observed = withContext(Dispatchers.IO) {
            OriginalUpdateCheckPolicy.observe(store.snapshot())
        }
    }

    /**
     * Binding is deliberately inactive: no production caller or native Wire in
     * this candidate. The future activation must bind only its audited concrete
     * singleton wire, never User/Activity-provided transport. No different
     * wire or new owner can replace a process instance.
     */
    fun bind(context: Context, wire: OriginalBoundedTransport.Wire): Bound = synchronized(lock) {
        val app = context.applicationContext
        check(app.packageName == OriginalUpdateTrust.PACKAGE)
        val old = instance
        if (old != null) {
            check(old.wire === wire)
            return@synchronized old
        }
        val prefs = app.getSharedPreferences(OriginalUpdateCheckPolicy.PREF, Context.MODE_PRIVATE)
        Bound(wire, LegacyStore(prefs)).also { instance = it }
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
