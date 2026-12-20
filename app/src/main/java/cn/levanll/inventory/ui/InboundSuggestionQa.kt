package cn.levanll.inventory.ui

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred

internal object InboundSuggestionQa {
    data class Arrival(val ids: List<Long>, val category: String?)

    class Gate(val stage: String, val key: String) {
        val claimed = AtomicBoolean(false)
        val entered = CompletableDeferred<Arrival>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Boolean>()
    }

    @Volatile var pending: Gate? = null
    @Volatile var acceptedClicks = 0

    suspend fun beforePublish(stage: String, key: String, ids: List<Long>, path: String?): Gate? {
        val gate = pending?.takeIf { it.stage == stage && it.key == key } ?: return null
        if (!gate.claimed.compareAndSet(false, true)) return null
        gate.entered.complete(Arrival(ids, path))
        gate.release.await()
        return gate
    }
}
