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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.StatsTab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatsTabsSemanticsActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun monthlyScopeExposesExactlyOneSelectedTab() {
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
        assertEquals(0, runBlocking { db.recordDao().listAllForExport().size })
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun txt(value: String) = hasText(value, substring = false)
        fun click(value: String) = txt(value) and hasClickAction()
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }

        val orig = I18n.lang
        try {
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
                val categories = runBlocking { db.categoryDao().listAll() }
                waitFor(click("Stats"))
                compose.onNode(click("Stats")).performClick()
                waitFor(click("Monthly stock"))
                val month = vm.statsState.value.month
                val overview = compose.onNodeWithTag("qa_stats_tab_overview")
                val role = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
                fun verify(stock: String, usage: String, expected: StatsTab) {
                    compose.waitUntil(10_000) {
                        val stats = vm.statsState.value
                        !stats.loading && stats.month == month && stats.tab == expected
                    }
                    waitFor(click(stock))
                    waitFor(click(usage))
                    val stockNode = compose.onNode(click(stock)).assertIsDisplayed().assert(role)
                    val usageNode = compose.onNode(click(usage)).assertIsDisplayed().assert(role)
                    if (expected == StatsTab.INVENTORY) {
                        stockNode.assertIsSelected()
                        usageNode.assertIsNotSelected()
                    } else {
                        stockNode.assertIsNotSelected()
                        usageNode.assertIsSelected()
                    }
                }
                verify("Monthly stock", "Monthly usage", StatsTab.INVENTORY)
                compose.onNode(click("Monthly usage")).performClick()
                verify("Monthly stock", "Monthly usage", StatsTab.CONSUMPTION)
                overview.performScrollToNode(txt("No stock removals for the selected month"))
                compose.onNode(txt("No stock removals for the selected month")).assertIsDisplayed()
                compose.onNode(click("Monthly usage")).performClick()
                verify("Monthly stock", "Monthly usage", StatsTab.CONSUMPTION)
                evidence("STATS_TAB_ROLE_SELECTION_EN")
                scene.onActivity { I18n.set(Lang.ZH) }
                verify("月度库存量", "月度消耗", StatsTab.CONSUMPTION)
                compose.onNode(click("月度库存量")).performClick()
                verify("月度库存量", "月度消耗", StatsTab.INVENTORY)
                overview.performScrollToNode(txt("所选月份暂无库存变动"))
                compose.onNode(txt("所选月份暂无库存变动")).assertIsDisplayed()
                assertEquals(categories, runBlocking { db.categoryDao().listAll() })
                evidence("STATS_TAB_ROLE_SELECTION_ZH")
            }
        } finally {
            inst.runOnMainSync { I18n.set(orig) }
        }
        assertEquals(0, itemCount())
        assertEquals(0, runBlocking { db.recordDao().listAllForExport().size })
        evidence("STATS_TAB_NO_DATA_CHANGE")
    }
}
