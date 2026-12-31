package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.StatsScreen
import cn.levanll.inventory.ui.StatsTab
import cn.levanll.inventory.ui.theme.InventoryTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

/** Actual StatsScreen in bounded test-owned Compose content; synthetic fresh debug only. */
class StatsResponsiveActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private data class Profile(val width: Int, val height: Int, val fonts: Float)
    private val profiles = listOf(
        Profile(400, 800, 1f), Profile(600, 800, 1f),
        Profile(320, 640, 2f), Profile(240, 400, 2f), Profile(600, 320, 2f)
    )
    private val viewportTag = "qa.stats.viewport"
    private fun role(value: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, value)
    private fun button(label: String) = compose.onNode(hasText(label) and role(Role.Button))
    private fun icon(label: String) = compose.onNode(hasContentDescription(label) and role(Role.Button))
    private fun tab(label: String) = compose.onNode(hasText(label) and role(Role.Tab))
    private fun localized(zh: String, en: String) = if (I18n.lang == Lang.ZH) zh else en

    @OptIn(ExperimentalTestApi::class)
    @Test fun responsiveStatsGeometryAndRealCallbacks() {
        val inst = InstrumentationRegistry.getInstrumentation()
        // Custom status 2 is progress, never the runner's test-start (1)
        // or success (0) result. Only finite fixed/profile labels are sent.
        fun stage(label: String) {
            inst.sendStatus(2, Bundle().apply { putString("qa_stats_stage", label) })
        }
        try {
        stage("TEST_ENTRY")
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            !context.getDatabasePath("inventory.db").exists())
        stage("DEVICE_ADMITTED")
        val current = YearMonth.now()
        val at = current.startMillis() + 1000
        val db = AppDatabase.get(context)
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
                repeat(18) { i ->
                    val id = db.itemDao().insert(ItemEntity(
                        name = "QA" + (i + 1).toString().padStart(2, '0'),
                        unit = "件", quantity = 3.0, createdAt = at, updatedAt = at + 1
                    ))
                    db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN,
                        delta = 5.0, beforeQty = 0.0, afterQty = 5.0, reason = "MANUAL", createdAt = at))
                    db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.OUT,
                        delta = -2.0, beforeQty = 5.0, afterQty = 3.0, reason = "MANUAL", createdAt = at + 1))
                }
            }
        }

        stage("FIXTURE_COMMITTED")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            stage("ACTIVITY_LAUNCHED")
            lateinit var vm: MainViewModel
            val profile = mutableStateOf(profiles.first())
            scenario.onActivity { activity ->
                vm = ViewModelProvider(activity)[MainViewModel::class.java]
                // Test-owned content: actual StatsScreen and exact activity/VM.
                // These are component viewport/font constraints, not device-window assertions.
                activity.setContent {
                    InventoryTheme {
                        val p = profile.value
                        val density = LocalDensity.current.density
                        CompositionLocalProvider(LocalDensity provides Density(density, p.fonts)) {
                            Box(Modifier.fillMaxSize()) {
                                Box(Modifier.size(p.width.dp, p.height.dp).testTag(viewportTag)) {
                                    key(p) { StatsScreen(vm, updateActivity = activity) }
                                }
                            }
                        }
                    }
                }
            }

            stage("COMPOSE_ATTACHED")
            fun waitRows(month: YearMonth, selectedTab: StatsTab, count: Int) {
                compose.waitUntil(15_000) {
                    val s = vm.statsState.value
                    !s.loading && !s.overviewLoadFailed && s.month == month &&
                        s.tab == selectedTab && s.rows.size == count
                }
            }
            waitRows(current, StatsTab.INVENTORY, 18)
            stage("INITIAL_ROWS_READY")
            fun textNoOverflow(label: String) {
                val result = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
                check(result.size == 1 && !result.single().hasVisualOverflow)
            }
            fun box(node: SemanticsNodeInteraction): Rect =
                node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            fun intersects(a: Rect, b: Rect): Boolean =
                a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
            fun fits(inner: Rect, outer: Rect): Boolean =
                inner.left >= outer.left - 1f && inner.top >= outer.top - 1f &&
                    inner.right <= outer.right + 1f && inner.bottom <= outer.bottom + 1f
            fun listReachable() {
                val target = vm.statsState.value.rows.last().itemName
                val scroll = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag(viewportTag)))
                check(box(scroll).height > 0f)
                check(compose.onAllNodesWithText(target).fetchSemanticsNodes().none { it.boundsInRoot.height > 0f })
                scroll.performScrollToNode(hasText(target))
                compose.onNodeWithText(target).assertIsDisplayed()
                scroll.performScrollToIndex(0)
            }

            profiles.forEachIndexed { index, p ->
                stage("P${index + 1}_VIEWPORT_ENTRY")
                compose.runOnIdle { I18n.set(Lang.ZH); profile.value = p }
                compose.waitForIdle()
                val viewport = box(compose.onNodeWithTag(viewportTag))
                val density = context.resources.displayMetrics.density
                check(abs(viewport.width - p.width * density) <= 1f &&
                    abs(viewport.height - p.height * density) <= 1f)
                stage("P${index + 1}_VIEWPORT_OK")
                listOf(Lang.ZH, Lang.EN).forEach { lang ->
                    val prefix = "P${index + 1}_${lang.name}"
                    stage(prefix + "_ENTRY")
                    check(I18n.lang == lang)
                    val language = localized("EN", "中文")
                    val category = localized("分类管理", "Category management")
                    val settings = localized("设置", "Settings")
                    val prev = localized("上月", "Previous month")
                    val next = localized("下月", "Next month")
                    val stock = localized("月度库存量", "Monthly stock")
                    val outbound = localized("月度出库", "Monthly outbound")
                    textNoOverflow(localized("统计", "Stats"))
                    textNoOverflow(language)
                    textNoOverflow(category)
                    textNoOverflow(stock)
                    textNoOverflow(outbound)
                    val month = current.label()
                    textNoOverflow(month)
                    val controls = listOf(button(language), button(category), icon(settings),
                        icon(prev), button(month), icon(next), tab(stock), tab(outbound))
                    val bounds = controls.map { box(it) }
                    bounds.forEach { b ->
                        check(fits(b, viewport) && b.width >= 48f * density - 1f && b.height >= 48f * density - 1f)
                    }
                    bounds.forEachIndexed { i, a -> bounds.drop(i + 1).forEach { b -> check(!intersects(a, b)) } }
                    icon(next).assertIsNotEnabled()
                    stage(prefix + "_GEOMETRY")
                    waitRows(current, StatsTab.INVENTORY, 18)
                    listReachable()
                    stage(prefix + "_STOCK_LIST")
                    tab(outbound).performClick()
                    waitRows(current, StatsTab.CONSUMPTION, 18)
                    listReachable()
                    stage(prefix + "_OUTBOUND_LIST")
                    tab(stock).performClick()
                    waitRows(current, StatsTab.INVENTORY, 18)

                    icon(prev).performClick()
                    waitRows(current.prev(), StatsTab.INVENTORY, 0)
                    icon(next).assertIsEnabled().performClick()
                    waitRows(current, StatsTab.INVENTORY, 18)
                    button(month).performClick()
                    compose.onNodeWithText(localized("选择月份", "Select month")).assertIsDisplayed()
                    compose.onNode(hasText(month) and hasAnyAncestor(isDialog())).performClick()
                    waitRows(current, StatsTab.INVENTORY, 18)
                    icon(next).assertIsNotEnabled()
                    stage(prefix + "_MONTH_NAV")

                    // Exercise destination ownership on representative normal geometry.
                    // Geometry of those different screens is outside this Stats-only test.
                    if (index == 0) {
                        button(category).performClick()
                        compose.onNodeWithText(localized("＋ 一级", "+ Level 1")).assertIsDisplayed()
                        compose.onNodeWithText("‹").performClick()
                        icon(settings).performClick()
                        compose.onNodeWithContentDescription(localized("返回", "Back")).assertIsDisplayed().performClick()
                        button(category).assertIsDisplayed()
                        stage(prefix + "_ROUTES")
                    }
                    button(language).performClick()
                    compose.waitUntil(5_000) { I18n.lang != lang }
                    stage(prefix + "_LANGUAGE_SWITCH")
                }
            }
            stage("MATRIX_COMPLETE")
        }
        stage("TEST_COMPLETE")
        } catch (failure: Throwable) {
            val category = when {
                failure.javaClass.name == "androidx.compose.ui.test.ComposeTimeoutException" -> "COMPOSE_TIMEOUT"
                failure is AssertionError -> "ASSERTION"
                failure is IllegalStateException -> "CHECK_OR_STATE"
                failure is IllegalArgumentException -> "ARGUMENT"
                failure is SecurityException -> "SECURITY"
                failure is java.util.concurrent.TimeoutException -> "TIMEOUT"
                else -> "OTHER"
            }
            // Never swallow or replace the original failure with a receipt.
            runCatching {
                inst.sendStatus(2, Bundle().apply { putString("qa_stats_failure", category) })
            }
            throw failure
        }
    }
}
