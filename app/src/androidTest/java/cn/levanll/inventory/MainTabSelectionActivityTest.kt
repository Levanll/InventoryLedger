package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MainTabSelectionActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun rootTabsExposeSelectionAndNavigateInBothLanguages() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val ctx = ins.targetContext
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
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        fun bottom(label: String) = hasText(label, substring = false) and hasClickAction() and tab
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        fun marker(s: String) = Log.i("InvMainTabQa", s)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val deny = (hasText("不允许", substring = false) or hasText("Don't allow", substring = false)) and hasClickAction()
            waitFor(deny)
            compose.onNode(deny).assertIsDisplayed().performClick()
            val zhFab = hasContentDescription("入库") and hasClickAction()
            waitFor(zhFab)
            fun exercise(inv: String, stats: String, monthly: String, fabLabel: String) {
                val a = bottom(inv)
                val b = bottom(stats)
                val fab = hasContentDescription(fabLabel) and hasClickAction()
                val monthlyTab = hasText(monthly, substring = false) and tab and hasClickAction()
                fun pair(statsSelected: Boolean) {
                    waitFor(a)
                    waitFor(b)
                    compose.onAllNodes(a or b).assertCountEquals(2)
                    compose.onAllNodes((a or b) and selected).assertCountEquals(1)
                    compose.onNode(a).assertIsDisplayed().assert(
                        SemanticsMatcher.expectValue(SemanticsProperties.Selected, !statsSelected))
                    compose.onNode(b).assertIsDisplayed().assert(
                        SemanticsMatcher.expectValue(SemanticsProperties.Selected, statsSelected))
                }
                pair(false)
                compose.onNode(fab).assertIsDisplayed()
                compose.onNode(b).performTouchInput { click() }
                waitFor(monthlyTab)
                pair(true)
                compose.onNode(monthlyTab).assertIsDisplayed()
                compose.onNode(b).performTouchInput { click() }
                pair(true)
                compose.onNode(monthlyTab).assertIsDisplayed()
                compose.onNode(a).performTouchInput { click() }
                waitFor(fab)
                pair(false)
                compose.onNode(fab).assertIsDisplayed()
            }
            try {
                check(I18n.lang == Lang.ZH)
                exercise("库存", "统计", "月度库存量", "入库")
                marker("MAIN_TAB_ZH_SELECTED_NAV_PASS")
                scenario.onActivity { I18n.set(Lang.EN) }
                exercise("Inventory", "Stats", "Monthly stock", "Add Stock")
                marker("MAIN_TAB_EN_SELECTED_NAV_PASS")
            } finally {
                scenario.onActivity { I18n.set(Lang.ZH) }
            }
        }
        assertEquals(before, snapshot())
        marker("MAIN_TAB_NO_WRITES_PASS")
    }
}
