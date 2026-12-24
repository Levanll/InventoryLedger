package cn.levanll.inventory

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.StatsDetailPhase
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The only approved direct existing production VM +1 on private known synthetic qty2. */
class StatsDetailCurrentMonthRefreshUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualCurrentMonthBackgroundPublicationClosesOldHistoryAndReopensExactRecords() {
        val qa = StatsDetailUiQa(compose)
        qa.checkEnvironment(setOf("normal"))
        val a = qa.seed("A", 2.0)
        val b = qa.seed("B", 5.0)
        val ids = setOf(a.item, b.item)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            qa.awaitInventory(vm, ids)
            qa.openStats(vm, true, ids)
            assertEquals(2, vm.statsState.value.overview.inCount)
            val beforeRead = qa.snapshot()
            qa.openAll(true)
            qa.ready(vm, null, listOf(b.record, a.record))
            compose.onAllNodesWithText("QA Same", useUnmergedTree = true).assertCountEquals(2)
            qa.close(vm)
            assertArrayEquals(beforeRead, qa.snapshot())
            qa.openItem(a, true)
            val old = qa.ready(vm, a.item, listOf(a.record))
            qa.detailText("title", "QA Same（A）")
            compose.onAllNodesWithText("QA Same", useUnmergedTree = true).assertCountEquals(1)
            val beforeBytes = qa.snapshot()
            assertArrayEquals(beforeRead, beforeBytes)
            val before = RecoverySnapshotDecoderV1.decode(beforeBytes)
            val item = before.items.single { it.id == a.item }
            assertEquals(2.0, item.quantity, 0.0)
            assertEquals(2, before.items.size)
            assertEquals(2, before.records.size)
            assertEquals(a.record, before.records.single { it.itemId == a.item }.id)
            assertEquals(b.record, before.records.single { it.itemId == b.item }.id)
            val from = System.currentTimeMillis()
            // Direct real VM trigger, NOT an inventory-screen stock gesture.
            scenario.onActivity {
                assertSame(old, vm.statsState.value.detail)
                vm.adjustQty(a.item, 1.0) { error("positive synthetic adjustment must not reach zero") }
            }
            compose.waitUntil(15_000) {
                val s = vm.statsState.value
                s.detail is StatsDetailPhase.Closed && !s.loading && !s.overviewLoadFailed &&
                    s.month == qa.month && s.overview.inCount == 3 &&
                    s.rows.singleOrNull { it.itemId == a.item }?.let { it.inQty == 3.0 && it.endQty == 3.0 && it.recordCount == 2 } == true
            }
            compose.onNode(qa.tab(true, true)).assertIsSelected()
            compose.onAllNodesWithTag("stats.detail.screen").assertCountEquals(0)
            val until = System.currentTimeMillis()
            val afterBytes = qa.snapshot()
            val after = RecoverySnapshotDecoderV1.decode(afterBytes)
            val added = after.records.single { row -> before.records.none { it.id == row.id } }
            assertEquals(before.sequences.stockRecord + 1, added.id)
            assertEquals(a.item, added.itemId)
            assertEquals("IN", added.type)
            assertEquals("MANUAL", added.reason)
            assertEquals("Quick add", added.note)
            assertEquals(1.0, added.delta, 0.0)
            assertEquals(2.0, added.beforeQty, 0.0)
            assertEquals(3.0, added.afterQty, 0.0)
            assertNull(added.batchId)
            assertNull(added.revertedBy)
            assertTrue(added.createdAt in from..until)
            assertTrue(added.createdAt >= qa.at && added.createdAt < qa.month.endMillis())
            assertEquals(added.createdAt, after.items.single { it.id == a.item }.updatedAt)
            assertEquals(before.copy(
                items = before.items.map { if (it.id == a.item) it.copy(quantity = 3.0, updatedAt = added.createdAt) else it },
                records = (before.records + added).sortedBy { it.id },
                sequences = before.sequences.copy(stockRecord = added.id)
            ), after)
            qa.openItem(a, true)
            val reopened = qa.ready(vm, a.item, listOf(a.record, added.id))
            assertNotSame(old.request, reopened.request)
            qa.close(vm)
            qa.openAll(true)
            qa.ready(vm, null, listOf(added.id, b.record, a.record))
            qa.close(vm)
            assertArrayEquals(afterBytes, qa.snapshot())
        }
    }
}
