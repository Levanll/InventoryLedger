package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatsItemSpecActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun sameNameRowsShowDistinctSpecsAndOpenExactItem() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)

        val db = AppDatabase.get(context)
        val month = YearMonth.now()
        val start = month.startMillis()
        val end = month.endMillis()
        val instant = start + 3_600_000L
        val specs = listOf("250 g", "500 g", "  ")
        val notes = listOf("QA-A-only", "QA-B-only", "QA-plain")
        fun itemCount(): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(0, itemCount())
        val ids = runBlocking {
            assertEquals(0, db.recordDao().listAllForExport().size)
            specs.mapIndexed { index, spec ->
                val name = if (index < 2) "QA Tea" else "QA Plain"
                val id = db.itemDao().insert(ItemEntity(
                    name = name, spec = spec, unit = "盒", quantity = 3.0,
                    createdAt = instant, updatedAt = instant
                ))
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = "IN", delta = 5.0, beforeQty = 0.0,
                    afterQty = 5.0, createdAt = instant
                ))
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = "OUT", delta = -2.0, beforeQty = 5.0,
                    afterQty = 3.0, createdAt = instant + 1, note = notes[index]
                ))
                id
            }
        }
        val seededItems = runBlocking { ids.map { db.itemDao().getById(it) } }
        val seededRecords = runBlocking { db.recordDao().listAllForExport() }
        assertEquals(6, seededRecords.size)
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        runBlocking {
            val stock = db.recordDao().monthlyByItem(start, end)
            val usage = db.recordDao().monthlyConsumption(start, end)
            for (rows in listOf(stock, usage)) {
                assertEquals(ids, rows.map { it.itemId })
                assertEquals(specs, rows.map { it.itemSpec })
                assertEquals(listOf("QA Tea", "QA Tea", "QA Plain"), rows.map { it.itemName })
                assertEquals(listOf("盒", "盒", "盒"), rows.map { it.unit })
                assertEquals(listOf(2.0, 2.0, 2.0), rows.map { it.outQty })
            }
            assertEquals(listOf(5.0, 5.0, 5.0), stock.map { it.inQty })
            assertEquals(listOf(2, 2, 2), stock.map { it.recordCount })
            assertEquals(listOf(1, 1, 1), usage.map { it.recordCount })
        }
        evidence("STATS_ITEM_SPEC_EXACT_PROJECTION")
        fun txt(value: String) = hasText(value, substring = false)
        fun click(value: String) = txt(value) and hasClickAction()
        fun note(value: String) = hasText(value, substring = true)
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            scene.onActivity { I18n.set(Lang.EN) }
            val dialog = isDialog()
            waitFor(txt("Allow update checks?") and hasAnyAncestor(dialog))
            compose.onNode(click("Don't allow") and hasAnyAncestor(dialog)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            waitFor(click("Stats"))
            compose.onNode(click("Stats")).performClick()
            waitFor(hasTestTag("qa_stats_item_spec_list"))
            val list = compose.onNodeWithTag("qa_stats_item_spec_list")
            fun verify(a: String, b: String) {
                list.performScrollToNode(click(a))
                compose.onNode(click(a)).assertIsDisplayed()
                list.performScrollToNode(click("QA Plain"))
                compose.onNode(click("QA Plain")).assertIsDisplayed()
                list.performScrollToNode(click(b))
                compose.onNode(click(b)).assertIsDisplayed().performClick()
                waitFor(txt(b))
                compose.onNode(txt(b)).assertIsDisplayed()
                waitFor(note("QA-B-only"))
                compose.onNode(note("QA-B-only")).assertIsDisplayed()
                compose.onNode(note("QA-A-only")).assertDoesNotExist()
                compose.onNode(click("‹")).assertIsDisplayed().performClick()
                waitFor(hasTestTag("qa_stats_item_spec_list"))
            }
            verify("QA Tea (250 g)", "QA Tea (500 g)")
            compose.onNode(click("Monthly usage")).assertIsDisplayed().performClick()
            verify("QA Tea (250 g)", "QA Tea (500 g)")
            scene.onActivity { I18n.set(Lang.ZH) }
            verify("QA Tea（250 g）", "QA Tea（500 g）")
        }
        evidence("STATS_ITEM_SPEC_EXACT_DETAILS_BOTH_TABS")
        assertEquals(3, itemCount())
        runBlocking {
            assertEquals(seededItems, ids.map { db.itemDao().getById(it) })
            assertEquals(seededRecords, db.recordDao().listAllForExport())
        }
        evidence("STATS_ITEM_SPEC_NO_INVENTORY_WRITE")
    }
}
