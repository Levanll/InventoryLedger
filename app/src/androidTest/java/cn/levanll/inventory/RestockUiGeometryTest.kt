package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.LaunchExpiryDecision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** QA-only independent restock geometry and global result, fresh synthetic DB. */
@OptIn(ExperimentalTestApi::class)
class RestockUiGeometryTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun exactConfiguration(config: Configuration, mode: String): Boolean =
        config.orientation == Configuration.ORIENTATION_PORTRAIT &&
            config.fontScale.toRawBits() == (if (mode == "compact") 2f else 1f).toRawBits() &&
            config.densityDpi == 320 &&
            ((mode == "normal" && config.screenWidthDp == 400) ||
                (mode == "stacked" && config.screenWidthDp == 240) ||
                (mode == "compact" && config.screenWidthDp == 320))

    private fun visibleBounds(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f): Rect {
        node.assertIsDisplayed()
        val clipped = node.getBoundsInRoot()
        val whole = node.getUnclippedBoundsInRoot()
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val cw = clipped.right.value - clipped.left.value
        val ch = clipped.bottom.value - clipped.top.value
        val ww = whole.right.value - whole.left.value
        val wh = whole.bottom.value - whole.top.value
        assertTrue("$label invalid dp bounds",
            listOf(clipped.left.value, clipped.top.value, clipped.right.value, clipped.bottom.value,
                whole.left.value, whole.top.value, whole.right.value, whole.bottom.value,
                cw, ch, ww, wh, bounds.left, bounds.top, bounds.right, bounds.bottom).all { it.isFinite() } &&
                cw > 0f && ch > 0f && ww > 0f && wh > 0f && bounds.width > 0f && bounds.height > 0f)
        assertTrue("$label clipped width", abs(cw - ww) <= 1f)
        assertTrue("$label clipped height", abs(ch - wh) <= 1f)
        assertTrue("$label clipped left", abs(clipped.left.value - whole.left.value) <= 1f)
        assertTrue("$label clipped top", abs(clipped.top.value - whole.top.value) <= 1f)
        assertTrue("$label clipped right", abs(clipped.right.value - whole.right.value) <= 1f)
        assertTrue("$label clipped bottom", abs(clipped.bottom.value - whole.bottom.value) <= 1f)
        assertTrue("$label undersized", cw >= minDp && ch >= minDp)
        return bounds
    }

    private fun fullText(node: SemanticsNodeInteraction, label: String, expected: String) {
        node.assertTextEquals(expected)
        visibleBounds(node, label)
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            assertTrue("$label text layout unavailable", action(layouts))
        }
        assertEquals("$label one actual layout", 1, layouts.size)
        val layout = layouts.single()
        assertEquals("$label actual laid-out text", expected, layout.layoutInput.text.text)
        assertFalse("$label horizontal text overflow", layout.didOverflowWidth)
        assertFalse("$label vertical text overflow", layout.didOverflowHeight)
        assertFalse("$label text overflow", layout.hasVisualOverflow)
        assertTrue("$label no line layout", layout.lineCount > 0)
        assertFalse("$label text ellipsized", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
    }

    private fun disjoint(a: Rect, b: Rect, label: String) {
        assertTrue("$label overlaps", a.right <= b.left || b.right <= a.left ||
            a.bottom <= b.top || b.bottom <= a.top)
    }

    private fun inside(a: Rect, b: Rect, label: String, tolerancePx: Float) {
        assertTrue("$label outside left", a.left >= b.left - tolerancePx)
        assertTrue("$label outside top", a.top >= b.top - tolerancePx)
        assertTrue("$label outside right", a.right <= b.right + tolerancePx)
        assertTrue("$label outside bottom", a.bottom <= b.bottom + tolerancePx)
    }

    @Test fun restockGeometryAndValuesBothLanguages() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val ctx = inst.targetContext
        val mode = args.getString("responsiveGeometryMode") ?: error("Missing fixed mode")
        val virgin = ctx.getDatabasePath("inventory.db")
        val files = listOf(virgin, File(virgin.path + "-wal"), File(virgin.path + "-shm"), File(virgin.path + "-journal"))
        check(mode in setOf("normal", "stacked", "compact") &&
            args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            ctx.packageName == "cn.levanll.inventory.next" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            exactConfiguration(ctx.resources.configuration, mode) &&
            files.none { it.exists() }) { "Only approved fresh disposable API34 configuration" }

        val db = AppDatabase.get(ctx)
        val ids = runBlocking(Dispatchers.IO) {
            val cat = CategoryService(db).create(null, "QA Restock")
            val inv = InventoryService(db)
            fun input(name: String, qty: Double, threshold: Double) =
                InboundInput(name = name, spec = "fixture", unit = "件", qty = qty,
                    categoryId = cat, lowThreshold = threshold)
            val below = inv.inbound(input("QA Below", 1.25, 2.5)).itemId
            val equal = inv.inbound(input("QA Equal", 2.0, 2.0)).itemId
            val zero = inv.inbound(input("QA Zero", 1.0, 4.0)).itemId
            inv.adjustQuantity(zero, -1.0)
            inv.inbound(input("QA Above", 5.0, 2.0))
            inv.inbound(input("QA Disabled", 1.0, 0.0))
            val filler = (1..12).map { inv.inbound(input("QA Filler $it", 1.0, 999999.5)).itemId }
            listOf(below, equal, zero) + filler
        }
        val at = System.currentTimeMillis()
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-restock-ui", at) }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            var density = 0f
            scenario.onActivity {
                check(exactConfiguration(it.resources.configuration, mode))
                density = it.resources.displayMetrics.density
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                    inv.expiredDialogShown && inv.expiredOnLaunch.isEmpty() && vm.settings.value.consentLoaded && I18n.lang == Lang.ZH
            }
            val before = snapshot()
            val listMatcher = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
            fun unique(m: SemanticsMatcher) = compose.onNode(m).also { compose.onAllNodes(m).assertCountEquals(1) }
            fun touch(n: SemanticsNodeInteraction, label: String, min: Float = 0f) {
                visibleBounds(n.assertHasClickAction().assertIsEnabled(), label, min)
                n.performTouchInput { click(center) }
            }
            fun waitTag(tag: String) = compose.waitUntil(15_000) {
                compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
            }
            for (zh in listOf(true, false)) {
                if (!zh) {
                    touch(compose.onNodeWithText("EN"), "language toggle")
                    compose.waitUntil(10_000) { I18n.lang == Lang.EN }
                }
                scenario.onActivity { check(exactConfiguration(it.resources.configuration, mode)) }
                val restock = unique(hasTestTag("restock.open"))
                restock.assertTextEquals(if (zh) "补货清单" else "Restock")
                val add = unique(hasContentDescription(if (zh) "入库" else "Add Stock") and hasClickAction())
                val left = visibleBounds(restock, "restock footer", 48f)
                val right = visibleBounds(add, "add footer", 56f)
                disjoint(left, right, "restock/add")
                assertTrue("restock left of Add", left.right <= right.left)
                val addDp = add.getUnclippedBoundsInRoot()
                val rootDp = compose.onRoot().getUnclippedBoundsInRoot()
                assertTrue("Add width not 56dp", abs((addDp.right.value - addDp.left.value) - 56f) <= 1f)
                assertTrue("Add height not 56dp", abs((addDp.bottom.value - addDp.top.value) - 56f) <= 1f)
                assertTrue("Add end padding not 16dp", abs(rootDp.right.value - addDp.right.value - 16f) <= 1f)
                fullText(compose.onNode(hasText(if (zh) "补货清单" else "Restock") and hasAnyAncestor(hasTestTag("restock.open")), useUnmergedTree = true), "restock footer label", if (zh) "补货清单" else "Restock")
                val viewport = unique(listMatcher).fetchSemanticsNode().boundsInRoot
                assertTrue("list overlaps footer", viewport.bottom <= left.top && viewport.bottom <= right.top)

                touch(restock, "restock center", 48f)
                waitTag("restock.refresh")
                val close = unique(hasTestTag("restock.close"))
                val refresh = unique(hasTestTag("restock.refresh"))
                val list = unique(hasTestTag("restock.list"))
                list.performScrollToNode(hasTestTag("restock.ready"))
                unique(hasTestTag("restock.ready")).assertTextEquals(if (zh) "共 15 条商品记录" else "15 item records")
                val view = list.fetchSemanticsNode().boundsInRoot
                val cb = visibleBounds(close, "close", 48f)
                val rb = visibleBounds(refresh, "refresh", 48f)
                disjoint(cb, rb, "refresh/close")
                assertTrue("controls outside scroll", view.bottom <= rb.top && rb.bottom <= cb.top)
                fun text(tag: String, expected: String) {
                    list.performScrollToNode(hasTestTag(tag))
                    val node = unique(hasTestTag(tag))
                    fullText(node, tag, expected)
                }
                fullText(compose.onNode(hasText(if (zh) "刷新" else "Refresh") and hasAnyAncestor(hasTestTag("restock.refresh")), useUnmergedTree = true), "Refresh label", if (zh) "刷新" else "Refresh")
                fullText(compose.onNode(hasText(if (zh) "关闭" else "Close") and hasAnyAncestor(hasTestTag("restock.close")), useUnmergedTree = true), "Close label", if (zh) "关闭" else "Close")
                text("restock.scope", if (zh)
                    "账面库存的本地快照，不受当前搜索或分类筛选影响。只检查未删除且启用正数阈值的商品，包括保留的已用完商品。不是采购建议。"
                    else "Local snapshot of recorded stock, independent of search or category filters. It checks non-deleted items with a positive threshold, including retained depleted items. Not purchasing advice.")
                val unit = if (zh) "件" else "pcs"
                val below = ids[0]
                val equal = ids[1]
                val zero = ids[2]
                text("restock.quantity.$below", if (zh) "账面库存：1.25 $unit" else "Recorded stock: 1.25 $unit")
                text("restock.threshold.$below", if (zh) "库存阈值：2.5 $unit" else "Stock threshold: 2.5 $unit")
                text("restock.level.$below", if (zh) "低于阈值" else "Below threshold")
                text("restock.difference.$equal", if (zh) "与阈值差额：0 $unit" else "Shortfall to threshold: 0 $unit")
                text("restock.level.$equal", if (zh) "达到阈值" else "At threshold")
                text("restock.level.$zero", if (zh) "已用完" else "Depleted")
                text("restock.name.$below", "QA Below")
                text("restock.spec.$below", "fixture")
                text("restock.threshold.${ids.last()}", if (zh) "库存阈值：999999.5 $unit" else "Stock threshold: 999999.5 $unit")
                assertEquals(cb, visibleBounds(close, "close after scroll", 48f))
                assertEquals(rb, visibleBounds(refresh, "refresh after scroll", 48f))
                touch(refresh, "refresh center", 48f)
                waitTag("restock.refresh")
                list.performScrollToNode(hasTestTag("restock.ready"))
                unique(hasTestTag("restock.ready")).assertTextEquals(if (zh) "共 15 条商品记录" else "15 item records")
                touch(close, "close center", 48f)
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("restock.dialog").fetchSemanticsNodes().isEmpty() }
                assertArrayEquals("restock mutated synthetic data", before, snapshot())
                touch(add, "Add center", 56f)
                val back = hasContentDescription(if (zh) "返回" else "Back") and hasClickAction()
                compose.waitUntil(15_000) {
                    val draft = vm.inbound.value
                    !draft.initializing && draft.openError == null && draft.existingItemId == null &&
                        draft.name.isEmpty() && draft.barcode == null && !draft.showScanner && !draft.saving &&
                        compose.onAllNodes(back).fetchSemanticsNodes().size == 1
                }
                touch(unique(back), "cancel fresh inbound")
                compose.waitUntil(10_000) {
                    compose.onAllNodes(back).fetchSemanticsNodes().isEmpty() &&
                        compose.onAllNodesWithTag("restock.open").fetchSemanticsNodes().size == 1
                }
                assertArrayEquals("inbound cancel mutated synthetic data", before, snapshot())
            }
        }
    }
}
