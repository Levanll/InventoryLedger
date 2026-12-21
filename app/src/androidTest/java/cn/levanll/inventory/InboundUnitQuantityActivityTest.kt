package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.ui.InboundUiState
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class InboundUnitQuantityActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun changingUnitsKeepsExactDraftQuantity() {
        val i = InstrumentationRegistry.getInstrumentation()
        val ctx = i.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && ctx.packageName == "cn.levanll.inventory" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(ctx)
        fun snapshot() = runBlocking(Dispatchers.IO) {
            listOf("item", "stock_record").associateWith { table ->
                db.openHelper.readableDatabase.query("SELECT * FROM $table ORDER BY id").use { c ->
                    buildList {
                        while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
                    }
                }
            }
        }
        val before = snapshot()
        check(before.values.all { it.isEmpty() })
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fab = hasContentDescription("入库") and hasClickAction()
            val decline = hasText("Don't allow") or hasText("不允许")
            fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
                compose.onAllNodes(m).fetchSemanticsNodes().size == 1
            }
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(fab).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) compose.onNode(decline).performClick()
            waitFor(fab)
            compose.onNode(fab).performClick()
            val exact = hasText("输入精确数量", substring = false) and hasClickAction()
            waitFor(exact)
            fun amount(text: String, unit: String) {
                compose.onNode(exact).performScrollTo().performClick()
                val field = hasSetTextAction() and hasText("数量（$unit）", substring = false)
                waitFor(field)
                compose.onNode(field).performTextReplacement(text)
                compose.onNode(hasText("应用", substring = false) and hasClickAction()).assertIsEnabled().performClick()
            }
            fun state(): InboundUiState {
                var result: InboundUiState? = null
                scenario.onActivity { result = ViewModelProvider(it)[MainViewModel::class.java].inbound.value }
                return requireNotNull(result)
            }
            fun assertDraft(unit: String, value: Double) {
                assertEquals(unit, state().unit)
                assertEquals(value, state().qty, 0.0)
                compose.onNodeWithText(if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString(),
                    substring = false).performScrollTo().assertIsDisplayed()
            }
            fun choose(unit: String) {
                val current = state().unit
                compose.onNode(hasText(current, substring = false) and hasClickAction()).performScrollTo().performClick()
                val choice = hasText(unit, substring = false) and hasClickAction() and hasAnyAncestor(isDialog())
                waitFor(choice)
                compose.onNode(choice).assertIsDisplayed().performClick()
            }
            amount("2.5", "件")
            assertDraft("件", 2.5)
            choose("克")
            assertDraft("克", 2.5)
            Log.i("InvUnitQtyQa", "UNIT_QTY_GRAMS_PRESERVE_2_5")
            choose("克")
            assertDraft("克", 2.5)
            compose.onNodeWithContentDescription("增加入库数量").performScrollTo().performClick()
            assertDraft("克", 12.5)
            compose.onNodeWithContentDescription("减少入库数量").performScrollTo().performClick()
            assertDraft("克", 2.5)
            amount("7", "克")
            choose("毫升")
            assertDraft("毫升", 7.0)
            choose("件")
            assertDraft("件", 7.0)
            Log.i("InvUnitQtyQa", "UNIT_QTY_RESELECT_STEP_AND_UNIT_ROUNDTRIP")
            compose.onNode(hasContentDescription("返回") and hasClickAction()).performClick()
            waitFor(fab)
        }
        assertEquals(before, snapshot())
        Log.i("InvUnitQtyQa", "UNIT_QTY_NO_ITEM_OR_RECORD_WRITES")
    }
}
