package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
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
import cn.levanll.inventory.ui.CountDialogState
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** QA-only real product geometry at normal width or extreme stacked width.
 * Modes run on separate fresh AVD installations; only synthetic data. */
@OptIn(ExperimentalTestApi::class)
class UsedUpResponsiveBranchGeometryTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun exactConfiguration(config: Configuration, mode: String): Boolean =
        config.orientation == Configuration.ORIENTATION_PORTRAIT &&
            config.fontScale.toRawBits() == 1f.toRawBits() &&
            config.densityDpi == 320 &&
            ((mode == "normal" && config.screenWidthDp == 400) ||
                (mode == "stacked" && config.screenWidthDp == 240))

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

    @Test fun normalOrStackedUsedUpCardGeometryBothLanguages() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val ctx = inst.targetContext
        val mode = args.getString("responsiveGeometryMode") ?: error("Missing fixed mode")
        val virgin = ctx.getDatabasePath("inventory.db")
        val files = listOf(virgin, File(virgin.path + "-wal"), File(virgin.path + "-shm"), File(virgin.path + "-journal"))
        check(mode in setOf("normal", "stacked") &&
            args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            ctx.packageName == "cn.levanll.inventory.next" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            exactConfiguration(ctx.resources.configuration, mode) &&
            files.none { it.exists() }) { "Only the approved fresh disposable API34 geometry configuration" }

        val db = AppDatabase.get(ctx)
        val name = "QA Zero Stock"
        val spec = "fixture"
        val levels = listOf("QA1", "QA2", "QA3")
        val id = runBlocking(Dispatchers.IO) {
            val cats = CategoryService(db)
            val first = cats.create(null, levels[0])
            val second = cats.create(first, levels[1])
            val third = cats.create(second, levels[2])
            val inv = InventoryService(db)
            val itemId = inv.inbound(InboundInput(name = name, spec = spec, unit = "件",
                qty = 1.0, categoryId = third)).itemId
            inv.adjustQuantity(itemId, -1.0)
            itemId
        }
        val at = System.currentTimeMillis()
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-used-up-branch-geometry", at) }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            var tolerancePx = 0f
            scenario.onActivity {
                check(exactConfiguration(it.resources.configuration, mode)) { "Activity geometry config differs" }
                tolerancePx = it.resources.displayMetrics.density // 1dp in actual pixels
                check(tolerancePx.isFinite() && tolerancePx > 0f)
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.usedUp.any { it.id == id && it.quantity == 0.0 } &&
                    vm.settings.value.consentLoaded && I18n.lang == Lang.ZH
            }
            val before = snapshot()
            val listMatcher = hasScrollToIndexAction() and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
            fun scrollTo(matcher: SemanticsMatcher) {
                compose.onAllNodes(listMatcher).assertCountEquals(1)
                compose.onNode(listMatcher).performScrollToNode(matcher)
                compose.onAllNodes(matcher).assertCountEquals(1)
            }
            fun touch(node: SemanticsNodeInteraction, label: String) {
                visibleBounds(node.assertHasClickAction().assertIsEnabled(), label)
                node.performTouchInput { click(center) }
            }
            val cardMatcher = hasTestTag("used-up.card.$id")
            val inCard = hasAnyAncestor(cardMatcher)
            val roleButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
            fun exactCardNode(matcher: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
                val scoped = matcher and inCard
                compose.onAllNodes(scoped, useUnmergedTree = unmerged).assertCountEquals(1)
                return compose.onNode(scoped, useUnmergedTree = unmerged)
            }
            for (zh in listOf(true, false)) {
                if (!zh) {
                    touch(compose.onNodeWithText("EN"), "language toggle")
                    compose.waitUntil(10_000) { I18n.lang == Lang.EN }
                }
                scenario.onActivity { check(exactConfiguration(it.resources.configuration, mode)) }
                val unit = if (zh) "件" else "pcs"
                val localized = if (zh) "$name（$spec）" else "$name ($spec)"
                val header = if (zh) "已用完 · 1 种" else "Used up · 1"
                scrollTo(hasText(header))
                if (!vm.inventory.value.usedUpExpanded) touch(compose.onNodeWithText(header), "expand used up")
                compose.waitUntil(10_000) { vm.inventory.value.usedUpExpanded }
                scrollTo(cardMatcher)
                compose.onAllNodes(cardMatcher, useUnmergedTree = true).assertCountEquals(1)
                val cardNode = compose.onNode(cardMatcher, useUnmergedTree = true)
                val viewportNode = compose.onNode(listMatcher)
                val card = visibleBounds(cardNode, "whole used-up card")
                val viewport = viewportNode.fetchSemanticsNode().boundsInRoot
                inside(card, viewport, "whole card viewport", tolerancePx)
                val dpCard = cardNode.getUnclippedBoundsInRoot()
                // Exact original card padding; verify measured branch, not guessed screen width.
                val innerWidthDp = dpCard.right.value - dpCard.left.value - 24f
                if (mode == "normal") {
                    assertTrue("normal inner width is below threshold", innerWidthDp >= 280f)
                } else {
                    assertTrue("stacked inner width outside threshold", innerWidthDp >= 48f && innerWidthDp < 180f)
                }
                val nameNode = exactCardNode(hasText(name), unmerged = true)
                val nameBounds = visibleBounds(nameNode, "used-up name")
                assertTrue("name below 48dp visible width", nameBounds.width >= 48f * tolerancePx)
                val specBounds = visibleBounds(exactCardNode(hasText(spec), unmerged = true), "used-up spec")
                val countNode = exactCardNode(hasTestTag("physical-count.entry.$id"))
                    .assert(roleButton).assertContentDescriptionEquals(
                        if (zh) "实盘盘点：$localized，账面数量 0 $unit" else "Count physical stock: $localized, recorded 0 $unit")
                val count = visibleBounds(countNode, "count", 48f)
                val siblingTarget = "$name ($spec)"
                val restoreNode = exactCardNode(hasContentDescription(
                    if (zh) "入库 1 件：$siblingTarget" else "Add 1 pcs: $siblingTarget"))
                val deleteNode = exactCardNode(hasContentDescription(
                    if (zh) "删除已用完商品：$siblingTarget" else "Delete used-up item: $siblingTarget"))
                // Normal's legacy action visuals are 32dp; do not claim 48dp
                // physical bounds there. Stacked controls must all be >=48dp.
                val actionMin = if (mode == "stacked") 48f else 0f
                val restore = visibleBounds(restoreNode, "restore", actionMin)
                val delete = visibleBounds(deleteNode, "delete", actionMin)
                val categoryBounds = if (mode == "normal") {
                    levels.map { level -> visibleBounds(exactCardNode(hasText(level), unmerged = true), "category level") }
                        .also { paths ->
                            assertTrue("normal category level order 1/2", paths[0].right <= paths[1].left)
                            assertTrue("normal category level order 2/3", paths[1].right <= paths[2].left)
                            assertTrue("normal category centerY 1/2", abs(paths[0].center.y - paths[1].center.y) <= tolerancePx)
                            assertTrue("normal category centerY 2/3", abs(paths[1].center.y - paths[2].center.y) <= tolerancePx)
                        }
                } else {
                    listOf(visibleBounds(exactCardNode(hasText(levels.joinToString(" · ")), unmerged = true), "stacked category path"))
                }
                val identities = listOf(nameBounds, specBounds) + categoryBounds
                for (i in identities.indices) {
                    for (j in i + 1 until identities.size) {
                        disjoint(identities[i], identities[j], "identity/identity")
                    }
                }
                for (bounds in identities) {
                    inside(bounds, card, "identity card", tolerancePx)
                    disjoint(bounds, count, "identity/count")
                    disjoint(bounds, restore, "identity/restore")
                    disjoint(bounds, delete, "identity/delete")
                }
                for (bounds in listOf(count, restore, delete)) inside(bounds, card, "action card", tolerancePx)
                disjoint(count, restore, "count/restore")
                disjoint(count, delete, "count/delete")
                disjoint(restore, delete, "restore/delete")
                if (mode == "normal") {
                    assertTrue("normal name/count order", nameBounds.right <= count.left)
                    assertTrue("normal count/restore order", count.right <= restore.left)
                    assertTrue("normal restore/delete order", restore.right <= delete.left)
                    assertTrue("normal count/restore centerY", abs(count.center.y - restore.center.y) <= tolerancePx)
                    assertTrue("normal restore/delete centerY", abs(restore.center.y - delete.center.y) <= tolerancePx)
                } else {
                    for (bounds in listOf(count, restore, delete)) {
                        assertTrue("stacked action width differs from inner card", abs(bounds.width / tolerancePx - innerWidthDp) <= 1f)
                    }
                    assertTrue("stacked name above actions", nameBounds.bottom <= count.top)
                    assertTrue("stacked spec above actions", specBounds.bottom <= count.top)
                    assertTrue("stacked category above actions", categoryBounds.single().bottom <= count.top)
                    assertTrue("stacked count/restore order", count.bottom <= restore.top)
                    assertTrue("stacked restore/delete order", restore.bottom <= delete.top)
                }
                val fabMatcher = hasContentDescription(if (zh) "入库" else "Add Stock") and hasClickAction()
                compose.onAllNodes(fabMatcher).assertCountEquals(1)
                val fab = visibleBounds(compose.onNode(fabMatcher), "add stock footer action", 48f)
                assertTrue("list viewport overlaps Add footer", viewport.bottom <= fab.top)
                for (bounds in listOf(count, restore, delete)) disjoint(bounds, fab, "action/floating action")
                assertEquals("card moved during simultaneous measurement", card, visibleBounds(cardNode, "stable card"))
                assertEquals("viewport moved during simultaneous measurement", viewport, viewportNode.fetchSemanticsNode().boundsInRoot)

                touch(deleteNode, "delete pointer")
                val deleteTitle = if (zh) "删除「$localized」？" else "Delete $localized?"
                val titleMatcher = hasText(deleteTitle) and hasAnyAncestor(isDialog())
                compose.waitUntil(10_000) { compose.onAllNodes(titleMatcher, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
                compose.onNode(titleMatcher, useUnmergedTree = true).assertTextEquals(deleteTitle).assertIsDisplayed()
                val cancel = hasText(if (zh) "取消" else "Cancel") and hasClickAction() and hasAnyAncestor(isDialog())
                compose.onAllNodes(cancel).assertCountEquals(1)
                touch(compose.onNode(cancel), "cancel delete")
                compose.waitUntil(10_000) { compose.onAllNodes(titleMatcher, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
                assertArrayEquals("delete cancel mutated synthetic data", before, snapshot())

                scrollTo(cardMatcher)
                visibleBounds(cardNode, "whole card after cancel")
                touch(countNode, "count pointer")
                compose.waitUntil(15_000) {
                    val state = vm.physicalCountDialog.value
                    state is CountDialogState.Ready && state.entry.id == id
                }
                val recorded = compose.onNodeWithTag("physical-count.recorded").performScrollTo()
                recorded.assertTextEquals(if (zh) "账面数量：0 $unit" else "Recorded stock: 0 $unit")
                visibleBounds(recorded, "recorded zero")
                // Preview only, never submit an increase. Delete and Restore
                // actions are never committed in the geometry mission.
                compose.onNodeWithTag("physical-count.input").performScrollTo().performTextReplacement("999999")
                val result = compose.onNodeWithTag("physical-count.result").performScrollTo()
                result.assertTextEquals(if (zh) "确认后数量：999999 $unit" else "Resulting stock: 999999 $unit")
                visibleBounds(result, "result max")
                touch(compose.onNodeWithTag("physical-count.close"), "cancel count")
                compose.waitUntil(10_000) { vm.physicalCountDialog.value == CountDialogState.Closed }
                assertArrayEquals("count cancel mutated synthetic data", before, snapshot())

                // Verify the real Add center opens a fresh inbound form.
                // Never edit, scan, save, or confirm an inbound transaction.
                touch(compose.onNode(fabMatcher), "Add Stock footer center")
                val backMatcher = hasContentDescription(if (zh) "返回" else "Back") and hasClickAction()
                val inboundTitle = hasText(if (zh) "入库" else "Add Stock")
                compose.waitUntil(15_000) {
                    val draft = vm.inbound.value
                    !draft.initializing && draft.openError == null && draft.allCats.isNotEmpty() &&
                        draft.existingItemId == null && draft.name.isEmpty() && draft.barcode == null &&
                        !draft.showScanner && !draft.saving &&
                        compose.onAllNodes(backMatcher).fetchSemanticsNodes().size == 1
                }
                compose.onAllNodes(inboundTitle, useUnmergedTree = true).assertCountEquals(1)
                compose.onNode(inboundTitle, useUnmergedTree = true).assertIsDisplayed()
                touch(compose.onNode(backMatcher), "cancel fresh inbound")
                compose.waitUntil(10_000) {
                    compose.onAllNodes(backMatcher).fetchSemanticsNodes().isEmpty() &&
                        compose.onAllNodes(fabMatcher).fetchSemanticsNodes().size == 1
                }
                visibleBounds(compose.onNode(fabMatcher), "Add Stock footer after cancel", 48f)
                assertArrayEquals("fresh inbound cancel mutated synthetic data", before, snapshot())
            }
        }
    }
}
