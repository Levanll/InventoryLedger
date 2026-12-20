package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CategoryDeletionPathActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun sameNamedCategoriesShowDistinctParentPathsWithoutDeleting() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }
        fun evidence(marker: String) = inst.sendStatus(2, Bundle().apply {
            putString("inventoryQaEvidence", marker)
        })
        val db = AppDatabase.get(context)
        fun assertNoStockOrRecords() = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
                check(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            assertEquals(0, db.recordDao().listAllForExport().size)
        }
        assertNoStockOrRecords()
        val (first, second) = runBlocking {
            SeedData.ensureSeeded(db)
            val categories = CategoryService(db)
            val a = categories.create(null, "QA Pantry")
            val b = categories.create(null, "QA Garage")
            categories.create(a, "QA Shared") to categories.create(b, "QA Shared")
        }
        val before = runBlocking { db.categoryDao().listForPick() }
        val allBefore = runBlocking { db.categoryDao().listAll() }
        assertEquals("QA Pantry / QA Shared", before.single { it.id == first }.pathName)
        assertEquals("QA Garage / QA Shared", before.single { it.id == second }.pathName)
        fun unchanged() = runBlocking {
            assertEquals(allBefore, db.categoryDao().listAll())
            assertEquals(before, db.categoryDao().listForPick())
        }
        val dialog = isDialog()
        fun waitOne(matcher: SemanticsMatcher) {
            compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            // Decline the app's first-launch optional update check on this disposable fixture.
            val consentTitle = hasText("Allow update checks?", substring = false) and hasAnyAncestor(dialog)
            waitOne(consentTitle)
            compose.onNode(consentTitle).assertIsDisplayed()
            val decline = hasText("Don't allow", substring = false) and hasClickAction() and hasAnyAncestor(dialog)
            compose.onNode(decline).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            compose.onNode(dialog).assertDoesNotExist()
            scenario.onActivity { activity ->
                val settings = ViewModelProvider(activity)[MainViewModel::class.java].settings.value
                assertEquals(true, settings.consentLoaded)
                assertEquals(false, settings.updateCheckEnabled)
            }
            val stats = hasText("Stats", substring = false) and hasClickAction()
            waitOne(stats)
            compose.onNode(stats).assertIsDisplayed().performClick()
            val categories = hasText("Category management", substring = false) and hasClickAction()
            waitOne(categories)
            compose.onNode(categories).assertIsDisplayed().performClick()
            val list = hasTestTag("qa-category-manage-list") and hasScrollToIndexAction()
            waitOne(list)
            fun openAndCancel(id: Long, title: String) {
                val action = hasTestTag("qa-category-delete-$id") and hasClickAction()
                compose.onNode(list).performScrollToNode(action)
                compose.onNode(action).assertIsDisplayed().performClick()
                val marker = hasText(title, substring = false) and hasAnyAncestor(dialog)
                waitOne(marker)
                compose.onNode(marker).assertIsDisplayed()
                val cancel = hasText("Cancel", substring = false) and hasClickAction() and hasAnyAncestor(dialog)
                compose.onNode(cancel).assertIsDisplayed().performClick()
                compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
                compose.onNode(dialog).assertDoesNotExist()
                unchanged()
            }
            openAndCancel(first, "Delete QA Pantry / QA Shared?")
            evidence("CATEGORY_PATH_FIRST_CANCELLED")
            openAndCancel(second, "Delete QA Garage / QA Shared?")
            evidence("CATEGORY_PATH_SECOND_CANCELLED")
        }
        unchanged()
        assertNoStockOrRecords()
        evidence("CATEGORY_PATH_NO_DELETIONS_OR_STOCK_WRITES")
    }
}
