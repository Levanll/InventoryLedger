package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.AppException
import cn.levanll.inventory.domain.InboundResult
import kotlinx.coroutines.CompletableDeferred

internal object InboundSaveQaGate {
    class Hold(val name: String, val error: String? = null) {
        val entered = CompletableDeferred<Long>()
        val release = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
    }

    @Volatile var hold: Hold? = null

    suspend fun intercept(name: String, value: InboundResult?, error: AppException?) {
        val target = hold?.takeIf { it.name == name } ?: return
        check(target.error == error?.code)
        val id = value?.recordId ?: (error?.payload?.get("existingId") as? Number)?.toLong()
        target.entered.complete(checkNotNull(id))
        target.release.await()
    }

    fun afterPublication(name: String) {
        hold?.takeIf { it.name == name }?.complete?.complete(Unit)
    }
}
