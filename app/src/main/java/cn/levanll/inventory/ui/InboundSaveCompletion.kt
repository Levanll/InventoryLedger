package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.AppException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A committed save always refreshes shared data, but only its live form can consume the result. */
internal suspend fun <T> finishInboundSave(
    saveMutex: Mutex,
    isCurrentForm: () -> Boolean,
    save: suspend () -> T,
    onCommitted: suspend (T) -> Unit,
    onCurrentSuccess: (T) -> Unit,
    onCurrentFailure: (AppException) -> Unit
): Unit = saveMutex.withLock {
    val result = try {
        save()
    } catch (error: AppException) {
        if (isCurrentForm()) onCurrentFailure(error)
        return@withLock
    }
    onCommitted(result)
    if (isCurrentForm()) onCurrentSuccess(result)
    Unit
}
