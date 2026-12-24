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
import cn.levanll.inventory.data.entity.ItemEntity
import androidx.room.withTransaction
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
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
class ExpiryReviewGlobalUiTest {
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

    @Test fun expiryReviewGlobalAcrossPaginationAndFilters() {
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
        val day = 86_400_000L
        data class Seeds(val due: List<Long>, val others: List<Long>, val filterId: Long, val filterCat: Long)
        val seeds = runBlocking(Dispatchers.IO) {
            val fillerCat = CategoryService(db).create(null, "QA Page Filler")
            val filterCat = CategoryService(db).create(null, "QA Filter Cat")
            db.withTransaction {
                suspend fun put(name: String, expiryOffset: Long?, qty: Double = 1.25,
                    cat: Long? = null, deleted: Boolean = false): Long = db.itemDao().insert(ItemEntity(
                    name = name, spec = "fixture", unit = "件", quantity = qty, categoryId = cat,
                    expiryEnabled = expiryOffset != null,
                    productionDate = expiryOffset?.let { at + it - 20 * day },
                    shelfLifeDays = expiryOffset?.let { 20 },
                    createdAt = at, updatedAt = at, deletedAt = if (deleted) at else null))
                val urgent = put("QA Duplicate", 2 * day + day / 2)
                val urgentTie = put("QA Duplicate", 2 * day + day / 2)
                val soon = put("QA Soon", 6 * day + day / 2)
                val outside = put("QA Filter Only", 9 * day + day / 2, cat = filterCat)
                val zero = put("QA Zero", 2 * day, qty = 0.0)
                val deleted = put("QA Deleted", 2 * day, deleted = true)
                val disabled = put("QA Disabled", null)
                repeat(102) { put("QA Page Filler $it", null, cat = fillerCat) }
                Seeds(listOf(urgent, urgentTie, soon), listOf(outside, zero, deleted, disabled), outside, filterCat)
            }
        }
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-expiry-filter", at) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                    inv.expiredDialogShown && inv.expiredOnLaunch.isEmpty() &&
                    vm.settings.value.consentLoaded && I18n.lang == Lang.ZH
            }
            val first = vm.inventory.value.items
            assertEquals("first owned production page", 100, first.size)
            assertTrue("due records lie beyond page 1", first.none { it.id in seeds.due })
            var before = snapshot()
            fun touch(node: SemanticsNodeInteraction, label: String) {
                visibleBounds(node.assertHasClickAction().assertIsEnabled(), label)
                node.performTouchInput { click(center) }
            }
            fun waitTag(tag: String) = compose.waitUntil(15_000) {
                compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
            }
            fun open() {
                touch(compose.onNodeWithTag("expiry.review.open"), "Expiry")
                waitTag("expiry.review.refresh")
                compose.onAllNodes(isDialog()).assertCountEquals(1)
                compose.onAllNodesWithTag("restock.dialog").assertCountEquals(0)
            }
            fun close() {
                touch(compose.onNodeWithTag("expiry.review.close"), "Close")
                compose.waitUntil(10_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            }
            fun result(zh: Boolean, expired: Long?) {
                val list = compose.onNodeWithTag("expiry.review.list")
                fun text(tag: String, expected: String) {
                    val full = "expiry.review.$tag"
                    list.performScrollToNode(hasTestTag(full))
                    compose.onNodeWithTag(full).assertTextEquals(expected).assertIsDisplayed()
                }
                val order = listOfNotNull(expired) + seeds.due
                text("ready", if (zh) "共 ${order.size} 条记录" else "${order.size} records")
                order.forEachIndexed { index, id ->
                    text("item.$id", if (zh) "第 ${index + 1} 条 · 编号 $id" else "Record ${index + 1} · ID $id")
                    text("name.$id", when (id) {
                        expired -> "QA Expired after launch"
                        seeds.due[2] -> "QA Soon"
                        else -> "QA Duplicate"
                    })
                    text("band.$id", when (id) {
                        expired -> if (zh) "已过期" else "Expired"
                        seeds.due[2] -> if (zh) "临期（4–7 个整天）" else "Expiring soon (4–7 whole days left)"
                        else -> if (zh) "紧急临期（不超过 3 个整天）" else "Urgent (3 or fewer whole days left)"
                    })
                    text("timing.$id", when (id) {
                        expired -> if (zh) "已过期 2 个整天" else "Expired 2 whole days ago"
                        seeds.due[2] -> if (zh) "剩余 6 个整天" else "6 whole days left"
                        else -> if (zh) "剩余 2 个整天" else "2 whole days left"
                    })
                    text("quantity.$id", if (zh) "账面库存：1.25" else "Recorded stock: 1.25")
                    text("unit.$id", if (zh) "件" else "pcs")
                }
                // Exact count plus every expected ID and ordinal, not absence inference from offscreen nodes.
            }
            // First open is unfiltered with due IDs beyond page 1.
            open()
            result(true, null)
            close()
            assertArrayEquals(before, snapshot())
            // Actual same-session shared modal switching in both directions.
            touch(compose.onNodeWithTag("restock.open"), "Restock after Expiry")
            waitTag("restock.refresh")
            compose.onAllNodes(isDialog()).assertCountEquals(1)
            compose.onAllNodesWithTag("expiry.review.dialog").assertCountEquals(0)
            compose.onNodeWithTag("restock.list").performScrollToNode(hasTestTag("restock.empty"))
            compose.onNodeWithTag("restock.empty").assertTextEquals("没有商品处于已设置阈值或以下。")
            touch(compose.onNodeWithTag("restock.close"), "Close Restock")
            compose.waitUntil(10_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            open()
            result(true, null)
            close()
            assertArrayEquals("same-session switching must not mutate DB", before, snapshot())
            scenario.onActivity { vm.setKeyword("QA Filter Only") }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.keyword == "QA Filter Only" &&
                    inv.items.map { it.id } == listOf(seeds.filterId)
            }
            compose.onNodeWithTag("physical-count.entry.${seeds.filterId}").assertIsDisplayed()
            open()
            result(true, null)
            assertArrayEquals(before, snapshot())
            val preWriter = RecoverySnapshotDecoderV1.decode(before)
            val expired = runBlocking(Dispatchers.IO) {
                db.itemDao().insert(ItemEntity(name = "QA Expired after launch", spec = "fixture", unit = "件",
                    quantity = 1.25, expiryEnabled = true, productionDate = at - 22 * day - day / 2,
                    shelfLifeDays = 20, createdAt = at, updatedAt = at))
            }
            before = snapshot()
            val postWriter = RecoverySnapshotDecoderV1.decode(before)
            val new = postWriter.items.single { it.id == expired }
            assertEquals(preWriter.sequences.item + 1, expired)
            assertEquals("QA Expired after launch", new.name)
            assertEquals(1.25, new.quantity, 0.0)
            assertEquals(preWriter.copy(items = (preWriter.items + new).sortedBy { it.id },
                sequences = preWriter.sequences.copy(item = expired)), postWriter)
            result(true, null) // old snapshot until manual refresh
            touch(compose.onNodeWithTag("expiry.review.refresh"), "Refresh")
            waitTag("expiry.review.refresh")
            result(true, expired)
            close()
            assertArrayEquals(before, snapshot())
            scenario.onActivity { vm.setKeyword(""); vm.setCategory(seeds.filterCat) }
            compose.waitUntil(15_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && inv.selectedCat == seeds.filterCat &&
                    inv.keyword.isEmpty() && inv.items.map { it.id } == listOf(seeds.filterId)
            }
            touch(compose.onNodeWithText("EN"), "language")
            compose.waitUntil(10_000) { I18n.lang == Lang.EN }
            compose.onNodeWithTag("physical-count.entry.${seeds.filterId}").assertIsDisplayed()
            open()
            result(false, expired)
            close()
            assertArrayEquals("Expiry review mutated synthetic DB", before, snapshot())
        }
    }
}
