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
import cn.levanll.inventory.ui.QaStatsOverviewHold
import cn.levanll.inventory.ui.StatsTab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatsOverviewOrderActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun newerMonthWinsAfterOldSuccessAndFailureBothResume() {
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
        fun itemCount(): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(0, itemCount())
        val ids = runBlocking {
            assertEquals(0, db.recordDao().listAllForExport().size)
            listOf(previous to oldName, latest to newName).map { (month, name) ->
                val time = month.startMillis() + 3_600_000L
                val id = db.itemDao().insert(ItemEntity(name = name, quantity = 2.0, createdAt = time, updatedAt = time))
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = "IN", delta = 2.0, beforeQty = 0.0, afterQty = 2.0, createdAt = time
                ))
                id
            }
        }
        val seededItems = runBlocking { ids.map { db.itemDao().getById(it) } }
        val seededRecords = runBlocking { db.recordDao().listAllForExport() }
        assertEquals(2, seededRecords.size)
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
            fun assertLatestMonth() {
                compose.waitUntil(10_000) {
                    val state = vm.statsState.value
                    !state.loading && state.month == latest && state.tab == StatsTab.INVENTORY &&
                        state.rows.map { it.itemName } == listOf(newName)
                }
                compose.onNode(click(latest.label())).assertIsDisplayed()
                list.performScrollToNode(txt(newName))
                compose.onNode(txt(newName)).assertIsDisplayed()
                compose.onNode(txt(oldName)).assertDoesNotExist()
            }
            assertLatestMonth()

            for (staleFailure in listOf(false, true)) {
                val gate = QaStatsOverviewHold.Gate(previous)
                compose.runOnIdle { QaStatsOverviewHold.pending = gate }
                try {
                    compose.onNode(hasContentDescription("Previous month", substring = false) and hasClickAction())
                        .assertIsDisplayed().performClick()
                    compose.waitUntil(15_000) { gate.entered.isCompleted }
                    assertEquals(listOf(oldName), runBlocking { gate.entered.await() })
                    assertEquals(previous, vm.statsState.value.month)
                    assertFalse(gate.finished.isCompleted)
                    compose.onNode(hasContentDescription("Next month", substring = false) and hasClickAction())
                        .assertIsDisplayed().assertIsEnabled().performClick()
                    assertLatestMonth()
                    gate.release.complete(staleFailure)
                    compose.waitUntil(12_000) { gate.resumed.isCompleted && gate.finished.isCompleted }
                    assertEquals(staleFailure, runBlocking { gate.resumed.await() })
                    assertLatestMonth()
                    assertNull(vm.toast.value)
                    compose.onNode(txt("Load failed: QA stale stats failure")).assertDoesNotExist()
                    evidence(if (staleFailure) "STATS_OVERVIEW_DISCARDS_STALE_FAILURE" else "STATS_OVERVIEW_DISCARDS_STALE_SUCCESS")
                } finally {
                    gate.release.complete(false)
                    compose.runOnIdle { QaStatsOverviewHold.pending = null }
                }
            }
        }
        assertEquals(2, itemCount())
        runBlocking {
            assertEquals(seededItems, ids.map { db.itemDao().getById(it) })
            assertEquals(seededRecords, db.recordDao().listAllForExport())
        }
        evidence("STATS_OVERVIEW_NO_INVENTORY_WRITE")
    }
}
