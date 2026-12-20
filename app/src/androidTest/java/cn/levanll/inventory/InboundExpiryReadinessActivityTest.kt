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
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class InboundExpiryReadinessActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun expiryFieldsGateSaveAndRemainDraftOnly() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val now = System.currentTimeMillis()
        val legacy = runBlocking {
            db.withTransaction {
                check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
                val id = db.itemDao().insert(ItemEntity(name = "QA Legacy", spec = "S", quantity = 1.0,
                    expiryEnabled = true, productionDate = null, shelfLifeDays = 7,
                    createdAt = now, updatedAt = now))
                db.recordDao().insert(StockRecordEntity(itemId = id, type = "IN", delta = 1.0,
                    beforeQty = 0.0, afterQty = 1.0, createdAt = now))
                id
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
        fun marker(value: String) { Log.i("InvExpiryQa", value) }
        fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1
        }
        val fab = hasContentDescription("Add Stock") and hasClickAction()
        val shelfMatcher = hasTestTag("qa.expiry.shelf-life")
        val expiry = compose.onNodeWithTag("inbound.expiry.switch")
        val name = compose.onNodeWithTag("qa.expiry.name")
        val save = compose.onNodeWithText("Save", substring = false)
        val shelf = compose.onNode(shelfMatcher)
        fun plain(node: SemanticsNodeInteraction) =
            node.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        val shelfWarning = "Enter a positive whole number of days"
        val dateWarning = "Choose a production date"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(fab).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) compose.onNode(decline).performClick()
            waitFor(fab)
            compose.onNode(fab).assertIsDisplayed().performClick()
            waitFor(hasTestTag("qa.expiry.name"))
            name.performScrollTo().performTextReplacement("QA New")
            expiry.performScrollTo().assertIsOff()
            save.assertIsEnabled()
            expiry.performClick().assertIsOn()
            shelf.performScrollTo().assertIsDisplayed()
            assertEquals("30", plain(shelf))
            save.assertIsEnabled()
            shelf.performTextClearance()
            assertEquals("", plain(shelf))
            save.assertIsNotEnabled()
            compose.onNodeWithText(shelfWarning, useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
            marker("EXPIRY_READY_BLANK_BLOCKS_SAVE_AND_EXPLAINS")

            shelf.performScrollTo().performTextReplacement("0")
            assertEquals("0", plain(shelf))
            save.assertIsNotEnabled()
            compose.onNodeWithText(shelfWarning, useUnmergedTree = true).assertExists()
            marker("EXPIRY_READY_ZERO_BLOCKS_SAVE_AND_EXPLAINS")

            compose.onNodeWithText("7 d", substring = false).performScrollTo().performClick()
            assertEquals("7", plain(shelf))
            compose.onNodeWithText(shelfWarning, useUnmergedTree = true).assertDoesNotExist()
            save.assertIsEnabled()
            shelf.performScrollTo().performTextClearance()
            save.assertIsNotEnabled()
            expiry.performScrollTo().performClick().assertIsOff()
            shelf.assertDoesNotExist()
            save.assertIsEnabled()
            marker("EXPIRY_READY_POSITIVE_AND_OFF_RESTORE_SAVE")
            compose.onNode(hasContentDescription("Back") and hasClickAction()).assertIsDisplayed().performClick()

            val legacyChip = hasText("QA Legacy (S)", substring = false) and hasClickAction()
            waitFor(legacyChip)
            compose.onNode(legacyChip).assertIsDisplayed().performClick()
            compose.waitUntil(15_000) {
                var ready = false
                scenario.onActivity {
                    val s = ViewModelProvider(it)[MainViewModel::class.java].inbound.value
                    ready = s.existingItemId == legacy && !s.initializing &&
                        s.expiryEnabled && s.productionDate == null && s.shelfLifeDays == 7
                }
                ready
            }
            compose.onNodeWithText(dateWarning).performScrollTo().assertIsDisplayed()
            save.assertIsNotEnabled()
            scenario.onActivity { I18n.set(Lang.ZH) }
            compose.onNodeWithText("请选择生产日期").performScrollTo().assertIsDisplayed()
            val zhSave = compose.onNodeWithText("保存", substring = false).assertIsNotEnabled()
            shelf.performScrollTo().performTextClearance()
            compose.onNodeWithText("请输入正整数天数", useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
            zhSave.assertIsNotEnabled()
            marker("EXPIRY_READY_LEGACY_MISSING_DATE_AND_BILINGUAL_HINTS")
            compose.onNode(hasContentDescription("返回") and hasClickAction()).assertIsDisplayed().performClick()
        }
        assertEquals(before, snapshot())
        marker("EXPIRY_READY_NO_SAVE_NO_BUSINESS_WRITES")
    }
}
