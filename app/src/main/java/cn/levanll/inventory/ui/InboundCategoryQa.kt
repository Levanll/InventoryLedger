package cn.levanll.inventory.ui

import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred

internal object InboundCategoryQa {
    @Volatile var hide: Long? = null
    val first = CompletableDeferred<Long>()
    val release = CompletableDeferred<Unit>()
    val finished = CompletableDeferred<Unit>()
    val calls = ConcurrentLinkedQueue<Long>()
    suspend fun remember(id: Long) {
        calls.add(id)
        if (first.complete(id)) {
            release.await()
            finished.complete(Unit)
        }
    }
}
