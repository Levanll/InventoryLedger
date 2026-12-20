package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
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
import cn.levanll.inventory.ui.QaStatsDetailGate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StatsDetailOrderActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun ignoresLateDetailReadsAcrossMonthChangesNewRequestsAndBack() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val now = YearMonth.now()
        val prev = now.prev()
        val name = "QA synthetic tea"
        val id = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use { c ->
                check(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
            assertEquals(0, db.recordDao().listAllForExport().size)
            val stamp = prev.startMillis() + 60_000L
            val item = db.itemDao().insert(ItemEntity(name = name, quantity = 2.0, createdAt = stamp, updatedAt = stamp))
            for (ym in listOf(prev, now)) {
                db.recordDao().insert(StockRecordEntity(itemId = item, type = RecType.IN, delta = 1.0,
                    beforeQty = 0.0, afterQty = 1.0, createdAt = ym.startMillis() + 60_000L))
            }
            item
        }
        fun snapshot() = runBlocking { Pair(db.itemDao().getById(id), db.recordDao().listAllForExport()) }
        val before = snapshot()
        fun evidence(s: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", s) })
        val all = isDialog()
        fun inDialog(text: String) = hasText(text, substring = false) and hasAnyAncestor(all)
        fun start(open: () -> Unit): QaStatsDetailGate.Ticket {
            val ticket = QaStatsDetailGate.enqueue()
            open()
            assertTrue("Exact held read did not start", ticket.started.await(8, TimeUnit.SECONDS))
            return ticket
        }
        fun release(ticket: QaStatsDetailGate.Ticket) {
            ticket.release.complete(Unit)
            assertTrue("Exact held read did not finish", ticket.finished.await(8, TimeUnit.SECONDS))
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { activity ->
                I18n.set(Lang.EN)
                vm = ViewModelProvider(activity)[MainViewModel::class.java]
            }
            compose.waitUntil(15_000) { compose.onAllNodes(inDialog("Allow update checks?")).fetchSemanticsNodes().size == 1 }
            compose.onNode(inDialog("Don't allow") and hasClickAction()).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(all).fetchSemanticsNodes().isEmpty() }
            compose.onNode(hasText("Stats", substring = false) and hasClickAction()).performClick()
            fun settled(month: YearMonth) {
                compose.waitUntil(15_000) {
                    val s = vm.statsState.value
                    s.month == month && !s.loading && s.rows.any { it.itemId == id }
                }
            }
            fun overview(month: YearMonth) {
                settled(month)
                val s = vm.statsState.value
                assertEquals(null, s.detailItemId)
                assertTrue(s.detailRows.isEmpty() && !s.showAllDetails)
                compose.onNode(hasText(month.label(), substring = false) and hasClickAction()).assertIsDisplayed()
            }
            fun changeMonth(month: YearMonth, description: String) {
                compose.onNode(hasContentDescription(description, substring = false) and hasClickAction()).performClick()
                overview(month)
            }
            fun itemRead() = start { scenario.onActivity { vm.openItemDetail(id, name) } }
            fun allRead() = start { scenario.onActivity { vm.openMonthDetails() } }
            fun allShown() {
                compose.waitUntil(15_000) { vm.statsState.value.showAllDetails && vm.statsState.value.detailRows.isNotEmpty() }
                compose.onNodeWithText("All records in ${prev.label()}").assertIsDisplayed()
            }
            overview(now)
            val staleMonth = itemRead()
            changeMonth(prev, "Previous month")
            val prevOverview = vm.statsState.value.overview
            release(staleMonth)
            overview(prev)
            assertEquals(prevOverview, vm.statsState.value.overview)
            val staleAba = allRead()
            changeMonth(now, "Next month")
            changeMonth(prev, "Previous month")
            release(staleAba)
            overview(prev)
            evidence("STATS_DETAIL_MONTH_CHANGE_AND_ABA")
            val olderItem = itemRead()
            val newerAll = allRead()
            release(newerAll)
            allShown()
            release(olderItem)
            allShown()
            evidence("STATS_DETAIL_NEWER_ALL_WINS")
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            overview(prev)
            val staleAfterBack = allRead()
            val openingItem = itemRead()
            release(openingItem)
            val detailHeading = hasText(name, substring = false) and
                hasAnySibling(hasText(prev.label(), substring = false))
            compose.onNode(detailHeading, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(id, vm.statsState.value.detailItemId)
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            overview(prev)
            release(staleAfterBack)
            overview(prev)
            evidence("STATS_DETAIL_BACK_STAYS_CLOSED")
        }
        assertEquals(before, snapshot())
        evidence("STATS_DETAIL_NO_DATA_WRITES")
    }
}
