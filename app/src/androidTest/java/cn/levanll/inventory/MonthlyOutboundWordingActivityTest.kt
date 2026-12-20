package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.StatsTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MonthlyOutboundWordingActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun outboundWordingExplainsGrossUndoRecordsWithoutChangingAmounts() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            target.packageName == "cn.levanll.inventory" &&
            (target.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(target)
        val items = db.itemDao()
        val records = db.recordDao()
        val month = YearMonth.now()
        val start = month.startMillis() + 10_000L
        val addUndo = "QA Added then undone"
        val outUndo = "QA Removed then undone"
        val trueOut = "QA Actual removal"
        val ids = runBlocking {
            db.withTransaction {
                check(items.countInStock() == 0 && records.listAllForExport().isEmpty())
                suspend fun item(name: String, quantity: Double) =
                    items.insert(ItemEntity(name = name, spec = "S", quantity = quantity,
                        createdAt = start, updatedAt = start + 10))
                suspend fun record(id: Long, type: String, delta: Double, before: Double,
                                   after: Double, at: Long, reason: String? = null, note: String? = null) =
                    records.insert(StockRecordEntity(itemId = id, type = type, delta = delta,
                        beforeQty = before, afterQty = after, createdAt = at, reason = reason, note = note))

                val a = item(addUndo, 0.0)
                val b = item(outUndo, 10.0)
                val c = item(trueOut, 8.0)
                val aOrig = record(a, "IN", 5.0, 0.0, 5.0, start)
                val aUndo = record(a, "OUT", -5.0, 5.0, 0.0, start + 1, "REVERT", "Revert #$aOrig")
                records.markReverted(listOf(aOrig), aUndo)
                val bOrig = record(b, "OUT", -6.0, 10.0, 4.0, start + 2)
                val bUndo = record(b, "IN", 6.0, 4.0, 10.0, start + 3, "REVERT", "Revert #$bOrig")
                records.markReverted(listOf(bOrig), bUndo)
                record(c, "OUT", -2.0, 10.0, 8.0, start + 4)
                listOf(b, a, c)
            }
        }
        fun snapshot() = runBlocking(Dispatchers.IO) {
            val sql = db.openHelper.readableDatabase
            listOf("item", "stock_record").associateWith { table ->
                sql.query("SELECT * FROM $table ORDER BY id").use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add((0 until cursor.columnCount).map {
                            if (cursor.isNull(it)) null else cursor.getString(it)
                        })
                    }
                }
            }
        }
        val before = snapshot()
        val ordered = runBlocking { records.monthlyConsumption(month.startMillis(), month.endMillis()) }
        assertEquals(ids, ordered.map { it.itemId })
        assertEquals(listOf(6.0, 5.0, 2.0), ordered.map { it.outQty })
        assertEquals(listOf(1, 1, 1), ordered.map { it.recordCount })
        runBlocking {
            val summary = requireNotNull(records.monthSummary(month.startMillis(), month.endMillis()))
            assertEquals(13.0, summary.outQty, 0.0)
            assertEquals(3, summary.outCount)
        }
        fun marker(value: String) { Log.i("InvOutboundQa", value) }
        marker("MONTHLY_OUTBOUND_ROOM_GROSS_UNDO_AND_ACTUAL_OUT")

        val stats = hasText("统计", substring = false) and hasClickAction()
        val outbound = hasText("月度出库", substring = false) and hasClickAction()
        val stock = hasText("月度库存量", substring = false) and hasClickAction()
        val note = "出库统计包含已撤销的出库和撤销产生的出库，不等于净消耗。"
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(stats).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) compose.onNode(decline).performClick()
            waitFor(stats)
            compose.onNode(stats).assertIsDisplayed().performClick()
            waitFor(outbound)
            compose.onNode(outbound).assertIsDisplayed().assertIsNotSelected().performClick()
            compose.onNode(outbound).assertIsSelected()
            compose.onNodeWithText("月度消耗", substring = false).assertDoesNotExist()
            val list = compose.onNode(hasScrollToIndexAction())
            list.performScrollToNode(hasText(note, substring = false))
            compose.onNodeWithText(note, substring = false).assertIsDisplayed()
            marker("MONTHLY_OUTBOUND_ACTIVITY_TRUTHFUL_TAB_AND_UNDO_EXPLANATION")

            compose.waitUntil(15_000) {
                var ready = false
                scenario.onActivity {
                    val s = ViewModelProvider(it)[MainViewModel::class.java].statsState.value
                    ready = !s.loading && !s.overviewLoadFailed && s.month == month &&
                        s.tab == StatsTab.CONSUMPTION && s.rows.map { r -> r.itemId } == ids &&
                        s.rows.map { r -> r.outQty } == listOf(6.0, 5.0, 2.0) && s.overview.outCount == 3
                }
                ready
            }
            for ((item, count) in listOf(outUndo to 6, addUndo to 5, trueOut to 2)) {
                val row = hasText("$item（S）", substring = false) and
                    hasText("出库 $count", substring = false) and
                    hasText("出库笔数：1", substring = false) and hasClickAction()
                list.performScrollToNode(row)
                compose.onNode(row).assertIsDisplayed()
                compose.onNodeWithText("消耗 $count", substring = false).assertDoesNotExist()
            }
            marker("MONTHLY_OUTBOUND_ACTIVITY_PRESERVES_EXACT_AMOUNTS")

            compose.onNode(stock).assertIsDisplayed().performClick()
            compose.onNode(stock).assertIsSelected()
            compose.waitUntil(15_000) {
                var ready = false
                scenario.onActivity {
                    val s = ViewModelProvider(it)[MainViewModel::class.java].statsState.value
                    ready = !s.loading && !s.overviewLoadFailed && s.tab == StatsTab.INVENTORY && s.rows.size == 3
                }
                ready
            }
            list.performScrollToNode(hasText("出库笔数", substring = false))
            compose.onNodeWithText(note, substring = false).assertDoesNotExist()
            val balance = hasText("$outUndo（S）", substring = false) and
                hasText("结存 10", substring = false) and hasClickAction()
            list.performScrollToNode(balance)
            compose.onNode(balance).assertIsDisplayed()
            marker("MONTHLY_OUTBOUND_STOCK_TAB_STAYS_BALANCE")
        }
        assertEquals(before, snapshot())
        marker("MONTHLY_OUTBOUND_NO_BUSINESS_WRITES")
    }
}
