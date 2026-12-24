package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.LaunchExpiryDecision
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.StatsDetailPhase
import cn.levanll.inventory.ui.StatsDetailTarget
import cn.levanll.inventory.ui.StatsTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import kotlin.math.abs

/** Only a virgin, owned Next API34 debug target; no production test hook. */
@OptIn(ExperimentalTestApi::class)
internal class StatsDetailUiQa(val compose: ComposeTestRule) {
    val inst = InstrumentationRegistry.getInstrumentation()
    val context = inst.targetContext
    val mode = InstrumentationRegistry.getArguments().getString("responsiveGeometryMode") ?: error("Missing fixed mode")
    val at = System.currentTimeMillis()
    val month = YearMonth.now()
    val db: AppDatabase get() = AppDatabase.get(context)
    data class Seed(val item: Long, val record: Long, val spec: String)

    fun exactConfiguration(config: Configuration): Boolean =
        config.orientation == Configuration.ORIENTATION_PORTRAIT &&
            config.fontScale.toRawBits() == (if (mode == "compact") 2f else 1f).toRawBits() &&
            config.densityDpi == 320 &&
            ((mode == "normal" && config.screenWidthDp == 400) ||
                (mode == "stacked" && config.screenWidthDp == 240) ||
                (mode == "compact" && config.screenWidthDp == 320))

    fun checkEnvironment(modes: Set<String>) {
        val path = context.getDatabasePath("inventory.db")
        check(mode in modes && InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            exactConfiguration(context.resources.configuration) &&
            listOf(path, File(path.path + "-wal"), File(path.path + "-shm"), File(path.path + "-journal")).none { it.exists() } &&
            at >= month.startMillis() && at < month.endMillis())
    }

    fun seed(spec: String, qty: Double = 2.0): Seed = runBlocking(Dispatchers.IO) {
        db.withTransaction {
            val id = db.itemDao().insert(ItemEntity(name = "QA Same", spec = spec, quantity = qty,
                createdAt = at, updatedAt = at))
            val record = db.recordDao().insert(StockRecordEntity(itemId = id, type = "IN", delta = qty,
                beforeQty = 0.0, afterQty = qty, note = "QA initial", createdAt = at))
            Seed(id, record, spec)
        }
    }

    fun seedBlobNote(seed: Seed) = runBlocking(Dispatchers.IO) {
        db.withTransaction {
            val sql = db.openHelper.writableDatabase
            val stmt = sql.compileStatement("UPDATE stock_record SET note=X'4142' WHERE id=? AND item_id=? AND note='QA initial'")
            stmt.use {
                it.bindLong(1, seed.record)
                it.bindLong(2, seed.item)
                assertEquals(1, it.executeUpdateDelete())
            }
        }
    }

    fun proveBlobReadFailure(seed: Seed) = runBlocking(Dispatchers.IO) {
        db.query(androidx.sqlite.db.SimpleSQLiteQuery(
            "SELECT typeof(note),hex(note) FROM stock_record WHERE id=? AND item_id=?",
            arrayOf(seed.record, seed.item))).use {
            assertTrue(it.moveToFirst())
            assertEquals("blob", it.getString(0))
            assertEquals("4142", it.getString(1))
            assertFalse(it.moveToNext())
        }
        var proved = false
        try {
            db.recordDao().monthDetailOfItem(seed.item, month.startMillis(), month.endMillis())
        } catch (failure: SQLiteException) {
            assertTrue("actual CursorWindow BLOB-to-string failure",
                failure.message?.contains("Unable to convert BLOB to string") == true)
            proved = true
        }
        assertTrue("real detail read must fail on exact initial synthetic note", proved)
    }

    fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-stats-detail", at) }
    fun decoded() = RecoverySnapshotDecoderV1.decode(snapshot())

    fun awaitInventory(vm: MainViewModel, ids: Set<Long> = emptySet()) {
        compose.waitUntil(20_000) {
            val inv = vm.inventory.value
            inv.ownsVisibleRows && !inv.loading && inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                inv.expiredDialogShown && inv.expiredOnLaunch.isEmpty() && ids.all { id -> inv.items.any { it.id == id } } &&
                vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable
        }
    }

    fun tab(zh: Boolean, stats: Boolean) = hasText(if (stats) {
        if (zh) "统计" else "Stats"
    } else {
        if (zh) "库存" else "Inventory"
    }) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    fun openStats(vm: MainViewModel, zh: Boolean, ids: Set<Long>) {
        val node = compose.onNode(tab(zh, true))
        touch(node, "Stats tab")
        node.assertIsSelected()
        awaitOverview(vm, ids)
    }

    fun awaitOverview(vm: MainViewModel, ids: Set<Long>, selected: YearMonth = month, tab: StatsTab = StatsTab.INVENTORY) {
        compose.waitUntil(15_000) {
            val s = vm.statsState.value
            !s.loading && !s.overviewLoadFailed && s.month == selected && s.tab == tab &&
                s.detail is StatsDetailPhase.Closed && s.rows.map { it.itemId }.toSet() == ids
        }
        assertEquals(month, YearMonth.now())
        compose.onAllNodesWithTag("stats.detail.screen").assertCountEquals(0)
    }

    private fun overviewClick(text: String) {
        val target = hasText(text) and hasClickAction()
        compose.onNode(hasScrollAction()).performScrollToNode(target)
        compose.onAllNodes(target).assertCountEquals(1)
        touch(compose.onNode(target), "history entry")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("stats.detail.screen").fetchSemanticsNodes().size == 1 }
    }

    fun monthLabel(zh: Boolean, selected: YearMonth = month): String = if (zh) "${selected.year}年${selected.month}月" else
        listOf("Jan","Feb","Mar","Apr","May","Jun","Jul","Aug","Sep","Oct","Nov","Dec")[selected.month - 1] + " " + selected.year

    fun openAll(zh: Boolean, selected: YearMonth = month) = overviewClick(if (zh) "${monthLabel(true, selected)}全部流水" else "All records in ${monthLabel(false, selected)}")
    fun openItem(seed: Seed, zh: Boolean) = overviewClick(if (zh) "QA Same（${seed.spec}）" else "QA Same (${seed.spec})")

    fun ready(vm: MainViewModel, item: Long?, records: List<Long>, selected: YearMonth = month,
        tab: StatsTab = StatsTab.INVENTORY): StatsDetailPhase.Ready {
        compose.waitUntil(15_000) { vm.statsState.value.detail is StatsDetailPhase.Ready }
        val state = vm.statsState.value.detail as StatsDetailPhase.Ready
        assertEquals(selected, state.request.month)
        assertEquals(tab, state.request.tab)
        if (item == null) assertSame(StatsDetailTarget.WholeMonth, state.request.target)
        else assertEquals(item, (state.request.target as StatsDetailTarget.Item).id)
        assertEquals(records, state.rows.map { it.id })
        compose.onNodeWithTag("stats.detail.screen").assertIsDisplayed()
        compose.onAllNodesWithTag("stats.detail.loading").assertCountEquals(0)
        compose.onAllNodesWithTag("stats.detail.unavailable").assertCountEquals(0)
        return state
    }

    fun unavailable(vm: MainViewModel, item: Long): StatsDetailPhase.Unavailable {
        compose.waitUntil(15_000) { vm.statsState.value.detail is StatsDetailPhase.Unavailable }
        val state = vm.statsState.value.detail as StatsDetailPhase.Unavailable
        assertEquals(month, state.request.month)
        assertEquals(StatsTab.INVENTORY, state.request.tab)
        assertEquals(item, (state.request.target as StatsDetailTarget.Item).id)
        assertTrue(vm.statsState.value.detailRows.isEmpty())
        compose.onAllNodesWithTag("stats.detail.loading").assertCountEquals(0)
        compose.onAllNodesWithTag("stats.detail.empty").assertCountEquals(0)
        return state
    }

    fun close(vm: MainViewModel) {
        touch(compose.onNodeWithTag("stats.detail.back"), "Back", 48f)
        compose.waitUntil(10_000) { vm.statsState.value.detail is StatsDetailPhase.Closed &&
            compose.onAllNodesWithTag("stats.detail.screen").fetchSemanticsNodes().isEmpty() }
    }

    fun changeLanguage(toZh: Boolean) {
        touch(compose.onNodeWithText(if (toZh) "中文" else "EN"), "language")
        compose.waitUntil(10_000) { (I18n.lang == Lang.ZH) == toZh }
    }

    fun detailText(tag: String, expected: String) {
        val id = "stats.detail.$tag"
        compose.onNodeWithTag("stats.detail.list").performScrollToNode(hasTestTag(id))
        fullText(compose.onNodeWithTag(id), tag, expected)
    }

    fun fullButton(tag: String, expected: String) {
        val id = "stats.detail.$tag"
        if (tag == "retry") compose.onNodeWithTag("stats.detail.list").performScrollToNode(hasTestTag(id))
        val button = visibleBounds(compose.onNodeWithTag(id).assertIsEnabled().assertHasClickAction(), tag, 48f)
        val back = visibleBounds(compose.onNodeWithTag("stats.detail.back"), "Back control", 48f)
        val viewport = compose.onNodeWithTag("stats.detail.list").fetchSemanticsNode().boundsInRoot
        assertTrue("Back outside actual usable list viewport", back.bottom <= viewport.top && viewport.height >= 96f)
        if (tag == "retry") assertTrue("Retry fully in list and separate from Back",
            button.top >= viewport.top && button.bottom <= viewport.bottom &&
                button.left >= viewport.left && button.right <= viewport.right)
        fullText(compose.onNode(hasText(expected) and hasAnyAncestor(hasTestTag(id)), useUnmergedTree = true), tag, expected)
    }

    fun visibleBounds(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f): Rect {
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

    fun fullText(node: SemanticsNodeInteraction, label: String, expected: String) {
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
        assertFalse("$label visual overflow", layout.hasVisualOverflow)
        assertTrue("$label no line layout", layout.lineCount > 0)
        assertFalse("$label ellipsized", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
    }

    fun touch(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f) {
        visibleBounds(node.assertHasClickAction().assertIsEnabled(), label, minDp)
        node.performTouchInput { click(center) }
    }


    private data class RawTable(val name: String, val columns: List<String>, val order: String)
    private val rawTables = listOf(
        RawTable("category", listOf("id","name","parent_id","depth","source","icon","sort","created_at"), "id"),
        RawTable("item", listOf("id","name","spec","unit","barcode","category_id","quantity","low_threshold",
            "image_uri","note","expiry_enabled","production_date","shelf_life_days","created_at","updated_at","deleted_at"), "id"),
        RawTable("stock_record", listOf("id","item_id","type","delta","before_qty","after_qty","batch_id",
            "reason","note","reverted_by","created_at"), "id"),
        RawTable("category_rule", listOf("id","token","category_id","weight","source","hit_count","updated_at"), "id"),
        RawTable("form_memo", listOf("key","value","updated_at"), "key"),
        RawTable("barcode_memo", listOf("id","barcode","name","brand","spec","category_id","hit_count","source","updated_at"), "id"),
        RawTable("sqlite_sequence", listOf("name","seq"), "name")
    )

    suspend fun rawDigest(db: AppDatabase): ByteArray = db.withTransaction {
        val digest = MessageDigest.getInstance("SHA-256")
        val num = ByteBuffer.allocate(8)
        fun number(v: Long) {
            num.clear()
            num.putLong(v)
            digest.update(num.array())
        }
        fun bytes(v: ByteArray) { number(v.size.toLong()); digest.update(v) }
        fun text(v: String) = bytes(v.toByteArray(Charsets.UTF_8))
        fun q(v: String) = "\"$v\""
        val sql = db.openHelper.readableDatabase
        for (table in rawTables) {
            text(table.name)
            number(table.columns.size.toLong())
            table.columns.forEach(::text)
            val projection = table.columns.flatMap {
                val c = q(it)
                listOf("typeof($c)", "CASE WHEN typeof($c)='text' THEN CAST($c AS BLOB) ELSE $c END")
            }.joinToString(",")
            var count = 0L
            sql.query("SELECT $projection FROM ${q(table.name)} ORDER BY ${q(table.order)}").use { c ->
                while (c.moveToNext()) {
                    count++
                    number(count)
                    table.columns.indices.forEach { index ->
                        val type = c.getString(index * 2)
                        val col = index * 2 + 1
                        text(type)
                        when (type) {
                            "null" -> assertEquals(Cursor.FIELD_TYPE_NULL, c.getType(col))
                            "integer" -> {
                                assertEquals(Cursor.FIELD_TYPE_INTEGER, c.getType(col))
                                number(c.getLong(col))
                            }
                            "real" -> {
                                assertEquals(Cursor.FIELD_TYPE_FLOAT, c.getType(col))
                                number(c.getDouble(col).toRawBits())
                            }
                            "text", "blob" -> {
                                assertEquals(Cursor.FIELD_TYPE_BLOB, c.getType(col))
                                bytes(c.getBlob(col))
                            }
                            else -> error("unknown synthetic storage type")
                        }
                    }
                }
            }
            number(count)
        }
        digest.digest()
    }


    /**
     * Occupies the actual existing Room query executor; no DB transaction, write,
     * replacement executor, hidden hook or assumption that WAL blocks readers.
     * Exact AndroidX release source: Room 2.6.1 default ArchTaskExecutor IO pool,
     * CoroutinesRoom nontransaction query dispatcher; default four arch_disk_io workers.
     * Actual four distinct worker names and queued sentinel must also agree.
     */
    class QueryGate(private val db: AppDatabase) {
        private val entered = CountDownLatch(4)
        private val release = CountDownLatch(1)
        private val done = CountDownLatch(4)
        private val sentinel = CountDownLatch(1)
        private val names = ConcurrentHashMap.newKeySet<String>()
        private val releaseCount = AtomicInteger()
        private val failures = AtomicInteger()
        private val watchdog = SystemClock.elapsedRealtime()
        private var submitted = 0
        private var sentinelSubmitted = false

        fun enter() {
            repeat(4) {
                db.queryExecutor.execute {
                    try {
                        if (!names.add(Thread.currentThread().name)) failures.incrementAndGet()
                        entered.countDown()
                        if (!release.await(45, TimeUnit.SECONDS)) failures.incrementAndGet()
                    } catch (_: InterruptedException) {
                        failures.incrementAndGet()
                        Thread.currentThread().interrupt()
                    } finally { done.countDown() }
                }
                submitted++
            }
            assertTrue("four actual workers entered", entered.await(10, TimeUnit.SECONDS))
            assertEquals(setOf("arch_disk_io_0", "arch_disk_io_1", "arch_disk_io_2", "arch_disk_io_3"), names)
            db.queryExecutor.execute { sentinel.countDown() }
            sentinelSubmitted = true
            assertFalse("sentinel must be queued", sentinel.await(250, TimeUnit.MILLISECONDS))
            held()
        }
        fun held() {
            assertEquals(4, submitted)
            assertEquals(0L, entered.count)
            assertEquals(4L, done.count)
            assertEquals(1L, sentinel.count)
            assertEquals(1L, release.count)
            assertEquals(0, releaseCount.get())
            assertEquals(0, failures.get())
            assertTrue(SystemClock.elapsedRealtime() - watchdog < 45_000)
        }
        fun releaseOnce() {
            held()
            assertTrue(releaseCount.compareAndSet(0, 1))
            release.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertTrue(sentinel.await(10, TimeUnit.SECONDS))
            assertEquals(0, failures.get())
            assertEquals(1, releaseCount.get())
        }
        fun cleanup() {
            release.countDown()
            // On setup failure only already submitted tasks can finish. No task is left blocked.
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (4L - done.count < submitted && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(10)
            }
            assertEquals(submitted.toLong(), 4L - done.count)
            if (sentinelSubmitted) assertTrue(sentinel.await(10, TimeUnit.SECONDS))
        }
    }
}
