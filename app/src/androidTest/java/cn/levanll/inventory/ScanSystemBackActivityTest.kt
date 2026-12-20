package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.WindowInsets
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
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
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanSystemBackActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun systemBackReturnsToTheSameInboundDraft() {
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
        val draft = "QA system back draft"
        assertEquals(0, items())
        assertEquals(0, runBlocking { db.recordDao().listAllForExport().size })
        QaScanFallback.inject = true
        try {
            ActivityScenario.launch(MainActivity::class.java).use { sc ->
                lateinit var vm: MainViewModel
                lateinit var original: MainActivity
                sc.onActivity {
                    original = it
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
                compose.onNodeWithText("Continue without scanning").assertIsDisplayed()
                compose.waitUntil(10_000) {
                    var imeHidden = false
                    sc.onActivity { activity ->
                        imeHidden = activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
                    }
                    imeHidden
                }
                evidence("SCAN_SYSTEM_BACK_FROM_VISIBLE_OVERLAY")
                ParcelFileDescriptor.AutoCloseInputStream(
                    inst.uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK")
                ).use { it.readBytes() }
                waitFor(hasTestTag("qa_scan_draft_name"))
                assertEquals(Lifecycle.State.RESUMED, sc.state)
                sc.onActivity { assertSame(original, it) }
                val editable = name.performScrollTo().assertIsDisplayed().fetchSemanticsNode()
                    .config[SemanticsProperties.EditableText]
                assertEquals(draft, editable.text)
                assertEquals(before.name, vm.inbound.value.name)
                assertEquals(before.qty, vm.inbound.value.qty, 0.0)
                assertEquals(before.barcode, vm.inbound.value.barcode)
                assertEquals(before.existingItemId, vm.inbound.value.existingItemId)
                assertEquals(false, vm.inbound.value.showScanner)
                compose.onNodeWithText(QaScanFallback.ERROR).assertDoesNotExist()
                evidence("SCAN_SYSTEM_BACK_PRESERVES_ACTIVITY_AND_DRAFT")
            }
        } finally {
            QaScanFallback.inject = false
        }
        assertEquals(0, items())
        assertEquals(0, runBlocking { db.recordDao().listAllForExport().size })
        evidence("SCAN_SYSTEM_BACK_NO_STOCK_WRITE")
    }
}
