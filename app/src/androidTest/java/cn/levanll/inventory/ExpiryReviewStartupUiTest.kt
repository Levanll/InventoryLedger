package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.domain.startOfDay
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.domain.recovery.RecoverySnapshotV1
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.LaunchExpiryDecision
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** QA only: deterministic EARLY pending gate; never a late expiry-query timing claim. */
@OptIn(ExperimentalTestApi::class)
class ExpiryReviewStartupUiTest {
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

    private fun fullText(node: SemanticsNodeInteraction, expected: String) {
        node.assertTextEquals(expected)
        visibleBounds(node, expected)
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            assertTrue("$expected text layout unavailable", action(layouts))
        }
        assertEquals("$expected one actual layout", 1, layouts.size)
        val layout = layouts.single()
        assertEquals("$expected actual laid-out text", expected, layout.layoutInput.text.text)
        assertFalse("$expected horizontal text overflow", layout.didOverflowWidth)
        assertFalse("$expected vertical text overflow", layout.didOverflowHeight)
        assertFalse("$expected text overflow", layout.hasVisualOverflow)
        assertTrue("$expected no line layout", layout.lineCount > 0)
        assertFalse("$expected text ellipsized", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
    }

    private data class SeedCategory(val path: String, val sort: Int, val depth: Int)
    private data class SeedRule(val token: String, val path: String, val weight: Double)
    // Expanded independently from pinned AppDatabase SeedData, not computed from running product.
    private val categories = listOf(
        SeedCategory("服装", 10, 1),
        SeedCategory("服装/上装", 11, 2),
        SeedCategory("服装/上装/T恤", 111, 3),
        SeedCategory("服装/上装/衬衫", 112, 3),
        SeedCategory("服装/上装/卫衣", 113, 3),
        SeedCategory("服装/上装/外套", 114, 3),
        SeedCategory("服装/下装", 12, 2),
        SeedCategory("服装/下装/裤装", 121, 3),
        SeedCategory("服装/下装/裙装", 122, 3),
        SeedCategory("服装/鞋靴", 13, 2),
        SeedCategory("服装/鞋靴/运动鞋", 131, 3),
        SeedCategory("服装/鞋靴/皮鞋", 132, 3),
        SeedCategory("服装/鞋靴/拖鞋", 133, 3),
        SeedCategory("服装/配饰", 14, 2),
        SeedCategory("服装/配饰/帽子", 141, 3),
        SeedCategory("服装/配饰/袜类", 142, 3),
        SeedCategory("食品", 20, 1),
        SeedCategory("食品/生鲜", 21, 2),
        SeedCategory("食品/生鲜/蔬菜", 211, 3),
        SeedCategory("食品/生鲜/水果", 212, 3),
        SeedCategory("食品/生鲜/肉禽蛋", 213, 3),
        SeedCategory("食品/生鲜/乳制品", 214, 3),
        SeedCategory("食品/零食", 22, 2),
        SeedCategory("食品/零食/膨化", 221, 3),
        SeedCategory("食品/零食/饼干糕点", 222, 3),
        SeedCategory("食品/零食/坚果糖果", 223, 3),
        SeedCategory("食品/饮料", 23, 2),
        SeedCategory("食品/饮料/碳酸", 231, 3),
        SeedCategory("食品/饮料/果汁", 232, 3),
        SeedCategory("食品/饮料/茶咖", 233, 3),
        SeedCategory("食品/调味", 24, 2),
        SeedCategory("食品/调味/酱料", 241, 3),
        SeedCategory("食品/调味/粮油", 242, 3),
        SeedCategory("食品/主食", 25, 2),
        SeedCategory("食品/主食/米面", 251, 3),
        SeedCategory("食品/主食/速食", 252, 3),
        SeedCategory("美妆个护", 30, 1),
        SeedCategory("美妆个护/护肤", 31, 2),
        SeedCategory("美妆个护/护肤/精华", 311, 3),
        SeedCategory("美妆个护/护肤/面霜", 312, 3),
        SeedCategory("美妆个护/护肤/面膜", 313, 3),
        SeedCategory("美妆个护/护肤/洁面", 314, 3),
        SeedCategory("美妆个护/护肤/水乳", 315, 3),
        SeedCategory("美妆个护/彩妆", 32, 2),
        SeedCategory("美妆个护/彩妆/口红", 321, 3),
        SeedCategory("美妆个护/彩妆/底妆", 322, 3),
        SeedCategory("美妆个护/彩妆/眼妆", 323, 3),
        SeedCategory("美妆个护/洗护", 33, 2),
        SeedCategory("美妆个护/洗护/洗发", 331, 3),
        SeedCategory("美妆个护/洗护/沐浴", 332, 3),
        SeedCategory("美妆个护/洗护/口腔", 333, 3),
        SeedCategory("美妆个护/香氛", 34, 2),
        SeedCategory("美妆个护/香氛/香水", 341, 3),
        SeedCategory("美妆个护/香氛/香膏", 342, 3),
        SeedCategory("日用家居", 40, 1),
        SeedCategory("日用家居/清洁", 41, 2),
        SeedCategory("日用家居/清洁/衣物清洁", 411, 3),
        SeedCategory("日用家居/清洁/厨卫清洁", 412, 3),
        SeedCategory("日用家居/纸品", 42, 2),
        SeedCategory("日用家居/纸品/抽纸", 421, 3),
        SeedCategory("日用家居/纸品/卷纸", 422, 3),
        SeedCategory("日用家居/收纳", 43, 2),
        SeedCategory("日用家居/收纳/收纳箱", 431, 3),
        SeedCategory("日用家居/收纳/收纳袋", 432, 3),
        SeedCategory("数码配件", 50, 1),
        SeedCategory("数码配件/线材", 51, 2),
        SeedCategory("数码配件/线材/数据线", 511, 3),
        SeedCategory("数码配件/线材/转接头", 512, 3),
        SeedCategory("数码配件/充电", 52, 2),
        SeedCategory("数码配件/充电/充电器", 521, 3),
        SeedCategory("数码配件/充电/移动电源", 522, 3),
        SeedCategory("药品保健", 60, 1),
        SeedCategory("药品保健/常备药", 61, 2),
        SeedCategory("药品保健/常备药/感冒药", 611, 3),
        SeedCategory("药品保健/常备药/肠胃药", 612, 3),
        SeedCategory("药品保健/常备药/外用药", 613, 3),
        SeedCategory("药品保健/保健品", 62, 2),
        SeedCategory("药品保健/保健品/维生素", 621, 3),
        SeedCategory("药品保健/保健品/营养品", 622, 3),
        SeedCategory("未分类", 999, 1)
    )
    private val rules = listOf(
        SeedRule("T恤", "服装/上装/T恤", 1.0),
        SeedRule("t恤", "服装/上装/T恤", 1.0),
        SeedRule("短袖", "服装/上装/T恤", 1.0),
        SeedRule("衬衫", "服装/上装/衬衫", 1.0),
        SeedRule("卫衣", "服装/上装/卫衣", 1.0),
        SeedRule("毛衣", "服装/上装", 1.0),
        SeedRule("外套", "服装/上装/外套", 1.0),
        SeedRule("夹克", "服装/上装/外套", 1.0),
        SeedRule("羽绒服", "服装/上装/外套", 1.0),
        SeedRule("裤", "服装/下装/裤装", 0.8),
        SeedRule("牛仔裤", "服装/下装/裤装", 1.0),
        SeedRule("裙", "服装/下装/裙装", 0.8),
        SeedRule("运动鞋", "服装/鞋靴/运动鞋", 1.0),
        SeedRule("跑鞋", "服装/鞋靴/运动鞋", 1.0),
        SeedRule("皮鞋", "服装/鞋靴/皮鞋", 1.0),
        SeedRule("拖鞋", "服装/鞋靴/拖鞋", 1.0),
        SeedRule("帽", "服装/配饰/帽子", 0.9),
        SeedRule("袜", "服装/配饰/袜类", 0.9),
        SeedRule("牛奶", "食品/生鲜/乳制品", 1.0),
        SeedRule("酸奶", "食品/生鲜/乳制品", 1.0),
        SeedRule("鸡蛋", "食品/生鲜/肉禽蛋", 1.0),
        SeedRule("蔬菜", "食品/生鲜/蔬菜", 0.9),
        SeedRule("水果", "食品/生鲜/水果", 0.9),
        SeedRule("苹果", "食品/生鲜/水果", 0.9),
        SeedRule("香蕉", "食品/生鲜/水果", 0.9),
        SeedRule("薯片", "食品/零食/膨化", 1.0),
        SeedRule("饼干", "食品/零食/饼干糕点", 1.0),
        SeedRule("面包", "食品/零食/饼干糕点", 1.0),
        SeedRule("巧克力", "食品/零食/坚果糖果", 1.0),
        SeedRule("坚果", "食品/零食/坚果糖果", 1.0),
        SeedRule("糖", "食品/零食/坚果糖果", 0.5),
        SeedRule("可乐", "食品/饮料/碳酸", 1.0),
        SeedRule("汽水", "食品/饮料/碳酸", 1.0),
        SeedRule("果汁", "食品/饮料/果汁", 1.0),
        SeedRule("咖啡", "食品/饮料/茶咖", 1.0),
        SeedRule("茶", "食品/饮料/茶咖", 0.7),
        SeedRule("酱油", "食品/调味/酱料", 1.0),
        SeedRule("醋", "食品/调味/酱料", 1.0),
        SeedRule("食用油", "食品/调味/粮油", 1.0),
        SeedRule("盐", "食品/调味/粮油", 0.9),
        SeedRule("米", "食品/主食/米面", 0.7),
        SeedRule("面粉", "食品/主食/米面", 1.0),
        SeedRule("面条", "食品/主食/米面", 1.0),
        SeedRule("方便面", "食品/主食/速食", 1.0),
        SeedRule("精华", "美妆个护/护肤/精华", 1.0),
        SeedRule("面霜", "美妆个护/护肤/面霜", 1.0),
        SeedRule("乳液", "美妆个护/护肤/水乳", 1.0),
        SeedRule("爽肤水", "美妆个护/护肤/水乳", 1.0),
        SeedRule("面膜", "美妆个护/护肤/面膜", 1.0),
        SeedRule("洗面奶", "美妆个护/护肤/洁面", 1.0),
        SeedRule("洁面", "美妆个护/护肤/洁面", 1.0),
        SeedRule("口红", "美妆个护/彩妆/口红", 1.0),
        SeedRule("唇釉", "美妆个护/彩妆/口红", 1.0),
        SeedRule("粉底", "美妆个护/彩妆/底妆", 1.0),
        SeedRule("气垫", "美妆个护/彩妆/底妆", 1.0),
        SeedRule("眼影", "美妆个护/彩妆/眼妆", 1.0),
        SeedRule("睫毛膏", "美妆个护/彩妆/眼妆", 1.0),
        SeedRule("洗发水", "美妆个护/洗护/洗发", 1.0),
        SeedRule("护发素", "美妆个护/洗护/洗发", 1.0),
        SeedRule("沐浴露", "美妆个护/洗护/沐浴", 1.0),
        SeedRule("牙膏", "美妆个护/洗护/口腔", 1.0),
        SeedRule("香水", "美妆个护/香氛/香水", 1.0),
        SeedRule("洗衣液", "日用家居/清洁/衣物清洁", 1.0),
        SeedRule("柔顺剂", "日用家居/清洁/衣物清洁", 1.0),
        SeedRule("洗洁精", "日用家居/清洁/厨卫清洁", 1.0),
        SeedRule("抽纸", "日用家居/纸品/抽纸", 1.0),
        SeedRule("卷纸", "日用家居/纸品/卷纸", 1.0),
        SeedRule("卫生纸", "日用家居/纸品", 0.9),
        SeedRule("收纳箱", "日用家居/收纳/收纳箱", 1.0),
        SeedRule("收纳袋", "日用家居/收纳/收纳袋", 1.0),
        SeedRule("数据线", "数码配件/线材/数据线", 1.0),
        SeedRule("充电线", "数码配件/线材/数据线", 1.0),
        SeedRule("转接头", "数码配件/线材/转接头", 1.0),
        SeedRule("充电器", "数码配件/充电/充电器", 1.0),
        SeedRule("移动电源", "数码配件/充电/移动电源", 1.0),
        SeedRule("充电宝", "数码配件/充电/移动电源", 1.0),
        SeedRule("感冒药", "药品保健/常备药/感冒药", 1.0),
        SeedRule("退烧药", "药品保健/常备药/感冒药", 1.0),
        SeedRule("肠胃药", "药品保健/常备药/肠胃药", 1.0),
        SeedRule("创可贴", "药品保健/常备药/外用药", 1.0),
        SeedRule("碘伏", "药品保健/常备药/外用药", 1.0),
        SeedRule("维生素", "药品保健/保健品/维生素", 1.0),
        SeedRule("钙片", "药品保健/保健品/营养品", 1.0)
    )

    private fun verifyExactSeed(before: RecoverySnapshotV1, after: RecoverySnapshotV1, from: Long, until: Long) {
        assertEquals(80, categories.size)
        assertEquals(83, rules.size)
        assertEquals(80, categories.map { it.path }.toSet().size)
        assertEquals(83, rules.map { it.token }.toSet().size)
        assertEquals(before.items, after.items)
        assertEquals(before.records, after.records)
        assertEquals(before.barcodes, after.barcodes)
        val newCats = after.categories.filter { candidate -> before.categories.none { it.id == candidate.id } }
        val newRules = after.rules.filter { candidate -> before.rules.none { it.id == candidate.id } }
        assertEquals(80, newCats.size)
        assertEquals(83, newRules.size)
        val seedMemo = after.memos.single { it.key == "seed_version" }
        assertEquals("2", seedMemo.value)
        assertTrue(seedMemo.updatedAt in from..until)
        val seededAt = seedMemo.updatedAt
        val byPath = mutableMapOf<String, Long>()
        categories.forEachIndexed { index, expected ->
            val id = before.sequences.category + index + 1
            val row = newCats.single { it.id == id }
            val parentPath = expected.path.substringBeforeLast("/", "")
            val parentId = if (parentPath.isEmpty()) null else requireNotNull(byPath[parentPath])
            assertEquals(expected.path.substringAfterLast("/"), row.name)
            assertEquals(expected.depth, row.depth)
            assertEquals(expected.sort, row.sort)
            assertEquals(parentId, row.parentId)
            assertEquals("system", row.source)
            assertNull(row.icon)
            assertEquals(seededAt, row.createdAt)
            assertNull(byPath.put(expected.path, id))
        }
        rules.forEachIndexed { index, expected ->
            val row = newRules.single { it.id == before.sequences.categoryRule + index + 1 }
            assertEquals(expected.token, row.token)
            assertEquals(requireNotNull(byPath[expected.path]), row.categoryId)
            assertEquals(expected.weight, row.weight, 0.0)
            assertEquals("system", row.source)
            assertEquals(1, row.hitCount)
            assertEquals(seededAt, row.updatedAt)
        }
        assertEquals(before.copy(
            categories = (before.categories + newCats).sortedBy { it.id },
            rules = (before.rules + newRules).sortedBy { it.id },
            memos = (before.memos + seedMemo).sortedBy { it.key },
            sequences = before.sequences.copy(category = before.sequences.category + 80,
                categoryRule = before.sequences.categoryRule + 83)
        ), after)
    }

    private enum class GateOutcome { NOT_ENTERED, HELD, RELEASED, TIMEOUT, ERROR }

    @Test fun earlyPendingDisablesBothReviewsUntilRealExpiryDismissal() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val ctx = inst.targetContext
        val mode = args.getString("responsiveGeometryMode") ?: error("Missing fixed mode")
        val virgin = ctx.getDatabasePath("inventory.db")
        val files = listOf(virgin, File(virgin.path + "-wal"), File(virgin.path + "-shm"), File(virgin.path + "-journal"))
        check(mode in setOf("normal", "stacked", "compact") && args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            ctx.packageName == "cn.levanll.inventory.next" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            exactConfiguration(ctx.resources.configuration, mode) && files.none { it.exists() })
        println("EXPIRY_REVIEW_STARTUP_START")
        val db = AppDatabase.get(ctx)
        val at = System.currentTimeMillis()
        val ids = runBlocking(Dispatchers.IO) {
            val cat = CategoryService(db).create(null, "QA Expiry Startup")
            val id = InventoryService(db).inbound(InboundInput(
                name = "QA Startup Expired", spec = "", unit = "件", qty = 1.0, categoryId = cat,
                lowThreshold = 3.0, expiryEnabled = true, productionDate = at - 10L * 86_400_000,
                shelfLifeDays = 1)).itemId
            val normal = InventoryService(db).inbound(InboundInput(
                name = "QA Startup Ordinary", spec = "", unit = "件", qty = 5.0,
                categoryId = cat, lowThreshold = 3.0)).itemId
            Triple(cat, id, normal)
        }
        fun wire() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-restock-expiry", at) }
        val before = RecoverySnapshotDecoderV1.decode(wire())
        assertEquals(listOf(ids.first), before.categories.map { it.id })
        assertEquals("QA Expiry Startup", before.categories.single().name)
        assertTrue(before.rules.isEmpty())
        assertTrue(before.barcodes.isEmpty())
        assertEquals(setOf(Constants.MEMO_LAST_UNIT, Constants.MEMO_LAST_CATEGORY), before.memos.map { it.key }.toSet())
        assertEquals("件", before.memos.single { it.key == Constants.MEMO_LAST_UNIT }.value)
        assertEquals(ids.first.toString(), before.memos.single { it.key == Constants.MEMO_LAST_CATEGORY }.value)
        assertEquals(listOf(ids.second, ids.third).sorted(), before.items.map { it.id })
        val expired = before.items.single { it.id == ids.second }
        assertTrue(expired.expiryEnabled)
        assertEquals(startOfDay(at - 10L * 86_400_000), requireNotNull(expired.productionDate))
        assertEquals(1, requireNotNull(expired.shelfLifeDays))
        assertEquals(1.0, expired.quantity, 0.0)
        assertEquals(3.0, expired.lowThreshold, 0.0)
        assertNull(expired.deletedAt)
        val ordinary = before.items.single { it.id == ids.third }
        assertEquals("QA Startup Expired", expired.name)
        assertEquals(ids.first, expired.categoryId)
        assertEquals("QA Startup Ordinary", ordinary.name)
        assertEquals(ids.first, ordinary.categoryId)
        assertEquals(5.0, ordinary.quantity, 0.0)
        assertEquals(3.0, ordinary.lowThreshold, 0.0)
        assertFalse(ordinary.expiryEnabled)
        assertNull(ordinary.productionDate)
        assertNull(ordinary.shelfLifeDays)
        assertNull(ordinary.deletedAt)
        assertEquals(2, before.records.size)
        assertEquals(before.items.map { it.id }.toSet(), before.records.map { it.itemId }.toSet())
        assertEquals(before.items.associate { it.id to it.quantity }, before.records.associate { it.itemId to it.delta })
        assertTrue(before.records.all { it.type == "IN" && it.beforeQty == 0.0 && it.afterQty == it.delta })
        assertEquals(ids.first, before.sequences.category)
        assertEquals(0L, before.sequences.categoryRule)
        assertEquals(0L, before.sequences.barcodeMemo)
        assertNull(runBlocking(Dispatchers.IO) { db.categoryDao().getMemo("seed_version") })
        println("EXPIRY_REVIEW_STARTUP_PRESEED_SNAPSHOT")
        val entered = CompletableDeferred<Long>()
        val release = CompletableDeferred<Unit>()
        val terminal = AtomicReference(GateOutcome.NOT_ENTERED)
        val releaseCount = AtomicInteger(0)
        val gateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val gate = gateScope.launch {
            try {
                db.withTransaction {
                    // This gate does not read or modify any row.
                    check(terminal.compareAndSet(GateOutcome.NOT_ENTERED, GateOutcome.HELD))
                    entered.complete(SystemClock.elapsedRealtime())
                    withTimeout(45_000) { release.await() }
                }
                check(terminal.compareAndSet(GateOutcome.HELD, GateOutcome.RELEASED))
            } catch (e: TimeoutCancellationException) {
                terminal.set(GateOutcome.TIMEOUT)
                println("EXPIRY_REVIEW_STARTUP_GATE_TIMEOUT_FAIL")
            } catch (e: Exception) {
                terminal.set(GateOutcome.ERROR)
                println("EXPIRY_REVIEW_STARTUP_GATE_ERROR_FAIL")
            }
        }
        try {
            val enteredAt = runBlocking { withTimeout(10_000) { entered.await() } }
            fun stillHeld() {
                assertEquals(GateOutcome.HELD, terminal.get())
                assertFalse(release.isCompleted)
                assertEquals(0, releaseCount.get())
                assertTrue(gate.isActive && SystemClock.elapsedRealtime() - enteredAt < 45_000)
            }
            stillHeld()
            println("EXPIRY_REVIEW_STARTUP_GATE_ENTERED")
            val startupFrom = System.currentTimeMillis()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertEquals(Lifecycle.State.RESUMED, scenario.state)
                stillHeld()
                lateinit var vm: MainViewModel
                scenario.onActivity {
                    check(exactConfiguration(it.resources.configuration, mode))
                    vm = ViewModelProvider(it)[MainViewModel::class.java]
                }
                fun noModal() {
                    compose.onAllNodesWithTag("expiry.review.dialog").assertCountEquals(0)
                    compose.onAllNodes(isDialog()).assertCountEquals(0)
                    compose.onAllNodesWithTag("restock.dialog").assertCountEquals(0)
                }
                fun pending() {
                    val current = vm.inventory.value
                    assertEquals(LaunchExpiryDecision.PENDING, current.launchExpiryDecision)
                    assertFalse(current.expiredDialogShown)
                    assertTrue(current.expiredOnLaunch.isEmpty())
                    assertEquals(Lang.ZH, I18n.lang)
                    val node = compose.onNodeWithTag("restock.open").assertIsNotEnabled()
                    node.assertTextEquals("过期检查中")
                    node.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                        "补货清单：正在检查过期商品，暂不可用。"))
                    val rb = visibleBounds(node, "disabled restock", 48f)
                    val expiry = compose.onNodeWithTag("expiry.review.open").assertIsNotEnabled()
                    expiry.assertTextEquals("临期")
                    expiry.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                        "临期清单：正在检查过期商品，暂不可用。"))
                    val eb = visibleBounds(expiry, "disabled expiry review", 48f)
                    val add = compose.onNode(hasContentDescription("入库") and hasClickAction()).assertIsEnabled()
                    val ab = visibleBounds(add, "untouched Add", 56f)
                    assertTrue(rb.right <= ab.left && eb.right <= ab.left)
                    assertTrue(rb.right <= eb.left || eb.right <= rb.left || rb.bottom <= eb.top || eb.bottom <= rb.top)
                    val addDp = add.getUnclippedBoundsInRoot()
                    val rootDp = compose.onRoot().getUnclippedBoundsInRoot()
                    assertTrue(abs((addDp.right.value - addDp.left.value) - 56f) <= 1f)
                    assertTrue(abs((addDp.bottom.value - addDp.top.value) - 56f) <= 1f)
                    assertTrue(abs(rootDp.right.value - addDp.right.value - 16f) <= 1f)
                    fullText(compose.onNode(hasText("过期检查中") and hasAnyAncestor(hasTestTag("restock.open")), useUnmergedTree = true), "过期检查中")
                    fullText(compose.onNode(hasText("临期") and hasAnyAncestor(hasTestTag("expiry.review.open")), useUnmergedTree = true), "临期")
                    noModal()
                    stillHeld()
                }
                pending()
                println("EXPIRY_REVIEW_STARTUP_ACTIVITY_RESUMED_PENDING_DISABLED_EXACT")
                compose.onNodeWithTag("restock.open").performTouchInput { click(center) }
                pending()
                compose.onNodeWithTag("expiry.review.open").performTouchInput { click(center) }
                pending()
                println("EXPIRY_REVIEW_STARTUP_DISABLED_POINTER_NO_MODAL_GATE_HELD")
                assertTrue(releaseCount.compareAndSet(0, 1))
                assertTrue(release.complete(Unit))
                runBlocking { withTimeout(10_000) { gate.join() } }
                assertEquals(GateOutcome.RELEASED, terminal.get())
                assertEquals(1, releaseCount.get())
                println("EXPIRY_REVIEW_STARTUP_GATE_RELEASED_ONCE")
                compose.waitUntil(15_000) {
                    val state = vm.inventory.value
                    state.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                        state.expiredDialogShown && state.expiredOnLaunch.map { it.id } == listOf(ids.second) &&
                        vm.settings.value.consentLoaded &&
                        compose.onAllNodes(isDialog()).fetchSemanticsNodes().size == 1
                }
                assertFalse(vm.settings.value.updateChannelAvailable)
                compose.onNode(hasText("有 1 件商品已过期") and hasAnyAncestor(isDialog())).assertIsDisplayed()
                compose.onNode(hasText("QA Startup Expired") and hasAnyAncestor(isDialog())).assertIsDisplayed()
                compose.onAllNodesWithTag("restock.dialog").assertCountEquals(0)
                println("EXPIRY_REVIEW_STARTUP_REAL_EXPIRY_MODAL_EXPECTED_ID")
                val seededBytes = wire()
                verifyExactSeed(before, RecoverySnapshotDecoderV1.decode(seededBytes), startupFrom, System.currentTimeMillis())
                println("EXPIRY_REVIEW_STARTUP_EXACT_SEED_DELTA_AND_SNAPSHOT")
                fun touch(node: SemanticsNodeInteraction, label: String) {
                    visibleBounds(node.assertHasClickAction().assertIsEnabled(), label)
                    node.performTouchInput { click(center) }
                }
                touch(compose.onNode(hasText("知道了") and hasClickAction() and hasAnyAncestor(isDialog())), "Got it only")
                compose.waitUntil(10_000) {
                    val state = vm.inventory.value
                    state.launchExpiryDecision == LaunchExpiryDecision.RESOLVED && state.expiredDialogShown &&
                        state.expiredOnLaunch.isEmpty() && compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
                }
                noModal()
                assertArrayEquals(seededBytes, wire())
                println("EXPIRY_REVIEW_STARTUP_GOT_IT_ONLY_SNAPSHOT_EQUAL")
                touch(compose.onNodeWithTag("expiry.review.open"), "Expiry review")
                fun checkResult() {
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag("expiry.review.refresh").fetchSemanticsNodes().size == 1 }
                    compose.onAllNodes(isDialog()).assertCountEquals(1)
                    val list = compose.onNodeWithTag("expiry.review.list")
                    list.performScrollToNode(hasTestTag("expiry.review.ready"))
                    compose.onNodeWithTag("expiry.review.ready").assertTextEquals("共 1 条记录")
                    list.performScrollToNode(hasTestTag("expiry.review.name.${ids.second}"))
                    compose.onNodeWithTag("expiry.review.name.${ids.second}").assertTextEquals("QA Startup Expired")
                    for ((tag, expected) in listOf("quantity" to "账面库存：1", "unit" to "件", "band" to "已过期")) {
                        list.performScrollToNode(hasTestTag("expiry.review.$tag.${ids.second}"))
                        compose.onNodeWithTag("expiry.review.$tag.${ids.second}").assertTextEquals(expected)
                    }
                    assertArrayEquals(seededBytes, wire())
                }
                checkResult()
                touch(compose.onNodeWithTag("expiry.review.refresh"), "Refresh")
                checkResult()
                touch(compose.onNodeWithTag("expiry.review.close"), "Close")
                compose.waitUntil(10_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
                noModal()
                assertArrayEquals(seededBytes, wire())
                println("EXPIRY_REVIEW_STARTUP_EXPIRY_READ_REFRESH_CLOSE_SNAPSHOT_EQUAL")
                println("EXPIRY_REVIEW_STARTUP_PASS")
            }
        } finally {
            release.complete(Unit)
            gateScope.cancel()
            runBlocking { withTimeout(10_000) { gate.join() } }
        }
    }
}
