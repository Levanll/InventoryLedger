package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MonthlyRecordMetricsActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun countsUnlikeUnitsWithoutAddingTheirQuantities() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val current = YearMonth.now()
        val previous = current.prev()
        val ids = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            assertEquals(0, db.recordDao().listAllForExport().size)
            val stamp = previous.startMillis() + 60_000L
            val qty = db.itemDao().insert(ItemEntity(name = "QA measured liquid", spec = "QA liquid",
                unit = "毫升", quantity = 0.0, createdAt = stamp, updatedAt = stamp))
            val bottle = db.itemDao().insert(ItemEntity(name = "QA bottles", spec = "QA containers",
                unit = "瓶", quantity = 0.0, createdAt = stamp, updatedAt = stamp))
            val bag = db.itemDao().insert(ItemEntity(name = "QA bags", spec = "QA package",
                unit = "袋", quantity = 0.0, createdAt = stamp, updatedAt = stamp))
            suspend fun record(id: Long, month: YearMonth, type: String, amount: Double, index: Int, reason: String? = null) {
                val inbound = type == RecType.IN
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = type, delta = if (inbound) amount else -amount,
                    beforeQty = if (inbound) 0.0 else amount, afterQty = if (inbound) amount else 0.0,
                    createdAt = month.startMillis() + 60_000L + index, reason = reason,
                ))
            }
            record(qty, previous, RecType.OUT, 500.0, 0)
            record(bag, previous, RecType.OUT, 1.0, 1)
            record(qty, current, RecType.IN, 900.0, 0)
            record(bottle, current, RecType.IN, 7.0, 1)
            record(qty, current, RecType.OUT, 250.0, 2)
            record(bottle, current, RecType.OUT, 2.0, 3, reason = "REVERT")
            listOf(qty, bottle, bag)
        }
        fun snapshot() = runBlocking {
            Pair(ids.map { requireNotNull(db.itemDao().getById(it)) }, db.recordDao().listAllForExport())
        }
        val before = snapshot()
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        val dialog = isDialog()
        fun awaitNode(matcher: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1
        }
        fun scoped(label: String, value: String) =
            hasText(value, substring = false) and hasAnyAncestor(hasTestTag("qa_metric_$label"))
        fun assertMetric(label: String, value: String) {
            val m = scoped(label, value)
            awaitNode(m)
            compose.onNode(m).assertIsDisplayed()
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { activity ->
                I18n.set(Lang.EN)
                vm = ViewModelProvider(activity)[MainViewModel::class.java]
            }
            val gate = hasText("Allow update checks?", substring = false) and hasAnyAncestor(dialog)
            awaitNode(gate)
            compose.onNode(hasText("Don't allow", substring = false) and hasClickAction() and hasAnyAncestor(dialog)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            compose.onNode(hasText("Stats", substring = false) and hasClickAction()).performClick()
            assertMetric("Inbound records", "2")
            assertMetric("Outbound records", "2")
            compose.onNode(hasText("Monthly usage", substring = false) and hasClickAction()).performClick()
            assertMetric("Outbound records", "2")
            assertMetric("Records vs last month", "0%")
            val list = compose.onNodeWithTag("qa_metrics_list", useUnmergedTree = true)
            fun product(name: String, quantity: String, unit: String) {
                val row = hasTestTag("qa_metric_item_$name")
                list.performScrollToNode(row)
                compose.onNode(row, useUnmergedTree = true).assertIsDisplayed()
                compose.onNode(hasText(quantity, substring = false) and hasAnyAncestor(row), useUnmergedTree = true)
                    .assertIsDisplayed()
                compose.onNode(hasText(unit, substring = false) and hasAnyAncestor(row), useUnmergedTree = true)
                    .assertIsDisplayed()
            }
            product("QA measured liquid", "Used 250", "ml")
            product("QA bottles", "Used 2", "bottle")
            evidence("MONTH_METRICS_COUNTS_AND_REAL_ITEM_UNITS")
            compose.onNode(hasContentDescription("Previous month", substring = false) and hasClickAction()).performClick()
            compose.waitUntil(15_000) {
                vm.statsState.value.let { it.month == previous && !it.loading && it.overview.outCount == 2 }
            }
            list.performScrollToIndex(0)
            assertMetric("Outbound records", "2")
            assertMetric("Records vs last month", "—")
            evidence("MONTH_METRICS_PREVIOUS_ZERO_WITHOUT_TREND")
        }
        assertEquals(before, snapshot())
        evidence("MONTH_METRICS_NO_DATA_WRITE")
    }
}
