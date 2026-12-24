package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import cn.levanll.inventory.ui.InventoryReviewFooter
import cn.levanll.inventory.ui.theme.InventoryTheme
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
class ExpiryReviewControlledFooterGeometryTest {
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

    @Test fun controlledPendingUnavailableFooterGeometryBothLanguages() {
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
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-controlled-footer", at) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity {
                check(exactConfiguration(it.resources.configuration, mode))
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                    inv.expiredDialogShown && inv.expiredOnLaunch.isEmpty() && vm.settings.value.consentLoaded &&
                    I18n.lang == Lang.ZH
            }
            // Real startup already settled. Replace only test Activity content with the
            // actual production footer and controlled pure inputs. Never mutate VM state.
            val before = snapshot()
            val decision = mutableStateOf(LaunchExpiryDecision.PENDING)
            var callbackCount = 0
            scenario.onActivity { activity ->
                activity.setContent {
                    InventoryTheme {
                        Column(Modifier.fillMaxSize()) {
                            Spacer(Modifier.weight(1f))
                            InventoryReviewFooter(decision.value, false,
                                onRestock = { callbackCount++ }, onExpiry = { callbackCount++ },
                                onAdd = { callbackCount++ })
                        }
                    }
                }
            }
            for (zh in listOf(true, false)) {
                for (state in listOf(LaunchExpiryDecision.PENDING, LaunchExpiryDecision.UNAVAILABLE)) {
                    scenario.onActivity {
                        check(exactConfiguration(it.resources.configuration, mode))
                        I18n.set(if (zh) Lang.ZH else Lang.EN)
                        decision.value = state
                    }
                    compose.waitForIdle()
                    val pending = state == LaunchExpiryDecision.PENDING
                    val rLabel = if (zh) {
                        if (pending) "过期检查中" else "过期检查失败"
                    } else if (pending) "Expiry check…" else "Expiry failed"
                    val eLabel = if (zh) "临期" else "Expiry"
                    val rReason = if (zh) {
                        if (pending) "补货清单：正在检查过期商品，暂不可用。" else "补货清单：过期检查未完成，本次不可用。"
                    } else if (pending) "Restock needs: checking expired items; temporarily unavailable."
                        else "Restock needs: the expiry check did not complete; unavailable this session."
                    val eReason = if (zh) {
                        if (pending) "临期清单：正在检查过期商品，暂不可用。" else "临期清单：过期检查未完成，本次不可用。"
                    } else if (pending) "Expiry review: checking expired items; temporarily unavailable."
                        else "Expiry review: the startup expiry check did not complete; unavailable this session."
                    val restock = compose.onNodeWithTag("restock.open").assertIsNotEnabled().assertTextEquals(rLabel)
                    val expiry = compose.onNodeWithTag("expiry.review.open").assertIsNotEnabled().assertTextEquals(eLabel)
                    restock.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, rReason))
                    expiry.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, eReason))
                    val rb = visibleBounds(restock, "disabled Restock", 48f)
                    val eb = visibleBounds(expiry, "disabled Expiry", 48f)
                    val add = compose.onNode(hasContentDescription(if (zh) "入库" else "Add Stock") and hasClickAction()).assertIsEnabled()
                    val ab = visibleBounds(add, "untouched Add", 56f)
                    disjoint(rb, eb, "disabled review entries")
                    disjoint(rb, ab, "Restock/Add")
                    disjoint(eb, ab, "Expiry/Add")
                    assertTrue(rb.right <= ab.left && eb.right <= ab.left)
                    val ad = add.getUnclippedBoundsInRoot()
                    val root = compose.onRoot().getUnclippedBoundsInRoot()
                    assertTrue(abs((ad.right.value - ad.left.value) - 56f) <= 1f)
                    assertTrue(abs((ad.bottom.value - ad.top.value) - 56f) <= 1f)
                    assertTrue(abs(root.right.value - ad.right.value - 16f) <= 1f)
                    fullText(compose.onNode(hasText(rLabel) and hasAnyAncestor(hasTestTag("restock.open")), useUnmergedTree = true), "disabled Restock label", rLabel)
                    fullText(compose.onNode(hasText(eLabel) and hasAnyAncestor(hasTestTag("expiry.review.open")), useUnmergedTree = true), "disabled Expiry label", eLabel)
                    restock.performTouchInput { click(center) }
                    expiry.performTouchInput { click(center) }
                    compose.runOnIdle { assertEquals(0, callbackCount) }
                    compose.onAllNodes(isDialog()).assertCountEquals(0)
                    assertEquals(LaunchExpiryDecision.RESOLVED, vm.inventory.value.launchExpiryDecision)
                }
            }
            assertArrayEquals("controlled footer geometry must not write DB", before, snapshot())
        }
    }
}
