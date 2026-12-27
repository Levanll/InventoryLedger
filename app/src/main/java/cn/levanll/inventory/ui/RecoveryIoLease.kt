package cn.levanll.inventory.ui

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

/**
 * Called by the two recovery UI workers. Acquire only inside a started
 * suspend worker, never queue: a detached cancelled provider operation
 * keeps the mutex until it actually exits. Busy is an admission hint;
 * the mutex is the final exclusion gate.
 */
internal class RecoveryIoLease {
    private val mutex = Mutex()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()

    suspend fun <T> runOr(unavailable: T, block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        if (!mutex.tryLock()) return unavailable
        try {
            _busy.value = true
            currentCoroutineContext().ensureActive()
            val result = block()
            currentCoroutineContext().ensureActive()
            return result
        } finally {
            // Clear while still locked; a synchronous competing admission
            // can only fail closed until the mutex is actually released.
            _busy.value = false
            mutex.unlock()
        }
    }
}
