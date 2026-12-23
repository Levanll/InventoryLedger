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
import kotlin.math.abs
import java.io.File

/** QA only. Measure actual product layout at 320dp / font scale 2.0. */
@OptIn(ExperimentalTestApi::class)
class PhysicalCountCompactLayoutTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun configurationIsExact(config: Configuration): Boolean =
        config.screenWidthDp == 320 && config.densityDpi == 320 &&
            config.orientation == Configuration.ORIENTATION_PORTRAIT &&
            abs(config.fontScale - 2f) < 0.001f

    private fun roleButton() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    // Actual visible semantic layout, not a pixel-glyph/TalkBack guarantee.
    private fun visibleBounds(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f): Rect {
        node.assertIsDisplayed()
        val clipped = node.getBoundsInRoot()
        val whole = node.getUnclippedBoundsInRoot()
        val px = node.fetchSemanticsNode().boundsInRoot
        assertTrue("$label has no visible area",
            px.left.isFinite() && px.top.isFinite() && px.right.isFinite() && px.bottom.isFinite() &&
                px.width > 0f && px.height > 0f)
        // DpRect exposes its four Dp edges. Calculate dimensions in the
        // same units instead of relying on unimported width/height extensions.
        val clippedWidth = clipped.right.value - clipped.left.value
        val clippedHeight = clipped.bottom.value - clipped.top.value
        val wholeWidth = whole.right.value - whole.left.value
        val wholeHeight = whole.bottom.value - whole.top.value
        assertTrue("$label has invalid dp bounds",
            listOf(clipped.left.value, clipped.top.value, clipped.right.value, clipped.bottom.value,
                whole.left.value, whole.top.value, whole.right.value, whole.bottom.value,
                clippedWidth, clippedHeight, wholeWidth, wholeHeight).all { it.isFinite() } &&
                clippedWidth > 0f && clippedHeight > 0f && wholeWidth > 0f && wholeHeight > 0f)
        // Separate fixed assertion lines identify clipped dimension/edge
        // without emitting UI text, actual bounds or arbitrary diagnostics.
        assertTrue("$label clipped width", abs(clippedWidth - wholeWidth) <= 1f)
        assertTrue("$label clipped height", abs(clippedHeight - wholeHeight) <= 1f)
        assertTrue("$label clipped left", abs(clipped.left.value - whole.left.value) <= 1f)
        assertTrue("$label clipped top", abs(clipped.top.value - whole.top.value) <= 1f)
        assertTrue("$label clipped right", abs(clipped.right.value - whole.right.value) <= 1f)
        assertTrue("$label clipped bottom", abs(clipped.bottom.value - whole.bottom.value) <= 1f)
        assertTrue("$label is undersized", clippedWidth >= minDp && clippedHeight >= minDp)
        return px
    }

    private fun disjoint(a: Rect, b: Rect, label: String) {
        assertTrue("$label overlaps", a.right <= b.left || b.right <= a.left ||
            a.bottom <= b.top || b.bottom <= a.top)
    }

    @Test fun activeAndUsedUpCountAreReachableAt320dpFont2BothLanguages() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val virginDb = context.getDatabasePath("inventory.db")
        val virginFiles = listOf(virginDb, File(virginDb.path + "-wal"), File(virginDb.path + "-shm"), File(virginDb.path + "-journal"))
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            configurationIsExact(context.resources.configuration) &&
            virginFiles.none { it.exists() }) {
            "Only fresh disposable Next debug API34 320dp/font2 portrait before seed"
        }
        val db = AppDatabase.get(context)
        val service = InventoryService(db)
        val activeName = "QA Large Stock"
        val usedName = "QA Zero Stock"
        val activeSpec = "fixture"
        val usedSpec = "Long used-up fixture specification 12345"
        val categoryNames = listOf("QA Category Level 1", "QA Category Level 2", "QA Category Level 3")
        val (activeId, usedId) = runBlocking(Dispatchers.IO) {
            val active = service.inbound(InboundInput(name = activeName, spec = activeSpec, unit = "件",
                qty = 999999.0, categoryId = null)).itemId
            val categories = CategoryService(db)
            val first = categories.create(null, categoryNames[0])
            val second = categories.create(first, categoryNames[1])
            val third = categories.create(second, categoryNames[2])
            val used = service.inbound(InboundInput(name = usedName, spec = usedSpec, unit = "件",
                qty = 1.0, categoryId = third)).itemId
            service.adjustQuantity(used, -1.0)
            active to used
        }
        val at = System.currentTimeMillis()
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-compact-count", at) }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity {
                check(configurationIsExact(it.resources.configuration)) { "Activity compact configuration differs" }
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.items.any { it.id == activeId && it.quantity == 999999.0 } &&
                    inv.usedUp.any { it.id == usedId && it.quantity == 0.0 } &&
                    vm.settings.value.consentLoaded && I18n.lang == Lang.ZH
            }
            val baseline = snapshot()
            val listMatcher = hasScrollToIndexAction() and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
            fun scrollTo(target: SemanticsMatcher) {
                compose.onAllNodes(listMatcher).assertCountEquals(1)
                compose.onNode(listMatcher).performScrollToNode(target)
                compose.onAllNodes(target).assertCountEquals(1)
            }
            fun clickCenter(node: SemanticsNodeInteraction, label: String) {
                visibleBounds(node.assertHasClickAction().assertIsEnabled(), label)
                node.performTouchInput { click(center) }
            }
            fun openCount(id: Long, expected: String) {
                val tag = "physical-count.entry.$id"
                val node = compose.onNodeWithTag(tag)
                node.assertIsEnabled().assert(roleButton()).assertContentDescriptionEquals(expected)
                visibleBounds(node, "count entry", 48f)
                clickCenter(node, "count entry pointer")
                compose.waitUntil(15_000) {
                    val state = vm.physicalCountDialog.value
                    state is CountDialogState.Ready && state.entry.id == id
                }
            }
            fun set(value: String) {
                compose.onNodeWithTag("physical-count.input").performScrollTo().performTextReplacement(value)
            }
            fun text(tag: String, expected: String) {
                val node = compose.onNodeWithTag(tag).performScrollTo().assertTextEquals(expected)
                visibleBounds(node, tag)
            }
            fun assertDialogButtons() {
                val confirm = visibleBounds(compose.onNodeWithTag("physical-count.confirm").assertIsEnabled(), "confirm", 48f)
                val close = visibleBounds(compose.onNodeWithTag("physical-count.close").assertIsEnabled(), "cancel", 48f)
                disjoint(confirm, close, "confirm/cancel")
            }
            fun closeDialog() {
                clickCenter(compose.onNodeWithTag("physical-count.close"), "close dialog")
                compose.waitUntil(10_000) { vm.physicalCountDialog.value == CountDialogState.Closed }
                assertArrayEquals("count interaction mutated synthetic data", baseline, snapshot())
            }
            fun label(zh: Boolean, name: String, spec: String): String =
                if (zh) "$name（$spec）" else "$name ($spec)"

            // Both languages and both entry paths, on the same explicitly owned
            // synthetic app DB. Only no-change confirmations and cancel.
            for (zh in listOf(true, false)) {
                if (!zh) {
                    clickCenter(compose.onNodeWithText("EN"), "English language toggle")
                    compose.waitUntil(10_000) { I18n.lang == Lang.EN }
                }
                scenario.onActivity { check(configurationIsExact(it.resources.configuration)) }
                val unit = if (zh) "件" else "pcs"
                val activeLabel = label(zh, activeName, activeSpec)
                val activeTag = "physical-count.entry.$activeId"
                scrollTo(hasTestTag(activeTag))
                val count = visibleBounds(compose.onNodeWithTag(activeTag), "active count", 48f)
                compose.onAllNodesWithText(activeName, useUnmergedTree = true).assertCountEquals(1)
                val nameBounds = visibleBounds(compose.onNodeWithText(activeName, useUnmergedTree = true), "active name")
                assertTrue("active item name squeezed below 48dp", nameBounds.width >= 96f)
                val minus = visibleBounds(compose.onNodeWithContentDescription(
                    if (zh) "减少库存：$activeLabel" else "Remove stock: $activeLabel"), "minus")
                val plus = visibleBounds(compose.onNodeWithContentDescription(
                    if (zh) "增加库存：$activeLabel" else "Add stock: $activeLabel"), "plus")
                disjoint(minus, count, "minus/count")
                disjoint(count, plus, "count/plus")
                disjoint(nameBounds, count, "active name/count")
                disjoint(nameBounds, minus, "active name/minus")
                disjoint(nameBounds, plus, "active name/plus")
                disjoint(minus, plus, "minus/plus")
                openCount(activeId, if (zh) "实盘盘点：$activeLabel，账面数量 999999 $unit"
                    else "Count physical stock: $activeLabel, recorded 999999 $unit")
                // Separate actual dialog-container discovery, exact identity
                // selection, scroll action and full visible geometry evidence.
                // Scope to the existing production verticalScroll, not a
                // merged text node or any background inventory row.
                val dialogContainer = hasTestTag("physical-count.dialog")
                compose.onAllNodes(dialogContainer, useUnmergedTree = true).assertCountEquals(1)
                compose.onNode(dialogContainer, useUnmergedTree = true).assert(hasScrollAction())
                val identityMatcher = hasText(activeLabel) and hasAnyAncestor(dialogContainer)
                compose.onAllNodes(identityMatcher, useUnmergedTree = true).assertCountEquals(1)
                val identity = compose.onNode(identityMatcher, useUnmergedTree = true)
                identity.assertTextEquals(activeLabel)
                identity.performScrollTo()
                visibleBounds(identity, "active dialog identity")
                text("physical-count.recorded", if (zh) "账面数量：999999 $unit" else "Recorded stock: 999999 $unit")
                set("999998.99")
                text("physical-count.difference", if (zh) "盘点差额：-0.01 $unit" else "Count difference: -0.01 $unit")
                text("physical-count.result", if (zh) "确认后数量：999998.99 $unit" else "Resulting stock: 999998.99 $unit")
                set("999999")
                val exactNoChange = vm.physicalCountDialog.value as CountDialogState.Ready
                assertEquals(activeId, exactNoChange.entry.id)
                assertEquals(99_999_900L, exactNoChange.countedCents)
                assertEquals(exactNoChange.preview.item.quantityCents, exactNoChange.countedCents)
                assertDialogButtons()
                clickCenter(compose.onNodeWithTag("physical-count.confirm"), "no-op confirm")
                compose.waitUntil(15_000) { vm.physicalCountDialog.value is CountDialogState.NoChange }
                visibleBounds(compose.onNodeWithTag("physical-count.no-change").performScrollTo(), "no-change result")
                closeDialog()

                val usedLabel = label(zh, usedName, usedSpec)
                val header = if (zh) "已用完 · 1 种" else "Used up · 1"
                scrollTo(hasText(header))
                if (!vm.inventory.value.usedUpExpanded) clickCenter(compose.onNodeWithText(header), "used-up expand")
                compose.waitUntil(10_000) { vm.inventory.value.usedUpExpanded }
                val usedTag = "physical-count.entry.$usedId"
                val cardTag = "used-up.card.$usedId"
                val cardMatcher = hasTestTag(cardTag)
                val inCard = hasAnyAncestor(cardMatcher)
                // A count-only scroll does not guarantee its Delete sibling.
                // Bring the whole exact production card into the actual
                // LazyColumn viewport, and reject too-tall/partly clipped cards.
                scrollTo(cardMatcher)
                compose.onAllNodes(cardMatcher, useUnmergedTree = true).assertCountEquals(1)
                val cardNode = compose.onNode(cardMatcher, useUnmergedTree = true)
                val viewportNode = compose.onNode(listMatcher)
                val cardBounds = visibleBounds(cardNode, "used-up whole card")
                val viewportBounds = viewportNode.fetchSemanticsNode().boundsInRoot
                assertTrue("used-up whole card wider than viewport", cardBounds.width <= viewportBounds.width + 2f)
                assertTrue("used-up whole card taller than viewport", cardBounds.height <= viewportBounds.height + 2f)
                assertTrue("used-up whole card outside viewport left", cardBounds.left >= viewportBounds.left - 2f)
                assertTrue("used-up whole card outside viewport top", cardBounds.top >= viewportBounds.top - 2f)
                assertTrue("used-up whole card outside viewport right", cardBounds.right <= viewportBounds.right + 2f)
                assertTrue("used-up whole card outside viewport bottom", cardBounds.bottom <= viewportBounds.bottom + 2f)

                val countMatcher = hasTestTag(usedTag) and inCard
                compose.onAllNodes(countMatcher).assertCountEquals(1)
                val usedCount = visibleBounds(compose.onNode(countMatcher), "used-up count", 48f)
                val nameMatcher = hasText(usedName) and inCard
                compose.onAllNodes(nameMatcher, useUnmergedTree = true).assertCountEquals(1)
                val usedNameBounds = visibleBounds(compose.onNode(nameMatcher, useUnmergedTree = true), "used-up name")
                assertTrue("used-up item name squeezed below 48dp", usedNameBounds.width >= 96f)
                val siblingTarget = "$usedName ($usedSpec)" // existing restore/delete label shape in both locales
                val restoreMatcher = hasContentDescription(
                    if (zh) "入库 1 件：$siblingTarget" else "Add 1 pcs: $siblingTarget") and inCard
                val deleteMatcher = hasContentDescription(
                    if (zh) "删除已用完商品：$siblingTarget" else "Delete used-up item: $siblingTarget") and inCard
                compose.onAllNodes(restoreMatcher).assertCountEquals(1)
                compose.onAllNodes(deleteMatcher).assertCountEquals(1)
                val restore = visibleBounds(compose.onNode(restoreMatcher), "used-up restore", 48f)
                val deleteNode = compose.onNode(deleteMatcher)
                val delete = visibleBounds(deleteNode, "used-up delete", 48f)
                disjoint(usedCount, restore, "used-up count/restore")
                disjoint(usedCount, delete, "used-up count/delete")
                disjoint(restore, delete, "used-up restore/delete")
                disjoint(usedNameBounds, usedCount, "used-up name/count")
                disjoint(usedNameBounds, restore, "used-up name/restore")
                disjoint(usedNameBounds, delete, "used-up name/delete")
                // The long custom specification/category path are real unmerged
                // product Text nodes, not hidden semantics or background labels.
                val categoryPath = categoryNames.joinToString(" · ")
                val specMatcher = hasText(usedSpec) and inCard
                val pathMatcher = hasText(categoryPath) and inCard
                compose.onAllNodes(specMatcher, useUnmergedTree = true).assertCountEquals(1)
                val specBounds = visibleBounds(compose.onNode(specMatcher, useUnmergedTree = true), "used-up long spec")
                compose.onAllNodes(pathMatcher, useUnmergedTree = true).assertCountEquals(1)
                val pathBounds = visibleBounds(compose.onNode(pathMatcher, useUnmergedTree = true), "used-up category path")
                for ((label, bounds) in listOf("long spec" to specBounds, "category path" to pathBounds)) {
                    disjoint(bounds, usedNameBounds, "$label/name")
                    disjoint(bounds, usedCount, "$label/count")
                    disjoint(bounds, restore, "$label/restore")
                    disjoint(bounds, delete, "$label/delete")
                }
                disjoint(specBounds, pathBounds, "long spec/category path")
                for ((label, bounds) in listOf("used-up name" to usedNameBounds, "long spec" to specBounds,
                    "category path" to pathBounds, "count" to usedCount, "restore" to restore, "delete" to delete)) {
                    assertTrue("$label outside whole card left", bounds.left >= cardBounds.left - 2f)
                    assertTrue("$label outside whole card top", bounds.top >= cardBounds.top - 2f)
                    assertTrue("$label outside whole card right", bounds.right <= cardBounds.right + 2f)
                    assertTrue("$label outside whole card bottom", bounds.bottom <= cardBounds.bottom + 2f)
                }
                // No separate scrolling was performed between sibling measurements.
                // Re-fetch the same card and viewport to prove stable positions.
                val fabMatcher = hasContentDescription(if (zh) "入库" else "Add Stock") and hasClickAction()
                compose.onAllNodes(fabMatcher).assertCountEquals(1)
                val fabBounds = visibleBounds(compose.onNode(fabMatcher), "add-stock footer action", 48f)
                assertTrue("list viewport overlaps Add footer", viewportBounds.bottom <= fabBounds.top)
                disjoint(usedCount, fabBounds, "used-up count/floating action")
                disjoint(restore, fabBounds, "used-up restore/floating action")
                disjoint(delete, fabBounds, "used-up delete/floating action")
                assertEquals("whole card moved during simultaneous checks", cardBounds, visibleBounds(cardNode, "stable whole card"))
                assertEquals("viewport moved during simultaneous checks", viewportBounds, viewportNode.fetchSemanticsNode().boundsInRoot)

                // Actual Delete center must open exactly the existing
                // confirmation dialog, never perform a delete. Click only Cancel.
                clickCenter(deleteNode, "used-up delete pointer")
                val deleteTitle = if (zh) "删除「$usedLabel」？" else "Delete $usedLabel?"
                val titleMatcher = hasText(deleteTitle) and hasAnyAncestor(isDialog())
                compose.waitUntil(10_000) { compose.onAllNodes(titleMatcher, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
                compose.onNode(titleMatcher, useUnmergedTree = true).assertTextEquals(deleteTitle).assertIsDisplayed()
                val cancelMatcher = hasText(if (zh) "取消" else "Cancel") and hasClickAction() and hasAnyAncestor(isDialog())
                compose.onAllNodes(cancelMatcher).assertCountEquals(1)
                clickCenter(compose.onNode(cancelMatcher), "cancel used-up deletion")
                compose.waitUntil(10_000) { compose.onAllNodes(titleMatcher, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
                assertArrayEquals("cancel deletion mutated synthetic data", baseline, snapshot())
                // Re-establish the whole card before the original count pointer.
                scrollTo(cardMatcher)
                visibleBounds(cardNode, "whole card after delete cancel")
                openCount(usedId, if (zh) "实盘盘点：$usedLabel，账面数量 0 $unit"
                    else "Count physical stock: $usedLabel, recorded 0 $unit")
                text("physical-count.recorded", if (zh) "账面数量：0 $unit" else "Recorded stock: 0 $unit")
                set("999999")
                text("physical-count.difference", if (zh) "盘点差额：+999999 $unit" else "Count difference: +999999 $unit")
                text("physical-count.result", if (zh) "确认后数量：999999 $unit" else "Resulting stock: 999999 $unit")
                val exactCancel = vm.physicalCountDialog.value as CountDialogState.Ready
                assertEquals(usedId, exactCancel.entry.id)
                assertEquals(99_999_900L, exactCancel.countedCents)
                assertEquals(0L, exactCancel.preview.item.quantityCents)
                assertDialogButtons()
                closeDialog() // never commit an increase, restore or delete

                // Verify the real Add center opens a fresh inbound form.
                // Never edit, scan, save, or confirm an inbound transaction.
                clickCenter(compose.onNode(fabMatcher), "Add Stock footer center")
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
                clickCenter(compose.onNode(backMatcher), "cancel fresh inbound")
                compose.waitUntil(10_000) {
                    compose.onAllNodes(backMatcher).fetchSemanticsNodes().isEmpty() &&
                        compose.onAllNodes(fabMatcher).fetchSemanticsNodes().size == 1
                }
                visibleBounds(compose.onNode(fabMatcher), "Add Stock footer after cancel", 48f)
                assertArrayEquals("fresh inbound cancel mutated synthetic data", baseline, snapshot())
            }
            assertArrayEquals(baseline, snapshot())
        }
    }
}
