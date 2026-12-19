package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StockFilterAccessibilityActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun categoryFiltersExposeExclusiveSelectionWithoutWritingStock() {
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
        val cats = CategoryService(db)
        val inventory = InventoryService(db)
        val rootNames = listOf("QA Alpha", "QA Beta")
        val stockNames = listOf("Synthetic alpha filter", "Synthetic beta filter")
        val fixture = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            val roots = rootNames.map { cats.create(null, it) }
            val ids = stockNames.zip(roots).map { (name, root) ->
                inventory.inbound(InboundInput(name = name, spec = "QA", unit = "件",
                    qty = 1.0, categoryId = root)).itemId
            }
            assertEquals(roots.toSet(), db.categoryDao().listRootStats().map { it.id }.toSet())
            val records = db.recordDao().listAllForExport()
            assertEquals(2, records.size)
            Triple(ids, roots, records)
        }
        val role = androidx.compose.ui.semantics.SemanticsProperties.Role
        val group = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange
        ) and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.SelectableGroup)
        val vertical = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
        fun chip(label: String) = hasText(label) and SemanticsMatcher.expectValue(
            role, androidx.compose.ui.semantics.Role.RadioButton)
        fun stock(name: String) = SemanticsMatcher.expectValue(role, androidx.compose.ui.semantics.Role.Button) and
            hasContentDescription("Add stock: $name (QA)")
        val stockA = stock(stockNames[0])
        val stockB = stock(stockNames[1])
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodes(group).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) {
                compose.onNode(decline).performClick()
            }
            compose.waitUntil(15_000) { compose.onAllNodes(group).fetchSemanticsNodes().size == 1 }
            fun chipNode(name: String): SemanticsNodeInteraction {
                val matcher = chip(name)
                compose.onNode(group).performScrollToNode(matcher)
                return compose.onNode(matcher).assertIsDisplayed().assertHasClickAction()
            }
            fun checkSelected(name: String) {
                for (label in listOf("All") + rootNames) {
                    if (label == name) chipNode(label).assertIsSelected() else chipNode(label).assertIsNotSelected()
                }
            }
            fun visible(matcher: SemanticsMatcher) {
                compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
                compose.onNode(vertical).performScrollToNode(matcher)
                compose.onNode(matcher).assertIsDisplayed()
            }
            checkSelected("All")
            visible(stockA)
            visible(stockB)

            chipNode(rootNames[0]).performClick()
            checkSelected(rootNames[0])
            compose.waitUntil(15_000) { compose.onAllNodes(stockB).fetchSemanticsNodes().isEmpty() }
            visible(stockA)
            compose.onNode(stockB).assertDoesNotExist()

            chipNode(rootNames[1]).performClick()
            checkSelected(rootNames[1])
            compose.waitUntil(15_000) { compose.onAllNodes(stockA).fetchSemanticsNodes().isEmpty() }
            visible(stockB)
            compose.onNode(stockA).assertDoesNotExist()

            chipNode("All").performClick()
            checkSelected("All")
            visible(stockA)
            visible(stockB)
        }
        runBlocking {
            fixture.first.zip(fixture.second).forEach { (id, root) ->
                val row = requireNotNull(db.itemDao().getById(id))
                assertEquals(root, row.categoryId)
                assertEquals(1.0, row.quantity, 0.0)
            }
            assertEquals(fixture.third, db.recordDao().listAllForExport())
        }
    }
}
