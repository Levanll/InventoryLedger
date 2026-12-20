package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RecentStockShortlistActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun recentShowsThreeAvailableItemsAndReopensExactTargetWithoutWrites() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val items = db.itemDao()
        val records = db.recordDao()
        val now = System.currentTimeMillis()
        val seeds = runBlocking {
            db.withTransaction {
                check(items.countInStock() == 0 && records.listAllForExport().isEmpty())
                suspend fun item(spec: String, qty: Double, updated: Long, deleted: Boolean = false) =
                    items.insert(ItemEntity(name = "QA Tea", spec = spec, quantity = qty,
                        createdAt = 1, updatedAt = updated, deletedAt = if (deleted) 1 else null))
                suspend fun record(id: Long, type: String, at: Long) {
                    val (before, after) = if (type == "OUT") 2.0 to 1.0 else 0.0 to 1.0
                    records.insert(StockRecordEntity(itemId = id, type = type,
                        delta = after - before, beforeQty = before, afterQty = after, createdAt = at))
                }

                val alpha = item("A", 2.0, 42)
                val beta = item("B", 2.0, 80)
                val gamma = item("C", 1.0, 64)
                val outsideLimit = item("D", 1.0, 999)
                val adjustOnly = item("Adjust only", 1.0, 1000)
                val zeroOne = item("Zero one", 0.0, 1100)
                val deleted = item("Deleted", 1.0, 1200, deleted = true)
                val zeroTwo = item("Zero two", 0.0, 1300)
                record(alpha, "IN", 100)
                record(alpha, "IN", 105)
                record(beta, "OUT", 102)
                record(gamma, "IN", 103)
                record(outsideLimit, "OUT", 90)
                record(outsideLimit, "ADJUST", 800)
                record(adjustOnly, "ADJUST", 900)
                record(zeroOne, "OUT", 201)
                record(deleted, "IN", 202)
                record(zeroTwo, "OUT", 203)
                listOf(beta, gamma, alpha)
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
        val roomIds = runBlocking { items.listRecentUsed(now, Constants.RECENT_ITEM_LIMIT).map { it.id } }
        assertEquals(listOf(3, 8, 10), listOf(Constants.RECENT_ITEM_LIMIT,
            before.getValue("item").size, before.getValue("stock_record").size))
        assertEquals(seeds, roomIds)
        Log.i("InvRecentQa", "RECENT_ROOM_POSITIVE_BACKFILL_ORDER")

        val tag = "qa.recent.stock.chip"
        val fab = hasContentDescription("Add Stock") and hasClickAction()
        val back = hasContentDescription("Back") and hasClickAction()
        val expected = listOf("QA Tea (B)", "QA Tea (C)", "QA Tea (A)")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 3
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) compose.onNode(decline).performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 3 }
            compose.onNodeWithText("Recent: ", substring = false).assertIsDisplayed()
            val chips = compose.onAllNodesWithTag(tag).fetchSemanticsNodes()
            assertEquals(expected, chips.map { n -> n.config[SemanticsProperties.Text].single().text })
            check(chips.zipWithNext().all { (a, b) -> a.positionInRoot.x < b.positionInRoot.x })
            expected.forEach { chip ->
                compose.onNode(hasTestTag(tag) and hasText(chip) and hasClickAction()).assertIsDisplayed()
            }
            Log.i("InvRecentQa", "RECENT_ACTIVITY_POSITIVE_THREE_CHIPS_IN_ORDER")

            compose.onNode(hasTestTag(tag) and hasText(expected[1]) and hasClickAction()).performTouchInput { click() }
            compose.waitUntil(15_000) {
                var targetReady = false
                scenario.onActivity {
                    val state = ViewModelProvider(it)[MainViewModel::class.java].inbound.value
                    targetReady = state.existingItemId == seeds[1] && !state.initializing &&
                        state.openError == null && state.name == "QA Tea" && state.spec == "C" && state.qty == 1.0
                }
                targetReady
            }
            compose.onNode(hasSetTextAction() and hasText("QA Tea")).assertIsDisplayed()
            val prefilledSpec = compose.onNodeWithTag("qa.recent.target.spec").assertIsDisplayed().assertIsNotEnabled()
            assertEquals("C", prefilledSpec.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals(before, snapshot())
            Log.i("InvRecentQa", "RECENT_ACTIVITY_EXACT_CHIP_TARGET")

            compose.onNode(back).assertIsDisplayed().performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 3 }
            compose.onNode(fab).assertIsDisplayed()
        }
        assertEquals(before, snapshot())
        Log.i("InvRecentQa", "RECENT_CANCEL_NO_ITEM_OR_RECORD_WRITES")
    }
}
