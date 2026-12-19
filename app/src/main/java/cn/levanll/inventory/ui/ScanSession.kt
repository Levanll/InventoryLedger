package cn.levanll.inventory.ui

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** One camera use-case set. Close and delivery run on the same UI executor. */
internal class ScanSession(private val ui: Executor) {
    private val open = AtomicBoolean(true)
    private val claimed = AtomicBoolean(false)

    val isOpen: Boolean get() = open.get()
    val acceptsFrames: Boolean get() = isOpen && !claimed.get()

    fun offer(code: String, onScanned: (String) -> Unit) {
        if (!isOpen || !claimed.compareAndSet(false, true)) return
        ui.execute { if (isOpen) onScanned(code) }
    }

    fun close() {
        open.set(false)
    }
}
