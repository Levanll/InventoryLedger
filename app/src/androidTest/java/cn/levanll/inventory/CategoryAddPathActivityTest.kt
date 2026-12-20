package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CategoryAddPathActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun namesSameNamedCategoriesByPathWithoutSaving() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val dao = db.categoryDao()
        val rootA = "QA Pantry"
        val rootB = "QA Garage"
        val child = "QA Drinks"
        val leaf = "QA leaf"
        fun itemCount(): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        runBlocking {
            assertEquals(0, itemCount())
            assertEquals(0, db.recordDao().listAllForExport().size)
            val now = System.currentTimeMillis()
            fun row(name: String, parent: Long?, depth: Int, order: Int) = CategoryEntity(
                name = name, parentId = parent, depth = depth, sort = order, createdAt = now,
            )
            val a = dao.insert(row(rootA, null, 1, -300))
            val b = dao.insert(row(rootB, null, 1, -200))
            val childA = dao.insert(row(child, a, 2, 0))
            dao.insert(row(child, b, 2, 0))
            dao.insert(row(leaf, childA, 3, 0))
        }
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        val list = compose.onNodeWithTag("qa_category_add_path_list", useUnmergedTree = true)
        val dialog = isDialog()
        fun inDialog(text: String) = hasText(text, substring = false) and hasAnyAncestor(dialog)
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }
        fun add(path: String) = hasContentDescription("Add subcategory under $path", substring = false) and hasClickAction()
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            waitFor(inDialog("Allow update checks?"))
            compose.onNode(inDialog("Don't allow") and hasClickAction()).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            compose.onNode(hasText("Stats", substring = false) and hasClickAction()).performClick()
            compose.onNode(hasText("Category management", substring = false) and hasClickAction()).performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("qa_category_add_path_list").fetchSemanticsNodes().size == 1 }
            list.performScrollToNode(hasText(leaf, substring = false))
            compose.onNodeWithText(leaf).assertIsDisplayed()
            compose.onNode(add("$rootA / $child / $leaf")).assertDoesNotExist()
            val pathA = "$rootA / $child"
            val pathB = "$rootB / $child"
            list.performScrollToNode(add(pathA))
            compose.onNode(add(pathA), useUnmergedTree = true).assertIsDisplayed().assert(button)
            list.performScrollToNode(add(pathB))
            val actionB = compose.onNode(add(pathB), useUnmergedTree = true).assertIsDisplayed().assert(button)
            evidence("CATEGORY_ADD_DISTINCT_PATHS_AND_DEPTH_LIMIT")
            val before = runBlocking { dao.listAll() }
            actionB.performSemanticsAction(SemanticsActions.OnClick) { it() }
            compose.onNode(inDialog("New under $pathB")).assertIsDisplayed()
            compose.onNode(inDialog("New under $pathA")).assertDoesNotExist()
            assertEquals(before, runBlocking { dao.listAll() })
            compose.onNode(inDialog("Cancel") and hasClickAction()).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            assertEquals(before, runBlocking { dao.listAll() })
            evidence("CATEGORY_ADD_RIGHT_DIALOG_AND_CANCEL")
        }
        assertEquals(0, itemCount())
        assertEquals(0, runBlocking { db.recordDao().listAllForExport().size })
        evidence("CATEGORY_ADD_NO_STOCK_WRITES")
    }
}
