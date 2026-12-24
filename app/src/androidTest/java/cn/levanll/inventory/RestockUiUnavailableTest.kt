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
import cn.levanll.inventory.data.entity.ItemEntity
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
class RestockUiUnavailableTest {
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

    @Test fun restockCapUnsupportedAndEmptyNoPartial() {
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
        val ids = runBlocking(Dispatchers.IO) {
            db.withTransaction {
                (1..501).map { n -> db.itemDao().insert(ItemEntity(
                    name = "QA Cap $n", spec = "", unit = "件", quantity = 10.0,
                    lowThreshold = 1.0, categoryId = null, createdAt = at, updatedAt = at)) }
            }
        }
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-restock-cap", at) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(20_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                    inv.expiredDialogShown && inv.expiredOnLaunch.isEmpty() && vm.settings.value.consentLoaded && I18n.lang == Lang.ZH
            }
            // Check exact configured candidate count after app startup.
            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    db.openHelper.readableDatabase.query(
                        "SELECT COUNT(*) FROM item WHERE deleted_at IS NULL AND NOT (typeof(low_threshold) IN ('integer','real') AND low_threshold=0)"
                    ).use { c ->
                        check(c.moveToFirst()); assertEquals(501L, c.getLong(0)); assertFalse(c.moveToNext())
                    }
                }
            }
            fun touch(tag: String) {
                val node = compose.onNodeWithTag(tag)
                visibleBounds(node.assertHasClickAction().assertIsEnabled(), tag)
                node.performTouchInput { click(center) }
            }
            fun terminal(tag: String, expected: String) {
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("restock.refresh").fetchSemanticsNodes().size == 1 }
                compose.onNodeWithTag("restock.list").performScrollToNode(hasTestTag(tag))
                compose.onNodeWithTag(tag).assertTextEquals(expected).assertIsDisplayed()
                compose.onAllNodesWithTag("restock.ready").assertCountEquals(0)
                if (tag != "restock.empty") compose.onAllNodesWithTag("restock.empty").assertCountEquals(0)
                compose.onAllNodes(hasTestTag("restock.item.${ids.first()}")).assertCountEquals(0)
                visibleBounds(compose.onNodeWithTag("restock.refresh"), "refresh", 48f)
                visibleBounds(compose.onNodeWithTag("restock.close"), "close", 48f)
            }
            fun close() {
                touch("restock.close")
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("restock.dialog").fetchSemanticsNodes().isEmpty() }
            }
            val capBefore = snapshot()
            touch("restock.open")
            terminal("restock.unavailable", "未删除且配置了阈值或阈值异常的记录超过 500 条。无法完整显示清单。")
            close()
            assertArrayEquals(capBefore, snapshot())

            // Deliberate fixture-only state change: every inserted ID is owned.
            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    for (id in ids) db.openHelper.writableDatabase.execSQL(
                        "UPDATE item SET low_threshold=0 WHERE id=?", arrayOf(id))
                }
            }
            val emptyBefore = snapshot()
            touch("restock.open")
            terminal("restock.empty", "没有商品处于已设置阈值或以下。")
            close()
            assertArrayEquals(emptyBefore, snapshot())

            val invalid = ids.last()
            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL(
                        "UPDATE item SET low_threshold=? WHERE id=?", arrayOf(0.001, invalid))
                }
            }
            touch("restock.open")
            terminal("restock.unavailable", "现有库存数据超限或无法识别。无法完整显示清单。")
            close()
            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.query("SELECT typeof(low_threshold), low_threshold=? FROM item WHERE id=?", arrayOf(0.001, invalid)).use { c ->
                        check(c.moveToFirst()); assertEquals("real", c.getString(0)); assertEquals(1L, c.getLong(1))
                        assertFalse(c.moveToNext())
                    }
                    sql.execSQL("UPDATE item SET low_threshold=0 WHERE id=?", arrayOf(invalid))
                }
            }
            assertArrayEquals("restored synthetic anomaly or UI changed other rows", emptyBefore, snapshot())
        }
    }
}
