package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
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
class ExpiryReviewUnavailableUiTest {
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

    @Test fun expiryReviewCapUnsupportedAndEmptyNoPartial() {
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
                    lowThreshold = 0.0, categoryId = null, createdAt = at, updatedAt = at,
                    expiryEnabled = true, productionDate = at, shelfLifeDays = 30)) }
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
                        "SELECT COUNT(*) FROM item WHERE deleted_at IS NULL AND NOT (typeof(expiry_enabled)='integer' AND expiry_enabled=0) AND NOT (typeof(quantity) IN ('integer','real') AND quantity=0)"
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
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("expiry.review.refresh").fetchSemanticsNodes().size == 1 }
                compose.onNodeWithTag("expiry.review.list").performScrollToNode(hasTestTag(tag))
                compose.onNodeWithTag(tag).assertTextEquals(expected).assertIsDisplayed()
                compose.onAllNodesWithTag("expiry.review.ready").assertCountEquals(0)
                if (tag != "expiry.review.empty") compose.onAllNodesWithTag("expiry.review.empty").assertCountEquals(0)
                compose.onAllNodes(hasTestTag("expiry.review.item.${ids.first()}")).assertCountEquals(0)
                visibleBounds(compose.onNodeWithTag("expiry.review.refresh"), "refresh", 48f)
                visibleBounds(compose.onNodeWithTag("expiry.review.close"), "close", 48f)
            }
            // Traverse the actual lazy viewport from index zero to physical end.
            // Each scroll must retain at least one visible tagged child, preventing
            // a skipped middle viewport from hiding stale/partial rows.
            fun entireList(expectedTerminalTags: Set<String>) {
                val listTag = "expiry.review.list"
                val list = compose.onNodeWithTag(listTag)
                val expected = (setOf("scope", "eligibility", "invalid", "window", "safety", "preview") +
                    expectedTerminalTags).map { "expiry.review.$it" }.toSet()
                val seen = mutableSetOf<String>()
                val childMatcher = hasAnyAncestor(hasTestTag(listTag)) and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.TestTag)
                fun visibleTags(): Set<String> {
                    val view = list.fetchSemanticsNode().boundsInRoot
                    val nodes = compose.onAllNodes(childMatcher, useUnmergedTree = true).fetchSemanticsNodes()
                    val visible = nodes.filter {
                        val b = it.boundsInRoot
                        b.width > 0f && b.height > 0f && b.left < view.right &&
                            b.right > view.left && b.top < view.bottom && b.bottom > view.top
                    }.map { it.config[SemanticsProperties.TestTag] }
                    assertTrue("no duplicate visible data tags", visible.size == visible.toSet().size)
                    assertTrue("unexpected stale/partial/empty data tag", visible.all { it in expected })
                    assertTrue("viewport must expose tagged content", visible.isNotEmpty())
                    seen += visible
                    return visible.toSet()
                }
                fun position(): Pair<Float, Float> {
                    val axis = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                    val value = axis.value()
                    val max = axis.maxValue()
                    assertTrue("valid scroll axis", value.isFinite() && max.isFinite() &&
                        value >= 0f && max >= value)
                    return value to max
                }
                list.performScrollToIndex(0)
                compose.waitForIdle()
                var p = position()
                assertEquals("actual list begins at index zero", 0f, p.first, 0.00001f)
                var previous = visibleTags()
                var reachedEnd = p.first == p.second
                repeat(64) {
                    if (!reachedEnd) {
                        list.performTouchInput {
                            swipe(Offset(center.x, height * 0.75f), Offset(center.x, height * 0.45f), 700L)
                        }
                        compose.waitForIdle()
                        val next = position()
                        assertTrue("forward scroll must advance", next.first > p.first)
                        val current = visibleTags()
                        assertTrue("adjacent visible viewports must overlap", previous.intersect(current).isNotEmpty())
                        previous = current
                        p = next
                        reachedEnd = p.first == p.second
                    }
                }
                assertTrue("bounded physical traversal must reach end", reachedEnd)
                assertEquals("all and only exact scope + terminal tags", expected, seen)
            }
            fun close() {
                touch("expiry.review.close")
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("expiry.review.dialog").fetchSemanticsNodes().isEmpty() }
            }
            fun detail(tag: String, expected: String) {
                compose.onNodeWithTag("expiry.review.list").performScrollToNode(hasTestTag(tag))
                compose.onNodeWithTag(tag).assertTextEquals(expected).assertIsDisplayed()
            }
            fun language(zh: Boolean) {
                if (zh == (I18n.lang == Lang.ZH)) return
                val button = compose.onNodeWithText(if (zh) "中文" else "EN")
                visibleBounds(button.assertIsEnabled().assertHasClickAction(), "language")
                button.performTouchInput { click(center) }
                compose.waitUntil(10_000) { (I18n.lang == Lang.ZH) == zh }
            }
            val capBefore = snapshot()
            for (zh in listOf(true, false)) {
                language(zh)
                touch("expiry.review.open")
                terminal("expiry.review.unavailable", if (zh) "无法完整显示临期清单。" else "Complete expiry review unavailable.")
                detail("expiry.review.cap", if (zh) "未删除的待检查候选记录超过 500 条。" else "More than 500 non-deleted candidate records.")
                detail("expiry.review.cap.scope1", if (zh) "候选包含启用保质期或启用状态异常、且库存非零或数量异常的记录。" else "Candidates have enabled or invalid expiry settings and nonzero or invalid quantity.")
                detail("expiry.review.cap.scope2", if (zh) "包含尚未临期的候选；并非有 500 条临期记录。" else "Includes future candidates; this is not a count of 500 due records.")
                entireList(setOf("unavailable", "cap", "cap.scope1", "cap.scope2"))
                close()
                assertArrayEquals(capBefore, snapshot())
            }

            // Deliberate fixture-only state change: every inserted ID is owned.
            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    for (id in ids) db.openHelper.writableDatabase.execSQL(
                        "UPDATE item SET expiry_enabled=0 WHERE id=?", arrayOf(id))
                }
            }
            val emptyBefore = snapshot()
            for (zh in listOf(false, true)) {
                language(zh)
                touch("expiry.review.open")
                terminal("expiry.review.empty", if (zh) "本次完整检查未发现符合清单条件且在时间范围内的记录。" else "This complete check found no eligible records in the time window.")
                entireList(setOf("empty", "asof"))
                close()
                assertArrayEquals(emptyBefore, snapshot())
            }

            val invalid = ids.last()
            val validDue = ids.first()
            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    // Valid due row precedes malformed future row: partial results would be wrong.
                    sql.execSQL("UPDATE item SET expiry_enabled=1, production_date=? WHERE id=?",
                        arrayOf(at - 29L * 86_400_000L, validDue))
                    sql.execSQL("UPDATE item SET expiry_enabled=1, quantity=? WHERE id=?", arrayOf(0.001, invalid))
                }
            }
            val anomalyBefore = snapshot()
            for (zh in listOf(true, false)) {
                language(zh)
                touch("expiry.review.open")
                terminal("expiry.review.unavailable", if (zh) "无法完整显示临期清单。" else "Complete expiry review unavailable.")
                detail("expiry.review.unsupported", if (zh) "候选记录有异常或无法识别的数据。" else "Candidate records contain unsupported or invalid data.")
                entireList(setOf("unavailable", "unsupported"))
                close()
                assertArrayEquals("malformed candidate read changed data", anomalyBefore, snapshot())
            }
            runBlocking(Dispatchers.IO) {
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.query("SELECT typeof(quantity), quantity=? FROM item WHERE id=?", arrayOf(0.001, invalid)).use { c ->
                        check(c.moveToFirst()); assertEquals("real", c.getString(0)); assertEquals(1L, c.getLong(1))
                        assertFalse(c.moveToNext())
                    }
                    sql.execSQL("UPDATE item SET expiry_enabled=0, quantity=10 WHERE id=?", arrayOf(invalid))
                    sql.execSQL("UPDATE item SET expiry_enabled=0, production_date=? WHERE id=?", arrayOf(at, validDue))
                }
            }
            assertArrayEquals("restored synthetic anomaly or UI changed other rows", emptyBefore, snapshot())
        }
    }
}
