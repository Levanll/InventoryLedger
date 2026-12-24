package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.geometry.Rect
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
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.LaunchExpiryDecision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** QA-only global-filter verification in fresh synthetic DB. Keyword and category filters are owned by production VM; no IME/chip-pointer claim. */
@OptIn(ExperimentalTestApi::class)
class RestockUiGlobalFilterTest {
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

    @Test fun restockGlobalAcrossOwnedKeywordAndCategory() {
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
        val ids = runBlocking(Dispatchers.IO) {
            val cat = CategoryService(db).create(null, "QA Restock")
            val inv = InventoryService(db)
            fun input(name: String, qty: Double, threshold: Double) =
                InboundInput(name = name, spec = "fixture", unit = "件", qty = qty,
                    categoryId = cat, lowThreshold = threshold)
            val otherCat = CategoryService(db).create(null, "QA Other")
            val below = inv.inbound(input("QA Below", 1.25, 2.5)).itemId
            val equal = inv.inbound(input("QA Equal", 2.0, 2.0)).itemId
            val zero = inv.inbound(input("QA Zero", 1.0, 4.0)).itemId
            inv.adjustQuantity(zero, -1.0)
            val above = inv.inbound(input("QA Above", 5.0, 2.0).copy(categoryId = otherCat)).itemId
            inv.inbound(input("QA Disabled", 1.0, 0.0))
            val deleted = inv.inbound(input("QA Deleted", 1.0, 2.0)).itemId
            inv.adjustQuantity(deleted, -1.0)
            inv.deleteZeroItem(deleted)
            val filler = (1..2).map { inv.inbound(input("QA Filler $it", 1.0, 999999.5)).itemId }
            Triple(listOf(below, equal, zero) + filler, above, otherCat) to cat
        }
        val needs = ids.first.first.toMutableList()
        val above = ids.first.second
        val otherCat = ids.first.third
        val cat = ids.second
        val at = System.currentTimeMillis()
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-restock-filter", at) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED && inv.expiredDialogShown && inv.expiredOnLaunch.isEmpty() &&
                    vm.settings.value.consentLoaded && I18n.lang == Lang.ZH
            }
            var before = snapshot()
            fun touch(node: SemanticsNodeInteraction, label: String) {
                visibleBounds(node.assertHasClickAction().assertIsEnabled(), label)
                node.performTouchInput { click(center) }
            }
            // Set the real production keyword, deliberately excluding all five needs.
            // Not a claim of IME or key-entry coverage.
            scenario.onActivity { vm.setKeyword("QA Above") }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.keyword == "QA Above" &&
                    inv.items.size == 1 && inv.items.single().id == above
            }
            compose.onNodeWithTag("physical-count.entry.$above").assertIsDisplayed()
            for (zh in listOf(true, false)) {
                if (!zh) {
                    scenario.onActivity { vm.setKeyword(""); vm.setCategory(otherCat) }
                    compose.waitUntil(15_000) {
                        val inv = vm.inventory.value
                        inv.ownsVisibleRows && !inv.loading && inv.keyword.isEmpty() &&
                            inv.selectedCat == otherCat && inv.items.size == 1 && inv.items.single().id == above
                    }
                    compose.onNodeWithTag("physical-count.entry.$above").assertIsDisplayed()
                }
                if (!zh) {
                    touch(compose.onNodeWithText("EN"), "language")
                    compose.waitUntil(10_000) { I18n.lang == Lang.EN }
                }
                touch(compose.onNodeWithTag("restock.open"), "Restock")
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("restock.refresh").fetchSemanticsNodes().size == 1 }
                val list = compose.onNodeWithTag("restock.list")
                list.performScrollToNode(hasTestTag("restock.ready"))
                compose.onNodeWithTag("restock.ready").assertTextEquals(if (zh) "共 5 条商品记录" else "6 item records")
                for (id in needs) {
                    list.performScrollToNode(hasTestTag("restock.name.$id"))
                    compose.onNodeWithTag("restock.name.$id").assertIsDisplayed()
                }
                if (zh) {
                    assertArrayEquals("restock mutated data before test writer", before, snapshot())
                    // Only this owned fixture writes; expired stock is inserted AFTER launch expiry was settled.
                    val expired = runBlocking(Dispatchers.IO) {
                        InventoryService(db).inbound(InboundInput(name = "QA Expired after launch",
                            spec = "fixture", unit = "件", qty = 1.0,
                            categoryId = cat,
                            lowThreshold = 3.0, expiryEnabled = true,
                            productionDate = at - 10L * 86_400_000, shelfLifeDays = 1)).itemId
                    }
                    needs += expired
                    before = snapshot()
                    // A fresh result must be read by explicit Refresh, not just observed from an old snapshot.
                    list.performScrollToNode(hasTestTag("restock.ready"))
                    compose.onNodeWithTag("restock.ready").assertTextEquals("共 5 条商品记录")
                    touch(compose.onNodeWithTag("restock.refresh"), "Refresh")
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag("restock.refresh").fetchSemanticsNodes().size == 1 }
                    list.performScrollToNode(hasTestTag("restock.ready"))
                    compose.onNodeWithTag("restock.ready").assertTextEquals("共 6 条商品记录")
                    list.performScrollToNode(hasTestTag("restock.name.$expired"))
                    compose.onNodeWithTag("restock.name.$expired").assertTextEquals("QA Expired after launch")
                    assertArrayEquals("refresh changed fixture writer result", before, snapshot())
                }
                touch(compose.onNodeWithTag("restock.close"), "Close")
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("restock.dialog").fetchSemanticsNodes().isEmpty() }
                assertArrayEquals("restock/filter changed data", before, snapshot())
            }
        }
    }
}
