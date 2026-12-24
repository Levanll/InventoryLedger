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
import cn.levanll.inventory.data.entity.ItemEntity
import androidx.room.withTransaction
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
class ExpiryReviewGeometryUiTest {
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

    private fun fullText(node: SemanticsNodeInteraction, label: String, expected: String, oneLine: Boolean = false) {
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
        if (oneLine) assertEquals("$label resolved measured row must use one actual text line", 1, layout.lineCount)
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

    @Test fun expiryReviewGeometryAndExplicitPreviewBothLanguages() {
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
        val at = System.currentTimeMillis()
        val day = 86_400_000L
        val head = "A".repeat(23) + "\uD83D\uDE00"
        val long = head + "b".repeat(4069)
        assertEquals(4096, long.toByteArray(Charsets.UTF_8).size)
        val ids = runBlocking(Dispatchers.IO) {
            val cat = CategoryService(db).create(null, "QA Geometry")
            db.withTransaction {
                suspend fun insert(name: String, spec: String, unit: String, days: Long): Long =
                    db.itemDao().insert(ItemEntity(name = name, spec = spec, unit = unit,
                        quantity = 1.25, categoryId = cat, expiryEnabled = true, shelfLifeDays = 20,
                        productionDate = at + days * day + day / 2 - 20 * day, createdAt = at, updatedAt = at))
                val large = insert(long, long, long, 2)
                val soon = insert("QA Soon", "line\ncontrol", "件", 6)
                val filter = db.itemDao().insert(ItemEntity(name = "QA Geometry Filter", quantity = 5.0,
                    categoryId = cat, createdAt = at, updatedAt = at))
                listOf(large, soon, filter)
            }
        }
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-expiry-geometry", at) }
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
            scenario.onActivity { vm.setKeyword("QA Geometry Filter") }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.items.map { it.id } == listOf(ids[2])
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
                val expiry = unique(hasTestTag("expiry.review.open"))
                val add = unique(hasContentDescription(if (zh) "入库" else "Add Stock") and hasClickAction())
                val r = visibleBounds(restock, "restock footer", 48f)
                val e = visibleBounds(expiry, "expiry footer", 48f)
                val a = visibleBounds(add, "add footer", 56f)
                disjoint(r, e, "restock/expiry")
                disjoint(r, a, "restock/add")
                disjoint(e, a, "expiry/add")
                assertTrue("both review entries left of Add", r.right <= a.left && e.right <= a.left)
                val measuredRow = mode == "compact" || mode == "normal"
                // Additive V4 evidence: resolved compact/normal need an actual
                // same-row pair, not just two visible targets in a taller footer.
                if (measuredRow) {
                    assertTrue("resolved measured controls must be side by side", r.right <= e.left)
                    assertTrue("resolved measured targets narrower than 64dp",
                        r.width + density >= 64f * density && e.width + density >= 64f * density)
                    val footerEnvelope = maxOf(r.bottom, e.bottom, a.bottom) - minOf(r.top, e.top, a.top)
                    assertTrue("resolved measured footer exceeds 64dp envelope", footerEnvelope <= 65f * density)
                } else {
                    assertTrue("narrow fallback must stack review controls", r.bottom <= e.top)
                }
                val addDp = add.getUnclippedBoundsInRoot()
                val rootDp = compose.onRoot().getUnclippedBoundsInRoot()
                assertTrue(abs((addDp.right.value - addDp.left.value) - 56f) <= 1f)
                assertTrue(abs((addDp.bottom.value - addDp.top.value) - 56f) <= 1f)
                assertTrue(abs(rootDp.right.value - addDp.right.value - 16f) <= 1f)
                val restockLabel = if (zh) "补货清单" else "Restock"
                val expiryLabel = if (zh) "临期" else "Expiry"
                fullText(compose.onNode(hasText(restockLabel) and hasAnyAncestor(hasTestTag("restock.open")), useUnmergedTree = true), "restock label", restockLabel, oneLine = measuredRow)
                fullText(compose.onNode(hasText(expiryLabel) and hasAnyAncestor(hasTestTag("expiry.review.open")), useUnmergedTree = true), "expiry label", expiryLabel, oneLine = measuredRow)
                val viewport = unique(listMatcher).fetchSemanticsNode().boundsInRoot
                assertTrue("list overlaps footer", viewport.bottom <= r.top && viewport.bottom <= e.top && viewport.bottom <= a.top)
                assertTrue("usable list viewport", viewport.height >= 48f * density)
                compose.onNodeWithTag("physical-count.entry.${ids[2]}").assertIsDisplayed()
                touch(expiry, "Expiry center", 48f)
                waitTag("expiry.review.refresh")
                fullText(compose.onNode(hasText(if (zh) "临期清单" else "Expiry review") and hasAnyAncestor(hasTestTag("expiry.review.dialog")), useUnmergedTree = true), "review title", if (zh) "临期清单" else "Expiry review")
                val close = unique(hasTestTag("expiry.review.close"))
                val refresh = unique(hasTestTag("expiry.review.refresh"))
                val list = unique(hasTestTag("expiry.review.list"))
                val view = list.fetchSemanticsNode().boundsInRoot
                val cb = visibleBounds(close, "close", 48f)
                val rb = visibleBounds(refresh, "refresh", 48f)
                disjoint(cb, rb, "refresh/close")
                assertTrue("controls outside scroll", view.bottom <= rb.top && rb.bottom <= cb.top)
                assertTrue("usable review viewport", view.height >= 48f * density)
                fun text(tag: String, expected: String) {
                    val full = "expiry.review.$tag"
                    list.performScrollToNode(hasTestTag(full))
                    val node = unique(hasTestTag(full))
                    fullText(node, tag, expected)
                    inside(node.fetchSemanticsNode().boundsInRoot, list.fetchSemanticsNode().boundsInRoot, tag, density)
                }
                fullText(compose.onNode(hasText(if (zh) "刷新" else "Refresh") and hasAnyAncestor(hasTestTag("expiry.review.refresh")), useUnmergedTree = true), "Refresh label", if (zh) "刷新" else "Refresh")
                fullText(compose.onNode(hasText(if (zh) "关闭" else "Close") and hasAnyAncestor(hasTestTag("expiry.review.close")), useUnmergedTree = true), "Close label", if (zh) "关闭" else "Close")
                text("scope", if (zh) "本地库存快照，不受搜索或分类筛选影响。" else "Local inventory snapshot, regardless of search or category filters.")
                text("eligibility", if (zh) "仅显示未删除、库存为正且已启用保质期的有效记录。" else "Shows only valid non-deleted records with positive stock and expiry enabled.")
                text("invalid", if (zh) "待检查候选记录异常或超限时，清单不可用，不显示部分结果。" else "Invalid or excessive candidate data makes the review unavailable, with no partial results.")
                text("window", if (zh) "按每满 24 小时计一天，包含已过期及剩余整天数不超过 7 的记录（不足 8 天）。" else "Whole 24-hour days: includes expired records and those with 7 or fewer whole days left (less than 8 days).")
                text("safety", if (zh) "仅依据录入日期，不代表商品实际安全状况。" else "Based only on entered dates. It does not establish whether an item is safe.")
                text("preview", if (zh) "长文字或控制字符仅显示预览，不显示完整字段。记录编号用于区分商品。" else "Long text or control characters are shown as previews, not full field text. Record IDs distinguish items.")
                text("asof", if (zh) "以下天数以本次读取时刻为准，不会自动更新。" else "Days are relative to the time of this read, not updated live.")
                text("ready", if (zh) "共 2 条记录" else "2 records")
                val large = ids[0]
                val soon = ids[1]
                text("item.$large", if (zh) "第 1 条 · 编号 $large" else "Record 1 · ID $large")
                text("name.$large.label", if (zh) "名称（非完整原文）" else "Name (incomplete preview)")
                text("name.$large", head)
                text("spec.$large.label", if (zh) "规格（非完整原文）" else "Specification (incomplete preview)")
                text("spec.$large", head)
                text("unit.$large.label", if (zh) "单位（非完整原文）" else "Unit (incomplete preview)")
                text("unit.$large", head)
                text("quantity.$large", if (zh) "账面库存：1.25" else "Recorded stock: 1.25")
                text("band.$large", if (zh) "紧急临期（不超过 3 个整天）" else "Urgent (3 or fewer whole days left)")
                text("timing.$large", if (zh) "剩余 2 个整天" else "2 whole days left")
                text("item.$soon", if (zh) "第 2 条 · 编号 $soon" else "Record 2 · ID $soon")
                text("name.$soon", "QA Soon")
                text("spec.$soon.label", if (zh) "规格（非完整原文）" else "Specification (incomplete preview)")
                text("spec.$soon", "line\uFFFDcontrol")
                text("unit.$soon", if (zh) "件" else "pcs")
                text("band.$soon", if (zh) "临期（4–7 个整天）" else "Expiring soon (4–7 whole days left)")
                text("timing.$soon", if (zh) "剩余 6 个整天" else "6 whole days left")
                assertEquals(cb, visibleBounds(close, "close after scroll", 48f))
                assertEquals(rb, visibleBounds(refresh, "refresh after scroll", 48f))
                touch(refresh, "refresh center", 48f)
                waitTag("expiry.review.refresh")
                text("ready", if (zh) "共 2 条记录" else "2 records")
                touch(close, "close", 48f)
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("expiry.review.dialog").fetchSemanticsNodes().isEmpty() }
                assertArrayEquals(before, snapshot())
                touch(add, "Add center", 56f)
                val back = hasContentDescription(if (zh) "返回" else "Back") and hasClickAction()
                compose.waitUntil(15_000) {
                    val draft = vm.inbound.value
                    !draft.initializing && draft.openError == null && draft.existingItemId == null &&
                        draft.name.isEmpty() && draft.barcode == null && !draft.showScanner && !draft.saving &&
                        compose.onAllNodes(back).fetchSemanticsNodes().size == 1
                }
                touch(unique(back), "cancel fresh inbound")
                compose.waitUntil(10_000) { compose.onAllNodes(back).fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodesWithTag("expiry.review.open").fetchSemanticsNodes().size == 1 }
                assertArrayEquals("review and draft cancel must not mutate DB", before, snapshot())
            }
        }
    }
}
