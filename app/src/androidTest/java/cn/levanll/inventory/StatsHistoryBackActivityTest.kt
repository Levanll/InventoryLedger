package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StatsHistoryBackActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun systemBackClosesRecordDetailsAndKeepsStatsOpen() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun evidence(value: String) = instrumentation.sendStatus(2, Bundle().apply {
            putString("inventoryQaEvidence", value)
        })
        val db = AppDatabase.get(context)
        val current = YearMonth.now()
        val label = "QA Back Inventory"
        val records = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            val id = db.itemDao().insert(ItemEntity(name = label, spec = "QA", quantity = 2.0,
                createdAt = current.startMillis(), updatedAt = current.startMillis()))
            db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN, delta = 2.0,
                beforeQty = 0.0, afterQty = 2.0, createdAt = current.startMillis() + 1))
            db.recordDao().listAllForExport()
        }
        assertEquals(1, records.size)
        val tab = hasClickAction() and hasText("Stats", substring = false)
        val deny = hasText("Don't allow") or hasText("不允许")
        val overview = hasText("Monthly stock", substring = false)
        val historyBack = hasText("‹", substring = false) and hasClickAction()
        val itemRow = hasText(label, substring = false) and hasClickAction()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val monthLabel = current.label()
            val allRecords = hasClickAction() and hasText("All records in $monthLabel", substring = false)
            compose.waitUntil(15_000) {
                compose.onAllNodes(deny).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(tab).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(deny).fetchSemanticsNodes().size == 1) compose.onNode(deny).performClick()
            compose.onNode(tab).assertIsDisplayed().performClick()
            fun waitFor(matcher: SemanticsMatcher) {
                compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
            }
            fun openAndReturn(target: SemanticsMatcher, marker: String) {
                waitFor(target)
                compose.onNode(target).performClick()
                waitFor(historyBack)
                compose.onNode(overview).assertDoesNotExist()
                compose.onNodeWithText(monthLabel).assertIsDisplayed()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitFor(overview)
                compose.onNode(overview).assertIsDisplayed()
                compose.onNodeWithText(monthLabel).assertIsDisplayed()
                compose.onNode(historyBack).assertDoesNotExist()
                assertEquals(Lifecycle.State.RESUMED, scenario.state)
                evidence(marker)
            }
            openAndReturn(allRecords, "STATS_BACK_MONTH_RETURNS")
            openAndReturn(itemRow, "STATS_BACK_ITEM_RETURNS")
        }
        runBlocking { assertEquals(records, db.recordDao().listAllForExport()) }
        evidence("STATS_BACK_RECORDS_UNCHANGED")
    }
}
