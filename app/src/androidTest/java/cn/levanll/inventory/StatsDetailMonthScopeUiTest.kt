package cn.levanll.inventory

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.StatsTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual previous/current selected month and outbound view preserve existing detail semantics. */
class StatsDetailMonthScopeUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun selectedMonthAndTabKeepExactItemAndAllRecordScope() {
        val qa = StatsDetailUiQa(compose)
        qa.checkEnvironment(setOf("normal"))
        val a = qa.seed("A")
        val b = qa.seed("B")
        val prev = qa.month.prev()
        val previousAt = prev.startMillis() + 60_000L
        val history = runBlocking(Dispatchers.IO) {
            qa.db.withTransaction {
                val inbound = qa.db.recordDao().insert(StockRecordEntity(itemId = a.item,
                    type = "IN", delta = 1.0, beforeQty = 0.0, afterQty = 1.0, createdAt = previousAt))
                val outbound = qa.db.recordDao().insert(StockRecordEntity(itemId = a.item,
                    type = "OUT", delta = -1.0, beforeQty = 1.0, afterQty = 0.0, createdAt = previousAt))
                inbound to outbound
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            qa.awaitInventory(vm, setOf(a.item, b.item))
            qa.openStats(vm, true, setOf(a.item, b.item))
            val before = qa.snapshot()
            qa.touch(compose.onNodeWithContentDescription("上月"), "Previous month")
            qa.awaitOverview(vm, setOf(a.item), prev)
            qa.openAll(true, prev)
            val total = qa.ready(vm, null, listOf(history.second, history.first), prev)
            qa.detailText("month", qa.monthLabel(true, prev))
            qa.close(vm)
            qa.openItem(a, true)
            val item = qa.ready(vm, a.item, listOf(history.first, history.second), prev)
            assertNotSame(total.request, item.request)
            qa.close(vm)
            qa.touch(compose.onNodeWithText("月度出库"), "Monthly outbound")
            qa.awaitOverview(vm, setOf(a.item), prev, StatsTab.CONSUMPTION)
            qa.openItem(a, true)
            val outbound = qa.ready(vm, a.item, listOf(history.first, history.second), prev, StatsTab.CONSUMPTION)
            assertEquals(listOf("IN", "OUT"), outbound.rows.map { it.type }) // existing item history includes all types
            qa.close(vm)
            qa.openAll(true, prev)
            qa.ready(vm, null, listOf(history.second, history.first), prev, StatsTab.CONSUMPTION)
            qa.close(vm)
            qa.touch(compose.onNodeWithText("月度库存量"), "Monthly stock")
            qa.awaitOverview(vm, setOf(a.item), prev)
            qa.touch(compose.onNodeWithContentDescription("下月"), "Next month")
            qa.awaitOverview(vm, setOf(a.item, b.item))
            qa.openItem(b, true)
            qa.ready(vm, b.item, listOf(b.record))
            qa.close(vm)
            assertArrayEquals(before, qa.snapshot())
        }
    }
}
