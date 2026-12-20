package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.QaStatsRefreshHold
import cn.levanll.inventory.ui.StatsTab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatsRefreshOwnershipActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun staleBackgroundRefreshNeverReplacesSelectedMonthOrTab() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val latest = YearMonth.now()
        val previous = latest.prev()
        val oldName = "QA prior month item"
        val newName = "QA current month item"
        val usedName = "QA current month used item"
        fun itemCount(): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(0, itemCount())
        val ids = runBlocking {
            assertEquals(0, db.recordDao().listAllForExport().size)
            listOf(previous to oldName, latest to newName, latest to usedName).map { (month, name) ->
                val time = month.startMillis() + 3_600_000L
                val finalQty = if (name == usedName) 1.0 else 2.0
                val id = db.itemDao().insert(ItemEntity(name = name, quantity = finalQty, createdAt = time, updatedAt = time))
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = "IN", delta = 2.0, beforeQty = 0.0, afterQty = 2.0, createdAt = time
                ))
                if (name == usedName) db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = "OUT", delta = -1.0, beforeQty = 2.0, afterQty = 1.0,
                    createdAt = time + 1000L
                ))
                id
            }
        }
        val seededItems = runBlocking { ids.map { db.itemDao().getById(it) } }
        val seededRecords = runBlocking { db.recordDao().listAllForExport() }
        assertEquals(4, seededRecords.size)
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun txt(value: String) = hasText(value, substring = false)
        fun click(value: String) = txt(value) and hasClickAction()
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }

        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            lateinit var vm: MainViewModel
            scene.onActivity {
                I18n.set(Lang.EN)
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            val dialog = isDialog()
            waitFor(txt("Allow update checks?") and hasAnyAncestor(dialog))
            compose.onNode(click("Don't allow") and hasAnyAncestor(dialog)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            waitFor(click("Stats"))
            compose.onNode(click("Stats")).performClick()
            val list = compose.onNodeWithTag("qa_stats_overview_list")
            fun scope(month: YearMonth, tab: StatsTab, names: Set<String>) {
                compose.waitUntil(15_000) {
                    val state = vm.statsState.value
                    state.month == month && state.tab == tab && !state.loading && !state.overviewLoadFailed &&
                        state.rows.map { it.itemName }.toSet() == names
                }
                compose.onNode(click(month.label())).assertIsDisplayed()
                names.forEach { name ->
                    list.performScrollToNode(txt(name))
                    compose.onNode(txt(name)).assertIsDisplayed()
                }
            }
            val latestNames = setOf(newName, usedName)
            val next = hasContentDescription("Next month", substring = false) and hasClickAction()
            val prev = hasContentDescription("Previous month", substring = false) and hasClickAction()
            scope(latest, StatsTab.INVENTORY, latestNames)

            for (fail in listOf(false, true)) {
                val gate = QaStatsRefreshHold.Gate()
                try {
                    compose.onNode(click("Inventory")).performClick()
                    compose.runOnIdle { QaStatsRefreshHold.preliminary = gate }
                    compose.onNode(click("Stats")).performClick()
                    compose.waitUntil(15_000) { gate.entered.isCompleted }
                    compose.onNode(prev).assertIsDisplayed().performClick()
                    scope(previous, StatsTab.INVENTORY, setOf(oldName))
                    gate.release.complete(fail)
                    compose.waitUntil(15_000) { gate.resumed.isCompleted && gate.finished.isCompleted }
                    scope(previous, StatsTab.INVENTORY, setOf(oldName))
                    compose.onNode(txt(newName)).assertDoesNotExist()
                    assertEquals(null, vm.toast.value)
                    compose.onNode(txt("Failed to load stats: QA old preliminary failure")).assertDoesNotExist()
                    evidence(if (fail) "STATS_REFRESH_STALE_FAILURE_REJECTED" else "STATS_REFRESH_STALE_SUCCESS_REJECTED")
                    compose.onNode(next).assertIsDisplayed().assertIsEnabled().performClick()
                    scope(latest, StatsTab.INVENTORY, latestNames)
                } finally {
                    gate.release.complete(false)
                    compose.runOnIdle { QaStatsRefreshHold.preliminary = null }
                }
            }

            val gate = QaStatsRefreshHold.Gate()
            try {
                compose.runOnIdle {
                    QaStatsRefreshHold.background = gate
                    vm.runQaStatsBackgroundRefresh()
                }
                compose.waitUntil(15_000) { gate.entered.isCompleted }
                compose.onNode(click("Monthly usage")).assertIsDisplayed().performClick()
                scope(latest, StatsTab.CONSUMPTION, setOf(usedName))
                gate.release.complete(false)
                compose.waitUntil(15_000) { gate.resumed.isCompleted && gate.finished.isCompleted }
                scope(latest, StatsTab.CONSUMPTION, setOf(usedName))
                compose.onNode(txt(newName)).assertDoesNotExist()
                evidence("STATS_REFRESH_OLD_TAB_ROWS_REJECTED")
            } finally {
                gate.release.complete(false)
                compose.runOnIdle { QaStatsRefreshHold.background = null }
            }
        }
        assertEquals(3, itemCount())
        runBlocking {
            assertEquals(seededItems, ids.map { db.itemDao().getById(it) })
            assertEquals(seededRecords, db.recordDao().listAllForExport())
        }
        evidence("STATS_REFRESH_NO_INVENTORY_WRITE")
    }
}
