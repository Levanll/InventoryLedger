package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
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

/** QA-only global-filter verification in fresh synthetic DB. Specific filter is owned by production VM. */
@OptIn(ExperimentalTestApi::class)
class ExpiryReviewPriorityUiTest {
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

    @Test fun committedMinusPreemptsActualLoadingExpiryReview() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val ctx = inst.targetContext
        val mode = args.getString("responsiveGeometryMode") ?: error("Missing fixed mode")
        val virgin = ctx.getDatabasePath("inventory.db")
        val files = listOf(virgin, File(virgin.path + "-wal"), File(virgin.path + "-shm"), File(virgin.path + "-journal"))
        check(mode == "normal" &&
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
        val id = runBlocking(Dispatchers.IO) {
            val cat = CategoryService(db).create(null, "QA Priority Cat")
            InventoryService(db).inbound(InboundInput(
                name = "QA Priority", spec = "", unit = "件", qty = 1.0,
                categoryId = cat, lowThreshold = 2.0, expiryEnabled = true,
                productionDate = at, shelfLifeDays = 5)).itemId
        }
        fun wire() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-restock-priority", at) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                    inv.expiredDialogShown && inv.expiredOnLaunch.isEmpty() && inv.items.any { it.id == id && it.quantity == 1.0 } &&
                    vm.settings.value.consentLoaded && I18n.lang == Lang.ZH
            }
            val before = RecoverySnapshotDecoderV1.decode(wire())
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val gateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val gateFailed = java.util.concurrent.atomic.AtomicBoolean(false)
            val gate = gateScope.launch {
                try {
                    db.withTransaction {
                        entered.complete(Unit)
                        withTimeout(45_000) { release.await() }
                    }
                } catch (_: Exception) { gateFailed.set(true) }
            }
            fun touch(node: SemanticsNodeInteraction, label: String) {
                visibleBounds(node.assertHasClickAction().assertIsEnabled(), label)
                node.performTouchInput { click(center) }
            }
            try {
                runBlocking { withTimeout(10_000) { entered.await() } }
                // The transaction has entered and holds the writer lane; authorize one real Minus.
                val minus = hasContentDescription("减少库存：QA Priority") and hasClickAction()
                compose.onAllNodes(minus).assertCountEquals(1)
                touch(compose.onNode(minus), "one authorized synthetic minus")
                touch(compose.onNodeWithTag("expiry.review.open"), "Expiry review")
                // Own visible Loading before releasing transaction; no fallback if this cannot be observed.
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("expiry.review.dialog").fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithTag("expiry.review.list").performScrollToNode(hasTestTag("expiry.review.loading"))
                compose.onNodeWithTag("expiry.review.loading").assertIsDisplayed()
                compose.onAllNodesWithTag("expiry.review.refresh").assertCountEquals(0)
                compose.onAllNodesWithTag("restock.dialog").assertCountEquals(0)
                assertTrue("gate still held", gate.isActive && !gateFailed.get() && !release.isCompleted)
                assertTrue("transaction released only once", release.complete(Unit))
                runBlocking { withTimeout(10_000) { gate.join() } }
                assertFalse("gate timed out/failed", gateFailed.get())
                val keep = hasText("保留记录") and hasClickAction() and hasAnyAncestor(isDialog())
                compose.waitUntil(15_000) {
                    compose.onAllNodes(keep).fetchSemanticsNodes().size == 1 &&
                        compose.onAllNodesWithTag("expiry.review.dialog").fetchSemanticsNodes().isEmpty()
                }
                compose.onAllNodes(isDialog()).assertCountEquals(1)
                compose.onNodeWithText("删除「QA Priority」？", useUnmergedTree = true).assertIsDisplayed()
                val afterBytes = wire()
                val after = RecoverySnapshotDecoderV1.decode(afterBytes)
                val old = before.items.single { it.id == id }
                val changed = after.items.single { it.id == id }
                assertEquals(1.0, old.quantity, 0.0)
                assertEquals(0.0, changed.quantity, 0.0)
                assertTrue(changed.updatedAt >= old.updatedAt)
                assertEquals(old.copy(quantity = 0.0, updatedAt = changed.updatedAt), changed)
                val newRecord = after.records.single { row -> before.records.none { it.id == row.id } }
                assertEquals(id, newRecord.itemId)
                assertEquals("OUT", newRecord.type)
                assertEquals(-1.0, newRecord.delta, 0.0)
                assertEquals(1.0, newRecord.beforeQty, 0.0)
                assertEquals(0.0, newRecord.afterQty, 0.0)
                assertEquals("MANUAL", newRecord.reason)
                assertEquals("Quick remove", newRecord.note)
                assertNull(newRecord.batchId)
                assertNull(newRecord.revertedBy)
                assertEquals(before.sequences.stockRecord + 1, newRecord.id)
                assertEquals(before.copy(
                    items = before.items.map { if (it.id == id) changed else it },
                    records = (before.records + newRecord).sortedBy { it.id },
                    sequences = before.sequences.copy(stockRecord = newRecord.id)), after)
                touch(compose.onNode(keep), "Keep record only")
                compose.waitUntil(15_000) {
                    compose.onAllNodes(keep).fetchSemanticsNodes().isEmpty() &&
                        vm.inventory.value.usedUp.any { it.id == id && it.quantity == 0.0 }
                }
                touch(compose.onNodeWithTag("expiry.review.open"), "Expiry review after committed minus")
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("expiry.review.refresh").fetchSemanticsNodes().size == 1 }
                compose.onNodeWithTag("expiry.review.list").performScrollToNode(hasTestTag("expiry.review.empty"))
                compose.onNodeWithTag("expiry.review.empty").assertTextEquals("本次完整检查未发现符合清单条件且在时间范围内的记录。")
                touch(compose.onNodeWithTag("expiry.review.close"), "close")
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("expiry.review.dialog").fetchSemanticsNodes().isEmpty() }
                assertArrayEquals("Keep and read-only expiry review must not add writes", afterBytes, wire())
            } finally {
                release.complete(Unit)
                gateScope.cancel()
                runBlocking { withTimeout(10_000) { gate.join() } }
            }
        }
    }
}
