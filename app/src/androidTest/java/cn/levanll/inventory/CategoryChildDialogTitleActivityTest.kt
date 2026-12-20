package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CategoryChildDialogTitleActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun localizesExistingBuiltInParentPathWithoutSaving() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val dao = db.categoryDao()
        fun itemCount(): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(0, itemCount())
        assertEquals(0, runBlocking { db.recordDao().listAllForExport().size })
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        val list = compose.onNodeWithTag("qa_category_add_path_list", useUnmergedTree = true)
        val dialog = isDialog()
        fun inDialog(text: String) = hasText(text, substring = false) and hasAnyAncestor(dialog)
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }
        fun add(label: String) = hasContentDescription(label, substring = false) and hasClickAction()
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val initialLang = I18n.lang
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { I18n.set(Lang.EN) }
                waitFor(inDialog("Allow update checks?"))
                compose.onNode(inDialog("Don't allow") and hasClickAction()).performClick()
                compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
                val before = runBlocking { dao.listAll() }
                val food = before.single { it.name == "食品" && it.parentId == null && it.depth == 1 && it.source == "system" }
                before.single { it.name == "饮料" && it.parentId == food.id && it.depth == 2 && it.source == "system" }
                compose.onNode(hasText("Stats", substring = false) and hasClickAction()).performClick()
                compose.onNode(hasText("Category management", substring = false) and hasClickAction()).performClick()
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("qa_category_add_path_list").fetchSemanticsNodes().size == 1 }
                fun verify(label: String, title: String, otherTitle: String, cancel: String) {
                    val action = add(label)
                    list.performScrollToNode(action)
                    compose.onNode(action, useUnmergedTree = true).assertIsDisplayed().assert(button).performClick()
                    waitFor(inDialog(title))
                    compose.onNode(inDialog(title)).assertIsDisplayed()
                    compose.onNode(inDialog(otherTitle)).assertDoesNotExist()
                    assertEquals(before, runBlocking { dao.listAll() })
                    compose.onNode(inDialog(cancel) and hasClickAction()).assertIsDisplayed().performClick()
                    compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
                    assertEquals(before, runBlocking { dao.listAll() })
                }
                verify("Add subcategory under Food / Beverages", "New under Food / Beverages", "New under 食品 / 饮料", "Cancel")
                evidence("CATEGORY_CHILD_TITLE_EN")
                scenario.onActivity { I18n.set(Lang.ZH) }
                waitFor(hasText("分类管理", substring = false))
                verify("在「食品 / 饮料」下添加子分类", "在「食品 / 饮料」下新建", "New under Food / Beverages", "取消")
                evidence("CATEGORY_CHILD_TITLE_ZH")
            }
        } finally {
            inst.runOnMainSync { I18n.set(initialLang) }
        }
        assertEquals(0, itemCount())
        assertEquals(0, runBlocking { db.recordDao().listAllForExport().size })
        evidence("CATEGORY_CHILD_TITLE_NO_DATA_CHANGE")
    }
}
