package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.QaInboundOpenHold
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InboundOpenOrderActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun newDraftWinsAfterBothObsoleteReadsResume() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        fun itemCount(): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(0, itemCount())
        val oldName = "QA old"
        val barcode = "QA-OLD-ONLY"
        val (catId, oldId) = runBlocking {
            assertTrue(db.recordDao().listAllForExport().isEmpty())
            val now = System.currentTimeMillis()
            val cat = db.categoryDao().insert(CategoryEntity(name = "QA append category", createdAt = now))
            val id = db.itemDao().insert(ItemEntity(
                name = oldName, spec = "250 g", categoryId = cat, barcode = barcode,
                quantity = 1.0, createdAt = now, updatedAt = now
            ))
            db.recordDao().insert(StockRecordEntity(
                itemId = id, type = "IN", delta = 1.0, beforeQty = 0.0, afterQty = 1.0, createdAt = now
            ))
            cat to id
        }
        val seededItem = runBlocking { db.itemDao().getById(oldId) }
        val seededRecords = runBlocking { db.recordDao().listAllForExport() }
        assertEquals(1, seededRecords.size)
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun txt(value: String) = hasText(value, substring = false)
        fun click(value: String) = txt(value) and hasClickAction()
        fun clickableDescription(value: String) = hasContentDescription(value, substring = false) and hasClickAction()
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }

        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            lateinit var vm: MainViewModel
            scene.onActivity {
                I18n.set(Lang.EN)
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            val dialog = isDialog()
            waitFor(txt("Allow update checks?") and hasAnyAncestor(dialog))
            compose.onNode(click("Don't allow") and hasAnyAncestor(dialog)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            val recent = click("QA old (250 g)")
            val nameTag = "qa_inbound_open_name"
            val nameField = hasTestTag(nameTag) and hasSetTextAction()
            val back = clickableDescription("Back")
            val add = clickableDescription("Add Stock")
            fun closeInbound() {
                waitFor(back)
                compose.onNode(back).assertIsDisplayed().performClick()
                compose.waitUntil(10_000) { compose.onAllNodes(nameField).fetchSemanticsNodes().isEmpty() }
            }
            fun assertNewDraft(expected: String) {
                compose.onNodeWithTag(nameTag).assertIsDisplayed().assert(
                    SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(expected))
                )
                assertEquals(expected, vm.inbound.value.name)
                assertNull(vm.inbound.value.existingItemId)
                assertNull(vm.inbound.value.barcode)
                assertEquals(1.0, vm.inbound.value.qty, 0.0)
            }

            for (phase in listOf(QaInboundOpenHold.Phase.DEFAULTS, QaInboundOpenHold.Phase.PRESET)) {
                waitFor(recent)
                val gate = QaInboundOpenHold.Gate(oldId, phase)
                compose.runOnIdle { QaInboundOpenHold.pending = gate }
                try {
                    compose.onNode(recent).assertIsDisplayed().performClick()
                    compose.waitUntil(15_000) { gate.entered.isCompleted }
                    assertFalse(gate.finished.isCompleted)
                    closeInbound()
                    waitFor(add)
                    compose.onNode(add).assertIsDisplayed().performClick()
                    val newName = "QA new draft " + phase.name
                    waitFor(nameField)
                    compose.waitUntil(10_000) { vm.inbound.value.allCats.isNotEmpty() }
                    compose.onNode(nameField).performScrollTo().assertIsDisplayed().performTextReplacement(newName)
                    // Wait for the real edit to reach both the ViewModel and rendered field
                    // before unblocking the old read; no polling after the old read resumes.
                    compose.waitUntil(10_000) {
                        vm.inbound.value.name == newName &&
                            runCatching { assertNewDraft(newName) }.isSuccess
                    }
                    assertNewDraft(newName)
                    assertTrue(gate.release.complete(Unit))
                    compose.waitUntil(12_000) { gate.resumed.isCompleted && gate.finished.isCompleted }
                    assertNewDraft(newName)
                    evidence("INBOUND_STALE_" + phase.name + "_DROPPED")
                    closeInbound()
                } finally {
                    gate.release.complete(Unit)
                    compose.runOnIdle { QaInboundOpenHold.pending = null }
                }
            }
            waitFor(recent)
            compose.onNode(recent).assertIsDisplayed().performClick()
            compose.waitUntil(10_000) { vm.inbound.value.existingItemId == oldId }
            assertEquals(oldName, vm.inbound.value.name)
            assertEquals("250 g", vm.inbound.value.spec)
            assertEquals(catId, vm.inbound.value.categoryId)
            assertEquals(barcode, vm.inbound.value.barcode)
            closeInbound()
        }
        assertEquals(1, itemCount())
        runBlocking {
            assertEquals(seededItem, db.itemDao().getById(oldId))
            assertEquals(seededRecords, db.recordDao().listAllForExport())
        }
        evidence("INBOUND_CURRENT_PRESET_AND_NO_STOCK_WRITE")
    }
}
