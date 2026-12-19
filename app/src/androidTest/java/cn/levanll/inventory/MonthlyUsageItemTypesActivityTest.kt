package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.StatsService
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MonthlyUsageItemTypesActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun usedItemTypesFollowOnlyOutRecordsAcrossMonthBoundary() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }
        val db = AppDatabase.get(context)
        val current = YearMonth.now()
        val prior = current.prev()
        val older = prior.prev()
        val records = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            suspend fun item(name: String, qty: Double): Long =
                db.itemDao().insert(ItemEntity(name = name, spec = "QA", quantity = qty,
                    createdAt = older.startMillis(), updatedAt = current.startMillis()))
            suspend fun record(id: Long, type: String, delta: Double, before: Double, after: Double, time: Long) {
                db.recordDao().insert(StockRecordEntity(itemId = id, type = type, delta = delta,
                    beforeQty = before, afterQty = after, createdAt = time))
            }
            val a = item("QA Use A", 2.0)
            val b = item("QA Use B", 1.0)
            val c = item("QA Use C", 2.0)
            val d = item("QA Use D", 1.0)
            record(a, RecType.IN, 2.0, 0.0, 2.0, current.startMillis())
            record(b, RecType.ADJUST, 1.0, 0.0, 1.0, current.startMillis() + 1)
            record(c, RecType.OUT, -1.0, 4.0, 3.0, prior.startMillis() + 10)
            record(c, RecType.OUT, -1.0, 3.0, 2.0, current.startMillis() - 1)
            record(d, RecType.ADJUST, 1.0, 0.0, 1.0, older.startMillis())
            val stats = StatsService(db)
            assertEquals(2, stats.overview(current).activeItems)
            assertEquals(0, stats.overview(current).usedItems)
            assertEquals(1, stats.overview(prior).usedItems)
            assertEquals(0, stats.overview(older).usedItems)
            db.recordDao().listAllForExport()
        }
        assertEquals(5, records.size)
        val tab = hasClickAction() and hasText("Stats", substring = false)
        val deny = hasText("Don't allow") or hasText("不允许")
        val notUsed = "No stock removals for the selected month"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            compose.waitUntil(15_000) {
                compose.onAllNodes(deny).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(tab).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(deny).fetchSemanticsNodes().size == 1) compose.onNode(deny).performClick()
            compose.onNode(tab).assertIsDisplayed().performClick()
            fun waitForCount(month: YearMonth, tag: String, value: String) {
                val ready = hasTestTag(tag) and hasText(value, substring = false)
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithText(month.label()).fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodes(ready).fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithTag(tag).assertTextEquals(value)
            }
            waitForCount(current, "qa_stock_item_types_count", "2")
            compose.onNodeWithText("Monthly usage").performClick()
            waitForCount(current, "qa_usage_item_types_count", "0")
            compose.onNodeWithText("Item types used").assertIsDisplayed()
            compose.onNodeWithText(notUsed).assertIsDisplayed()
            compose.onNodeWithContentDescription("Previous month").performClick()
            waitForCount(prior, "qa_usage_item_types_count", "1")
            compose.onNodeWithText("QA Use C").assertIsDisplayed()
            compose.onNodeWithText(notUsed).assertDoesNotExist()
            compose.onNodeWithContentDescription("Previous month").performClick()
            waitForCount(older, "qa_usage_item_types_count", "0")
            compose.onNodeWithText(notUsed).assertIsDisplayed()
            compose.onNodeWithText("Choose another month above.").assertIsDisplayed()
        }
        runBlocking { assertEquals(records, db.recordDao().listAllForExport()) }
    }
}
