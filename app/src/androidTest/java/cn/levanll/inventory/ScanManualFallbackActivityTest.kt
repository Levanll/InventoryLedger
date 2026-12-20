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
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.QaScanFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanManualFallbackActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun continuesTheSameInboundDraftAfterSyntheticCameraFailure() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        fun items(): Int = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        fun clickable(text: String) = hasText(text, substring = false) and hasClickAction()
        val dialog = isDialog()
        fun dialogText(text: String) = hasText(text, substring = false) and hasAnyAncestor(dialog)
        val draft = "QA manual fallback draft"
        assertEquals(0, items())
        assertEquals(0, runBlocking { db.recordDao().listAllForExport().size })
        QaScanFallback.inject = true
        try {
            ActivityScenario.launch(MainActivity::class.java).use { sc ->
                lateinit var vm: MainViewModel
                sc.onActivity {
                    I18n.set(Lang.EN)
                    vm = ViewModelProvider(it)[MainViewModel::class.java]
                }
                waitFor(dialogText("Allow update checks?"))
                compose.onNode(dialogText("Don't allow") and hasClickAction()).performClick()
                compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
                waitFor(clickable("Add now"))
                compose.onNode(clickable("Add now")).performClick()
                waitFor(hasTestTag("qa_scan_draft_name"))
                compose.waitUntil(10_000) { vm.inbound.value.allCats.isNotEmpty() }
                val name = compose.onNodeWithTag("qa_scan_draft_name")
                name.performScrollTo().performTextReplacement(draft)
                val plus = compose.onNode(hasContentDescription("Increase inbound quantity", substring = false) and hasClickAction())
                plus.performScrollTo().performClick()
                compose.waitUntil(10_000) { vm.inbound.value.name == draft && vm.inbound.value.qty == 2.0 }
                val before = vm.inbound.value
                compose.onNode(clickable("Scan to add")).performScrollTo().performClick()
                waitFor(hasText(QaScanFallback.ERROR, substring = false))
                compose.onNodeWithText(QaScanFallback.ERROR).assertIsDisplayed()
                compose.onNodeWithTag("qa_scan_frame", useUnmergedTree = true).assertDoesNotExist()
                compose.onNodeWithText("Place the barcode in the frame, 10-20cm away").assertDoesNotExist()
                compose.onNodeWithText("Grant again").assertDoesNotExist()
                evidence("SCAN_STARTUP_ERROR_NO_SCANNING_HINT")
                compose.onNode(clickable("Continue without scanning")).assertIsDisplayed().performClick()
                waitFor(hasTestTag("qa_scan_draft_name"))
                name.performScrollTo().assertIsDisplayed().assert(
                    SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(draft))
                )
                assertEquals(before.name, vm.inbound.value.name)
                assertEquals(before.qty, vm.inbound.value.qty, 0.0)
                assertEquals(before.barcode, vm.inbound.value.barcode)
                assertEquals(false, vm.inbound.value.showScanner)
                compose.onNodeWithText(QaScanFallback.ERROR).assertDoesNotExist()
                evidence("SCAN_FALLBACK_PRESERVES_INBOUND_DRAFT")
            }
        } finally {
            QaScanFallback.inject = false
        }
        assertEquals(0, items())
        assertEquals(0, runBlocking { db.recordDao().listAllForExport().size })
        evidence("SCAN_FALLBACK_NO_STOCK_WRITE")
    }
}
