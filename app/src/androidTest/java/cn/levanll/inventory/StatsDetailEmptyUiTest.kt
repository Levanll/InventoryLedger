package cn.levanll.inventory

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** One explicitly owned fixture-only history deletion, never a product feature or user data. */
class StatsDetailEmptyUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualWholeMonthEmptyAndSelectedItemEmptyRemainDistinctBothLanguages() {
        val qa = StatsDetailUiQa(compose)
        qa.checkEnvironment(setOf("normal"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            qa.awaitInventory(vm)
            qa.openStats(vm, true, emptySet())
            val virgin = qa.snapshot()
            assertTrue(qa.decoded().records.isEmpty())
            for (zh in listOf(true, false)) {
                if (!zh) qa.changeLanguage(false)
                qa.openAll(zh)
                qa.ready(vm, null, emptyList())
                qa.detailText("empty", if (zh) "该月没有记录" else "No records for this month")
                qa.close(vm)
                assertArrayEquals(virgin, qa.snapshot())
            }
            qa.changeLanguage(true)
            val seed = qa.seed("Only", 2.0)
            qa.touch(compose.onNode(qa.tab(true, false)), "Inventory tab")
            qa.openStats(vm, true, setOf(seed.item))
            val overview = vm.statsState.value
            assertEquals(1, overview.overview.inCount)
            assertEquals(1, overview.rows.single().recordCount)
            assertEquals(seed.item, overview.rows.single().itemId)
            val beforeBytes = qa.snapshot()
            val before = RecoverySnapshotDecoderV1.decode(beforeBytes)
            val record = before.records.single()
            assertEquals(seed.record, record.id)
            assertEquals(seed.item, record.itemId)
            assertEquals("IN", record.type)
            assertEquals(2.0, record.delta, 0.0)
            assertEquals(2.0, before.items.single().quantity, 0.0)
            assertTrue(record.createdAt >= qa.month.startMillis() && record.createdAt < qa.month.endMillis())
            // Fixture-owned single deletion only, after actual valid overview is visible.
            runBlocking(Dispatchers.IO) {
                qa.db.withTransaction {
                    qa.db.openHelper.writableDatabase.compileStatement(
                        "DELETE FROM stock_record WHERE id=? AND item_id=? AND created_at>=? AND created_at<? AND type='IN' AND delta=2.0"
                    ).use {
                        it.bindLong(1, seed.record)
                        it.bindLong(2, seed.item)
                        it.bindLong(3, qa.month.startMillis())
                        it.bindLong(4, qa.month.endMillis())
                        assertEquals(1, it.executeUpdateDelete())
                    }
                }
            }
            val afterBytes = qa.snapshot()
            val after = RecoverySnapshotDecoderV1.decode(afterBytes)
            assertEquals(before.copy(records = emptyList()), after)
            assertSame("overview must still be the actual selected snapshot", overview, vm.statsState.value)
            // Explicit click on still-rendered real selected item, not private state injection.
            for (zh in listOf(true, false)) {
                if (!zh) qa.changeLanguage(false)
                assertEquals(seed.item, vm.statsState.value.rows.single().itemId)
                qa.openItem(seed, zh)
                qa.ready(vm, seed.item, emptyList())
                qa.detailText("empty", if (zh) "所选商品在该月没有记录" else "No records for the selected item this month")
                qa.close(vm)
                assertArrayEquals(afterBytes, qa.snapshot())
            }
        }
    }
}
