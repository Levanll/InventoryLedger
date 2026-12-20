package cn.levanll.inventory.ui

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred

internal object InboundSelectionSaveQa {
    data class Arrival(val ids: List<Long>, val category: String?)

    class Gate(val stage: String, val key: String) {
        val claimed = AtomicBoolean(false)
        val entered = CompletableDeferred<Arrival>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Boolean>()
    }

    val gates = ConcurrentHashMap<Pair<String, String>, Gate>()

    suspend fun beforePublish(stage: String, key: String, ids: List<Long>, path: String?): Gate? {
        val gate = gates[stage to key] ?: return null
        if (!gate.claimed.compareAndSet(false, true)) return null
        gate.entered.complete(Arrival(ids, path))
        gate.release.await()
        return gate
    }
}
