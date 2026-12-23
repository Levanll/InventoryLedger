package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.PhysicalCountAudit
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.CountDialogState
import cn.levanll.inventory.ui.CountRefreshStatus
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual UI on a fresh disposable Next app with one deliberately seeded synthetic item. */
class PhysicalCountActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test fun physicalCountPreviewCancelStaleZeroUsedUpAndAuditAreExplicit() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val context = inst.targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            !context.getDatabasePath("inventory.db").exists()) {
            "Only the approved fresh disposable Next debug emulator"
        }

        val db = AppDatabase.get(context)
        val service = InventoryService(db)
        val name = "QA synthetic physical count item"
        val id = runBlocking(Dispatchers.IO) {
            service.inbound(InboundInput(name = name, spec = "fixture", unit = "件",
                qty = 5.0, categoryId = null)).itemId
        }
        val at = System.currentTimeMillis()
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-count-ui", at) }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.items.any { it.id == id } &&
                    vm.settings.value.consentLoaded && I18n.lang == Lang.ZH
            }
            val entry = "physical-count.entry.$id"
            val input = "physical-count.input"
            val confirm = "physical-count.confirm"
            val close = "physical-count.close"

            fun waitReady() {
                compose.waitUntil(15_000) { vm.physicalCountDialog.value is CountDialogState.Ready }
            }
            fun open() {
                compose.waitUntil(15_000) { compose.onAllNodesWithTag(entry).fetchSemanticsNodes().size == 1 }
                compose.onNodeWithTag(entry).assertIsDisplayed().assertIsEnabled().assert(role(Role.Button))
                    .performClick()
                waitReady()
            }
            fun set(value: String) {
                compose.onNodeWithTag(input).performScrollTo().performTextReplacement(value)
            }
            fun save() {
                compose.onNodeWithTag(confirm).assertIsEnabled().performClick()
                compose.waitUntil(15_000) { vm.physicalCountDialog.value is CountDialogState.Saved }
                compose.onNodeWithTag("physical-count.saved").assertIsDisplayed()
            }
            fun closeDialog() {
                compose.onNodeWithTag(close).performClick()
                compose.waitUntil(10_000) { vm.physicalCountDialog.value == CountDialogState.Closed }
            }
            fun qty(expected: Double) {
                assertEquals(expected, runBlocking(Dispatchers.IO) { db.itemDao().getById(id)!!.quantity }, 0.0)
            }

            // Deliberate synthetic same-timestamp metadata writer while the
            // displayed rows still own the old item. No count may silently use it.
            val originalSnapshot = snapshot()
            val original = runBlocking(Dispatchers.IO) { db.itemDao().getById(id)!! }
            val category = runBlocking(Dispatchers.IO) {
                db.openHelper.readableDatabase.query("SELECT id FROM category WHERE (? IS NULL OR id<>?) ORDER BY id LIMIT 1",
                    arrayOf(original.categoryId, original.categoryId)).use {
                    check(it.moveToFirst()); it.getLong(0)
                }
            }
            assertNotEquals(original.categoryId, category)
            runBlocking(Dispatchers.IO) {
                db.openHelper.writableDatabase.execSQL("UPDATE item SET category_id=? WHERE id=?",
                    arrayOf(category, id))
            }
            val changedMetadata = snapshot()
            assertFalse(originalSnapshot.contentEquals(changedMetadata))
            val mutated = runBlocking(Dispatchers.IO) { db.itemDao().getById(id)!! }
            assertEquals(original.updatedAt, mutated.updatedAt)
            assertEquals(category, mutated.categoryId)
            compose.onNodeWithTag(entry).performClick()
            compose.waitUntil(15_000) {
                (vm.physicalCountDialog.value as? CountDialogState.Refused)?.metadataChanged == true
            }
            compose.onAllNodesWithTag(confirm).assertCountEquals(0)
            compose.onAllNodesWithTag("physical-count.recheck").assertCountEquals(0)
            assertArrayEquals(changedMetadata, snapshot())
            // Restore only the deliberately changed synthetic category via test writer
            // before the read-only refresh; no production data or migration.
            runBlocking(Dispatchers.IO) {
                db.openHelper.writableDatabase.execSQL("UPDATE item SET category_id=? WHERE id=?", arrayOf(original.categoryId, id))
            }
            val restoredMetadata = snapshot()
            val restored = runBlocking(Dispatchers.IO) { db.itemDao().getById(id)!! }
            assertEquals(original, restored)
            assertArrayEquals(originalSnapshot, restoredMetadata)
            compose.onNodeWithTag("physical-count.refresh").performClick()
            compose.waitUntil(15_000) {
                (vm.physicalCountDialog.value as? CountDialogState.Refused)?.refreshStatus == CountRefreshStatus.DONE
            }
            assertArrayEquals(restoredMetadata, snapshot())
            closeDialog()

            // Visible active-row affordance is distinct from original stepper semantics.
            compose.onNodeWithTag(entry).assertContentDescriptionEquals("实盘盘点：$name（fixture），账面数量 5 件")
            val minus = compose.onNodeWithContentDescription("减少库存：$name（fixture）").assertHasClickAction()
            val plus = compose.onNodeWithContentDescription("增加库存：$name（fixture）").assertHasClickAction()
            val countBounds = compose.onNodeWithTag(entry).fetchSemanticsNode().boundsInRoot
            assertTrue(minus.fetchSemanticsNode().boundsInRoot.right <= countBounds.left)
            assertTrue(countBounds.right <= plus.fetchSemanticsNode().boundsInRoot.left)
            val beforeCancel = snapshot()
            open()
            compose.onNodeWithTag("physical-count.recorded").performScrollTo().assertIsDisplayed().assertTextEquals("账面数量：5 件")
            compose.onNodeWithTag(confirm).assertIsNotEnabled()
            set("1.001")
            compose.onNodeWithTag(confirm).assertIsNotEnabled()
            set("3.25")
            compose.onNodeWithTag("physical-count.difference").performScrollTo().assertIsDisplayed().assertTextEquals("盘点差额：-1.75 件")
            compose.onNodeWithTag("physical-count.result").performScrollTo().assertIsDisplayed().assertTextEquals("确认后数量：3.25 件")
            closeDialog()
            assertArrayEquals(beforeCancel, snapshot())

            open()
            set("5")
            compose.onNodeWithTag(confirm).assertIsEnabled().performClick()
            compose.waitUntil(15_000) { vm.physicalCountDialog.value is CountDialogState.NoChange }
            compose.onNodeWithTag("physical-count.no-change").assertIsDisplayed()
            closeDialog()
            assertArrayEquals(beforeCancel, snapshot())

            open()
            set("3.25")
            save()
            qty(3.25)
            closeDialog()
            compose.waitUntil(15_000) { vm.inventory.value.items.any { it.id == id && it.quantity == 3.25 } }

            // A real synthetic concurrent ordinary movement after the preview.
            open()
            set("4")
            runBlocking(Dispatchers.IO) { service.adjustQuantity(id, 1.0) }
            val afterWriter = snapshot()
            compose.onNodeWithTag(confirm).performClick()
            compose.waitUntil(15_000) { vm.physicalCountDialog.value is CountDialogState.Refused }
            compose.onNodeWithTag("physical-count.refusal").assertIsDisplayed()
            compose.onNodeWithTag("physical-count.recheck").assertIsEnabled()
            assertArrayEquals(afterWriter, snapshot())
            compose.onNodeWithTag("physical-count.recheck").performClick()
            waitReady()
            compose.onNodeWithTag("physical-count.recorded").performScrollTo().assertIsDisplayed().assertTextEquals("账面数量：4.25 件")
            compose.onNodeWithTag(confirm).assertIsNotEnabled() // prior entered 4 was not reused
            set("0")
            compose.onNodeWithTag("physical-count.difference").performScrollTo().assertIsDisplayed().assertTextEquals("盘点差额：-4.25 件")
            save()
            qty(0.0)
            compose.onAllNodes(hasText("删除「$name」？")).assertCountEquals(0)
            closeDialog()
            compose.waitUntil(15_000) { vm.inventory.value.usedUp.any { it.id == id && it.quantity == 0.0 } }

            // Bilingual used-up entry: ordinary restore/delete still exist separately.
            compose.onNodeWithText("EN").performClick()
            compose.waitUntil(10_000) { I18n.lang == Lang.EN }
            compose.onNodeWithText("Used up · 1").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(entry).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithTag(entry).assertContentDescriptionEquals("Count physical stock: $name (fixture), recorded 0 pcs")
            compose.onNodeWithContentDescription("Add 1 pcs: $name (fixture)").assertIsDisplayed()
            compose.onNodeWithContentDescription("Delete used-up item: $name (fixture)").assertIsDisplayed()
            open()
            compose.onNodeWithTag("physical-count.recorded").performScrollTo().assertIsDisplayed().assertTextEquals("Recorded stock: 0 pcs")
            set("999999")
            compose.onNodeWithTag("physical-count.result").performScrollTo().assertIsDisplayed().assertTextEquals("Resulting stock: 999999 pcs")
            set("0.50")
            compose.onNodeWithTag("physical-count.difference").performScrollTo().assertIsDisplayed().assertTextEquals("Count difference: +0.5 pcs")
            save()
            qty(0.5)
            closeDialog()
            compose.waitUntil(15_000) { vm.inventory.value.items.any { it.id == id && it.quantity == 0.5 } }

            val records = runBlocking(Dispatchers.IO) { db.recordDao().listByItem(id, 20) }
            assertEquals(5, records.size)
            assertEquals(2, records.count { it.type == RecType.IN })
            assertEquals(0, records.count { it.type == RecType.OUT })
            val counts = records.filter { it.type == RecType.ADJUST && it.reason == PhysicalCountAudit.REASON }
            assertEquals(3, counts.size)
            assertEquals(-5.5, counts.sumOf { it.delta }, 1e-9)
            assertTrue(counts.all { it.revertedBy == null && it.batchId == null })
            compose.onNode(hasText("Stats") and role(Role.Tab)).performClick()
            compose.waitUntil(15_000) {
                !vm.statsState.value.loading && vm.statsState.value.rows.any { it.itemId == id && it.adjustCount == 3 }
            }
            compose.onNodeWithText("In 6 · Out 0").assertIsDisplayed()
            compose.onNodeWithText("Net adjustments -5.5 pcs · 3 records").assertIsDisplayed()
            compose.onNodeWithText("$name (fixture)").performClick()
            compose.waitUntil(10_000) { vm.statsState.value.detailRows.any { it.reason == PhysicalCountAudit.REASON } }
            assertEquals(3, vm.statsState.value.detailRows.count { it.reason == PhysicalCountAudit.REASON })
            compose.onAllNodesWithText("Count correction").onFirst().assertIsDisplayed()
            compose.onNodeWithText("4.25 → 0 pcs").assertIsDisplayed()
        }
    }
}
