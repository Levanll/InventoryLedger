package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class InventoryCategoryRecoveryActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private data class Seeded(val a: Long, val b: Long, val aItem: Long, val bItem: Long)

    @Test
    fun clearsStrandedCategoryWhenOnlyOneActiveRootRemains() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val seeded = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            assertEquals(0, db.recordDao().listAllForExport().size)
            SeedData.ensureSeeded(db)
            val cats = CategoryService(db)
            val a = cats.create(null, "QA Empty Root")
            val b = cats.create(null, "QA Active Root")
            val now = System.currentTimeMillis()
            val aItem = db.itemDao().insert(ItemEntity(
                name = "QA A used", spec = "QA A", categoryId = a, quantity = 0.0, createdAt = now, updatedAt = now,
            ))
            val bItem = db.itemDao().insert(ItemEntity(
                name = "QA B live", spec = "QA B", categoryId = b, quantity = 1.0, createdAt = now, updatedAt = now,
            ))
            assertEquals(listOf(b), db.categoryDao().listRootStats().map { it.id })
            Seeded(a, b, aItem, bItem)
        }
        fun snapshot() = runBlocking {
            Triple(
                db.categoryDao().listAll(),
                listOf(db.itemDao().getById(seeded.aItem), db.itemDao().getById(seeded.bItem)),
                db.recordDao().listAllForExport(),
            )
        }
        val before = snapshot()
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        val all = hasText("All", substring = false) and hasClickAction() and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        val visibleB = hasContentDescription("Add stock: QA B live (QA B)", substring = false) and hasClickAction() and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { activity ->
                I18n.set(Lang.EN)
                vm = ViewModelProvider(activity)[MainViewModel::class.java]
            }
            val dialog = isDialog()
            val consentTitle = hasText("Allow update checks?", substring = false) and hasAnyAncestor(dialog)
            compose.waitUntil(15_000) { compose.onAllNodes(consentTitle).fetchSemanticsNodes().size == 1 }
            compose.onNode(consentTitle).assertIsDisplayed()
            val decline = hasText("Don't allow", substring = false) and hasClickAction() and hasAnyAncestor(dialog)
            compose.onNode(decline).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            compose.waitUntil(15_000) {
                vm.inventory.value.let { it.selectedCat == null && it.cats.map { c -> c.id } == listOf(seeded.b) &&
                    it.items.map { i -> i.id } == listOf(seeded.bItem) }
            }
            compose.onNode(visibleB).assertIsDisplayed()
            compose.onNode(all).assertDoesNotExist()
            // Reproduce a retained filter with no corresponding in-stock root, without editing seeded stock.
            scenario.onActivity { vm.setCategory(seeded.a) }
            compose.waitUntil(15_000) {
                vm.inventory.value.let { it.selectedCat == seeded.a && it.cats.map { c -> c.id } == listOf(seeded.b) &&
                    it.items.isEmpty() && it.usedUp.map { i -> i.id } == listOf(seeded.aItem) }
            }
            compose.onNode(visibleB).assertDoesNotExist()
            compose.onNode(all).assertIsDisplayed().assertIsNotSelected()
            evidence("FILTER_STRANDED_STATE_VERIFIED")
            compose.onNode(all).performClick()
            compose.waitUntil(15_000) {
                vm.inventory.value.let { it.selectedCat == null && it.cats.map { c -> c.id } == listOf(seeded.b) &&
                    it.items.map { i -> i.id } == listOf(seeded.bItem) }
            }
            compose.onNode(visibleB).assertIsDisplayed()
            compose.onNode(all).assertDoesNotExist()
            evidence("FILTER_ALL_RESTORES_STOCK")
        }
        assertEquals(before, snapshot())
        evidence("FILTER_NO_DATA_WRITE")
    }
}
