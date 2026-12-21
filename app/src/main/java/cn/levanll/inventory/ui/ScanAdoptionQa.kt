package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.BarcodeLookupService
import cn.levanll.inventory.domain.ClassifyResult
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred

internal object ScanAdoptionQa {
    const val code = "QA-SYNTH-ADOPT"
    private val requests = ConcurrentLinkedQueue<Gate>()
    val memos = ConcurrentLinkedQueue<List<Any?>>()
    class Gate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Boolean>()
        suspend fun classify(name: String): ClassifyResult {
            check(name == "QA Adopted")
            entered.complete(Unit)
            release.await()
            return ClassifyResult(302L, "QA Classify path", 1.0, false)
        }
    }
    fun product(raw: String): BarcodeLookupService.ProductInfo {
        check(raw == code)
        return BarcodeLookupService.ProductInfo(raw, "QA Adopted", null, "QA Spec",
            "QA Provider hint", 301L, BarcodeLookupService.Source.NET_OFF)
    }
    fun queue(g: Gate) { requests.add(g) }
    fun take(): Gate = checkNotNull(requests.poll())
    fun remember(barcode: String, name: String, brand: String?, spec: String?, categoryId: Long?, source: String) {
        memos.add(listOf(barcode, name, brand, spec, categoryId, source))
    }
}
