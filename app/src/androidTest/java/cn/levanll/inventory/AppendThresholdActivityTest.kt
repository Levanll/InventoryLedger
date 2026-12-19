package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppendThresholdActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun existingAppendHidesThresholdButNewEntryKeepsIt() {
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
        val name = "QA threshold flour"
        val spec = "QA threshold pack"
        val (item, records) = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            val id = InventoryService(db).inbound(InboundInput(
                name = name, spec = spec, unit = "kg", qty = 1.0, categoryId = null, lowThreshold = 2.0,
            )).itemId
            requireNotNull(db.itemDao().getById(id)) to db.recordDao().listAllForExport()
        }
        assertEquals(2.0, item.lowThreshold, 0.0)
        assertEquals(1, records.size)
        val row = hasClickAction() and hasText(name, substring = false) and hasText(spec, substring = false)
        val list = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange
        )
        val decline = hasText("Don't allow") or hasText("不允许")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(list).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) {
                compose.onNode(decline).performClick()
            }
            compose.waitUntil(15_000) {
                compose.onAllNodes(row).fetchSemanticsNodes().size == 1
            }
            compose.onNode(list).performScrollToNode(row)
            compose.onNode(row).assertIsDisplayed().performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("Create new instead").fetchSemanticsNodes().size == 1
            }
            val newItem = compose.onNodeWithText("Create new instead")
            newItem.performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Low stock alert (optional)").assertDoesNotExist()
            newItem.performClick()
            compose.onNodeWithText("Create new instead").assertDoesNotExist()
            compose.onNodeWithText("Low stock alert (optional)").performScrollTo().assertIsDisplayed()
        }
        runBlocking {
            assertEquals(item, db.itemDao().getById(item.id))
            assertEquals(records, db.recordDao().listAllForExport())
        }
    }
}
