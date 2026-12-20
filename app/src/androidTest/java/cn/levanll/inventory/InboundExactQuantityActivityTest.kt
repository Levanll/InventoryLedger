package cn.levanll.inventory

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.InboundExactQuantityQa
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class InboundExactQuantityActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun exactAmountsApplyOnlyToDraftWithKeyboardAndCancel() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val target = instrument.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            target.packageName == "cn.levanll.inventory" &&
            (target.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(target)
        val names = listOf("QA Gram", "QA Liquid", "QA Pieces")
        val units = listOf("克", "毫升", "件")
        val ids = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            val stock = InventoryService(db)
            names.zip(units).map { (name, unit) ->
                stock.inbound(InboundInput(name = name, spec = "S", unit = unit,
                    qty = 2.0, categoryId = null)).itemId
            }
        }
        fun snapshot() = runBlocking(Dispatchers.IO) {
            val sql = db.openHelper.readableDatabase
            listOf("item", "stock_record").associateWith { table ->
                sql.query("SELECT * FROM $table ORDER BY id").use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add((0 until cursor.columnCount).map {
                            if (cursor.isNull(it)) null else cursor.getString(it)
                        })
                    }
                }
            }
        }
        val before = snapshot()
        fun marker(value: String) { Log.i("InvExactQa", value) }
        val fieldMatcher = hasTestTag("qa.inbound.exact.quantity")
        val field = compose.onNode(fieldMatcher)
        val apply = compose.onNode(hasText("Apply") and hasClickAction())
        val cancel = compose.onNode(hasText("Cancel") and hasClickAction())
        val entry = compose.onNode(hasText("Enter exact quantity") and hasClickAction())
        val back = compose.onNode(hasContentDescription("Back") and hasClickAction())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                I18n.set(Lang.EN)
                check(it.resources.configuration.screenWidthDp in 315..325)
            }
            val declines = hasText("Don't allow") or hasText("不允许")
            val allChips = hasTestTag("qa.recent.stock.chip")
            compose.waitUntil(15_000) {
                compose.onAllNodes(declines).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(allChips).fetchSemanticsNodes().size == 3
            }
            if (compose.onAllNodes(declines).fetchSemanticsNodes().size == 1) {
                compose.onNode(declines).performClick()
            }
            fun qty() = run {
                var value = Double.NaN
                scenario.onActivity {
                    value = ViewModelProvider(it)[MainViewModel::class.java].inbound.value.qty
                }
                value
            }
            fun open(index: Int) {
                val chip = allChips and hasText("${names[index]} (S)") and hasClickAction()
                compose.waitUntil(15_000) { compose.onAllNodes(chip).fetchSemanticsNodes().size == 1 }
                compose.onNode(chip).performScrollTo().assertIsDisplayed().performClick()
                compose.waitUntil(15_000) {
                    var ready = false
                    scenario.onActivity {
                        val s = ViewModelProvider(it)[MainViewModel::class.java].inbound.value
                        ready = s.existingItemId == ids[index] && s.unit == units[index] && !s.initializing
                    }
                    ready
                }
                assertEquals(1.0, qty(), 0.0)
            }
            fun openDialog(label: String, initial: String) {
                entry.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                field.assertIsDisplayed().assertIsEnabled()
                field.assertTextContains(label, substring = false)
                assertEquals(initial, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            }
            val automation = instrument.uiAutomation
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            data class WindowState(
                val attached: Boolean, val focused: Boolean, val active: Boolean,
                val dialogVisible: Boolean, val dialogBottom: Int,
                val activityVisible: Boolean, val activityBottom: Int
            )
            data class KeyboardState(val window: WindowState, val imeWindow: Boolean) {
                val positiveInsets get() = (window.dialogVisible && window.dialogBottom > 0) ||
                    (window.activityVisible && window.activityBottom > 0)
                val naturalImeShown get() = window.attached && window.focused &&
                    (positiveInsets || (imeWindow && window.active))
                val allSurfacesHidden get() = !positiveInsets && !imeWindow
            }
            fun keyboardState(): KeyboardState {
                var state = WindowState(false, false, false, false, 0, false, 0)
                val viewport = Rect()
                scenario.onActivity { activity ->
                    viewport.set(activity.windowManager.currentWindowMetrics.bounds)
                    val view = InboundExactQuantityQa.dialogView
                    val ime = WindowInsetsCompat.Type.ime()
                    val dialogInsets = view?.let(ViewCompat::getRootWindowInsets)
                    val activityInsets = ViewCompat.getRootWindowInsets(activity.window.decorView)
                    val manager = view?.context?.getSystemService(InputMethodManager::class.java)
                    state = WindowState(
                        view?.isAttachedToWindow == true, view?.hasWindowFocus() == true,
                        view != null && manager?.isActive(view) == true,
                        dialogInsets?.isVisible(ime) == true, dialogInsets?.getInsets(ime)?.bottom ?: 0,
                        activityInsets?.isVisible(ime) == true, activityInsets?.getInsets(ime)?.bottom ?: 0
                    )
                }
                // An interactive platform IME window with a nonempty screen rectangle is
                // independent of an AlertDialog's insets dispatch and never requests the IME.
                val imeWindow = automation.windows.any {
                    if (it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) false else {
                        val frame = Rect()
                        it.getBoundsInScreen(frame)
                        !frame.isEmpty && Rect.intersects(frame, viewport)
                    }
                }
                return KeyboardState(state, imeWindow)
            }
            fun keyboardVisible(): Boolean = keyboardState().naturalImeShown

            fun assertDialogClosed() {
                compose.waitUntil(8_000) { compose.onAllNodes(fieldMatcher).fetchSemanticsNodes().isEmpty() }
            }
            fun assertDraft(value: Double, shown: String) {
                assertEquals(value, qty(), 0.0)
                compose.onNodeWithText(shown, substring = false).assertIsDisplayed()
            }

            open(0)
            openDialog("Quantity (g)", "1")
            field.performTouchInput { click() }.assertIsFocused()
            try {
                compose.waitUntil(12_000) { keyboardVisible() }
            } finally {
                Log.i("InvExactIme", "initial editor " + keyboardState())
            }
            field.assertIsFocused()
            marker("EXACT_QUANTITY_LABELED_DECIMAL_FIELD_IME")
            field.performTextReplacement("125")
            apply.assertIsEnabled().performClick()
            assertDialogClosed()
            assertDraft(125.0, "125")
            compose.onNodeWithContentDescription("Increase inbound quantity").performScrollTo().performClick()
            assertDraft(135.0, "135")
            compose.onNodeWithContentDescription("Decrease inbound quantity").performScrollTo().performClick()
            assertDraft(125.0, "125")
            marker("EXACT_QUANTITY_125G_APPLIED_EXISTING_STEP_RETAINED")

            openDialog("Quantity (g)", "125")
            field.performTextReplacement("1,250")
            apply.assertIsNotEnabled()
            assertEquals(125.0, qty(), 0.0)
            field.performTextReplacement("126")
            cancel.assertIsDisplayed().performClick()
            assertDialogClosed()
            assertDraft(125.0, "125")
            openDialog("Quantity (g)", "125")
            field.performTouchInput { click() }.assertIsFocused()
            field.performTextReplacement("127")
            assertEquals("127", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            var backDialogView: android.view.View? = null
            scenario.onActivity { backDialogView = InboundExactQuantityQa.dialogView }
            val sameView = requireNotNull(backDialogView)
            fun assertSameDialog() {
                scenario.onActivity {
                    check(InboundExactQuantityQa.dialogView === sameView &&
                        sameView.isAttachedToWindow && sameView.hasWindowFocus())
                }
                field.assertIsDisplayed().assertIsFocused()
                assertEquals("127", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            }
            try {
                compose.waitUntil(12_000) { keyboardVisible() }
            } finally {
                Log.i("InvExactIme", "before BACK #1 " + keyboardState())
            }
            assertSameDialog()
            Log.i("InvExactIme", "dispatch BACK #1 to focused dialog with natural IME")
            instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            var firstHiddenAt: Long? = null
            try {
                compose.waitUntil(8_000) {
                    val observed = keyboardState()
                    val settled = observed.window.attached && observed.window.focused &&
                        observed.allSurfacesHidden
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (!settled) firstHiddenAt = null else if (firstHiddenAt == null) firstHiddenAt = now
                    settled && now - requireNotNull(firstHiddenAt) >= 250L
                }
            } finally {
                Log.i("InvExactIme", "after BACK #1 " + keyboardState())
            }
            assertSameDialog()
            assertEquals(125.0, qty(), 0.0)
            Log.i("InvExactIme", "dispatch BACK #2 to same focused dialog with IME hidden")
            instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            try {
                assertDialogClosed()
                compose.waitUntil(8_000) {
                    var detached = false
                    scenario.onActivity { detached = !sameView.isAttachedToWindow }
                    detached
                }
            } finally {
                Log.i("InvExactIme", "after BACK #2 " + keyboardState())
            }
            assertDraft(125.0, "125")
            marker("EXACT_QUANTITY_INVALID_CANCEL_AND_BACK_PRESERVE_DRAFT")
            back.assertIsDisplayed().performClick()

            open(1)
            openDialog("Quantity (ml)", "1")
            field.performTextReplacement("255")
            apply.assertIsEnabled().performClick()
            assertDialogClosed()
            assertDraft(255.0, "255")
            openDialog("Quantity (ml)", "255")
            field.performTextReplacement("255,50")
            apply.assertIsEnabled().performClick()
            assertDialogClosed()
            assertDraft(255.5, "255.5")
            back.assertIsDisplayed().performClick()
            open(2)
            openDialog("Quantity (pcs)", "1")
            field.performTextReplacement("12")
            apply.assertIsEnabled().performClick()
            assertDialogClosed()
            assertDraft(12.0, "12")
            marker("EXACT_QUANTITY_ML_COMMA_AND_PIECES_APPLIED")
            back.assertIsDisplayed().performClick()
        }
        assertEquals(before, snapshot())
        Log.i("InvExactQa", "EXACT_QUANTITY_NO_SAVE_NO_BUSINESS_WRITES")
    }
}
