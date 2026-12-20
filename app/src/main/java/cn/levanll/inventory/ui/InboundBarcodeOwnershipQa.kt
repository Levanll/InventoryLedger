package cn.levanll.inventory.ui

import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.BarcodeLookupService
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred

internal object InboundBarcodeOwnershipQa {
    private val scripts = ConcurrentLinkedQueue<Script>()
    val accepted = AtomicInteger()

    class Script(
        val code: String,
        private val info: BarcodeLookupService.ProductInfo?,
        private val path: String? = null,
        private val row: ItemEntity? = null,
        private val heldStage: String
    ) {
        val entered = CompletableDeferred<String>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<String>()
        val categoryCalls = AtomicInteger()
        val itemCalls = AtomicInteger()

        private suspend fun checkpoint(stage: String) {
            if (heldStage == stage) {
                check(entered.complete(stage))
                release.await()
            }
        }

        suspend fun provider(): BarcodeLookupService.ProductInfo? {
            checkpoint("provider")
            return info
        }

        suspend fun category(categoryId: Long): String? {
            check(categoryId == info?.categoryId)
            categoryCalls.incrementAndGet()
            checkpoint("category")
            return path
        }

        suspend fun item(raw: String): ItemEntity? {
            check(raw == code)
            itemCalls.incrementAndGet()
            checkpoint("item")
            return row
        }
    }

    fun enqueue(script: Script) { scripts.add(script) }

    fun take(code: String): Script {
        val script = checkNotNull(scripts.poll()) { "Unexpected barcode; QA has no real lookup fallback" }
        check(script.code == code)
        accepted.incrementAndGet()
        return script
    }

    fun assertDrained() { check(scripts.isEmpty()) }
}
