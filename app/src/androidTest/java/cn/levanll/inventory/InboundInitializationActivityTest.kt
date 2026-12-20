package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.QaInboundInitialize
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InboundInitializationActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun slowAndUnavailablePresetsNeverOpenAnEditableBlankAppendForm() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            ctx.packageName == "cn.levanll.inventory" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(ctx)
        fun itemCount() = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(0, itemCount())
        val id = runBlocking {
            assertTrue(db.recordDao().listAllForExport().isEmpty())
            val now = System.currentTimeMillis()
            val i = db.itemDao().insert(ItemEntity(
                name = "QA seeded", spec = "250 g", barcode = "QA-PRESET-ONLY",
                quantity = 1.0, createdAt = now, updatedAt = now,
            ))
            db.recordDao().insert(StockRecordEntity(
                itemId = i, type = "IN", delta = 1.0, beforeQty = 0.0, afterQty = 1.0, createdAt = now,
            ))
            i
        }
        val before = runBlocking { db.itemDao().getById(id) to db.recordDao().listByItem(id, 10) }
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun text(v: String) = hasText(v, substring = false)
        fun click(v: String) = text(v) and hasClickAction()
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        val dialog = isDialog()
        val loading = text("Loading stock entry…") and hasAnyAncestor(dialog)
        val modalBack = click("Back") and hasAnyAncestor(dialog)
        val name = hasTestTag("qa_inbound_ready_name") and hasSetTextAction()
        val recent = click("QA seeded (250 g)")
        val add = hasContentDescription("Add Stock", substring = false) and hasClickAction()
        fun waitNoDialog() = compose.waitUntil(10_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
        fun assertFormBlocked() {
            compose.onNode(name).assertDoesNotExist()
            compose.onNode(click("Scan to add")).assertDoesNotExist()
            compose.onNode(click("Save")).assertDoesNotExist()
            compose.onNode(modalBack).assertIsDisplayed().assertIsEnabled()
        }
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            lateinit var vm: MainViewModel
            scene.onActivity {
                I18n.set(Lang.EN)
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            waitFor(text("Allow update checks?") and hasAnyAncestor(dialog))
            compose.onNode(click("Don't allow") and hasAnyAncestor(dialog)).performClick()
            waitNoDialog()
            fun openHeld(outcome: QaInboundInitialize.Outcome): QaInboundInitialize.Gate {
                waitFor(recent)
                val gate = QaInboundInitialize.Gate(id, outcome)
                compose.runOnIdle { QaInboundInitialize.pending = gate }
                compose.onNode(recent).assertIsDisplayed().performClick()
                compose.waitUntil(15_000) { gate.entered.isCompleted }
                waitFor(loading)
                compose.onNode(loading).assertIsDisplayed()
                assertFormBlocked()
                assertTrue(vm.inbound.value.initializing)
                assertFalse(gate.finished.isCompleted)
                return gate
            }
            fun release(gate: QaInboundInitialize.Gate) {
                assertTrue(gate.release.complete(Unit))
                compose.waitUntil(12_000) { gate.resumed.isCompleted && gate.finished.isCompleted }
            }
            fun closeReady() {
                val back = hasContentDescription("Back", substring = false) and hasClickAction()
                waitFor(back)
                compose.onNode(back).assertIsDisplayed().performClick()
                compose.waitUntil(10_000) { compose.onAllNodes(name).fetchSemanticsNodes().isEmpty() }
            }
            val slow = openHeld(QaInboundInitialize.Outcome.READY)
            release(slow)
            waitNoDialog()
            waitFor(name)
            val field = compose.onNode(name).performScrollTo().assertIsDisplayed()
            assertEquals("QA seeded", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals(id, vm.inbound.value.existingItemId)
            assertEquals("QA-PRESET-ONLY", vm.inbound.value.barcode)
            assertEquals("250 g", vm.inbound.value.spec)
            val plus = hasContentDescription("Increase inbound quantity", substring = false) and hasClickAction()
            compose.onNode(plus).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            compose.waitUntil(10_000) { vm.inbound.value.qty == 2.0 }
            assertEquals(id, vm.inbound.value.existingItemId)
            closeReady()
            evidence("INBOUND_INITIALIZATION_BLOCKS_UNTIL_PRESET_READY")

            for ((outcome, message) in listOf(
                QaInboundInitialize.Outcome.MISSING to "This item is no longer available. Go back and select it again.",
                QaInboundInitialize.Outcome.FAIL to "Could not open stock entry. Go back and try again.",
            )) {
                val gate = openHeld(outcome)
                release(gate)
                val error = text(message) and hasAnyAncestor(dialog)
                waitFor(error)
                compose.onNode(error).assertIsDisplayed()
                assertFormBlocked()
                assertFalse(vm.inbound.value.initializing)
                compose.onNode(modalBack).performClick()
                waitNoDialog()
            }
            evidence("INBOUND_INITIALIZATION_MISSING_AND_ERROR_STAY_CLOSED")

            val stale = openHeld(QaInboundInitialize.Outcome.FAIL)
            compose.onNode(modalBack).performClick()
            waitNoDialog()
            waitFor(add)
            compose.onNode(add).assertIsDisplayed().performClick()
            waitFor(name)
            waitNoDialog()
            val fresh = "QA new form still editable"
            val freshField = compose.onNode(name).performScrollTo().assertIsDisplayed()
            freshField.performTextReplacement(fresh)
            compose.waitUntil(10_000) { vm.inbound.value.name == fresh }
            release(stale)
            assertEquals(fresh, freshField.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals(fresh, vm.inbound.value.name)
            assertNull(vm.inbound.value.openError)
            assertNull(vm.inbound.value.existingItemId)
            closeReady()
        }
        assertEquals(1, itemCount())
        assertEquals(before, runBlocking { db.itemDao().getById(id) to db.recordDao().listByItem(id, 10) })
        evidence("INBOUND_INITIALIZATION_STALE_ERROR_AND_NO_STOCK_WRITE")
    }
}
