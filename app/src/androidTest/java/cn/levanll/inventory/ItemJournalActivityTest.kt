package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import android.database.Cursor
import cn.levanll.inventory.data.entity.StockRecordEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.LaunchExpiryDecision
import cn.levanll.inventory.ui.InboundUiState
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Actual Next per-item read-only journal in a virgin private synthetic database; never a stock action. */
@OptIn(ExperimentalTestApi::class)
class ItemJournalActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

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



    private val at = 1764979200123L
    private val earlier = 1761868800123L
    private data class Seed(val fiftyOne: Long, val fifty: Long, val zero: Long, val controls: Long,
                            val ids51: List<Long>, val ids50: List<Long>, val active: Set<Long>,
                            val unknown: Long? = null, val missing: Long? = null,
                            val deleted: Long? = null, val malformed: Long? = null)
    private data class Session(val scenario: ActivityScenario<MainActivity>, val activity: MainActivity,
                               val vm: MainViewModel, val db: AppDatabase, val seed: Seed)
    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_ITEM_JOURNAL_UI_" + stage)
    }

    @Test fun normalBilingualItemJournalIdentityBoundsAndGeometry() = functional("normal")
    @Test fun compactBilingualItemJournalIdentityBoundsAndGeometry() = functional("compact")
    @Test fun actualModalPriorityAndSameActivityPauseCloseHeldRead() = priorityAndLifecycle()
    @Test fun actualMissingDeletedMalformedAndUnknownRemainReadOnly() = terminalStates()

    private fun withSession(mode: String, terminal: Boolean = false, block: (Session) -> Unit) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        fun exact(c: Configuration) = c.orientation == Configuration.ORIENTATION_PORTRAIT &&
            c.densityDpi == 320 && ((mode == "normal" && c.screenWidthDp == 400 && c.fontScale.toRawBits() == 1f.toRawBits()) ||
                (mode == "compact" && c.screenWidthDp == 320 && c.fontScale.toRawBits() == 2f.toRawBits()))
        val path = context.getDatabasePath("inventory.db")
        check(InstrumentationRegistry.getArguments().getString("responsiveGeometryMode") == mode &&
            InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" && Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            exact(context.resources.configuration) &&
            listOf(path, File(path.path + "-wal"), File(path.path + "-shm"), File(path.path + "-journal")).none { it.exists() })
        val db = AppDatabase.get(context)
        val seed = runBlocking(Dispatchers.IO) {
            db.withTransaction {
                val a = db.categoryDao().insert(CategoryEntity(name = "QA-A", sort = 10, createdAt = at))
                val b = db.categoryDao().insert(CategoryEntity(name = "QA-B", sort = 20, createdAt = at))
                suspend fun item(name: String, cat: Long = a, qty: Double = 4.0, unit: String = "件", code: String? = null): Long =
                    db.itemDao().insert(ItemEntity(name = name, spec = "QA Spec", quantity = qty,
                        unit = unit, barcode = code, categoryId = cat, createdAt = earlier, updatedAt = at))
                suspend fun record(id: Long, index: Int, kind: String = "IN", reason: String? = "MANUAL",
                    delta: Double = 1.0, before: Double = 3.0, after: Double = 4.0): Long =
                    db.recordDao().insert(StockRecordEntity(itemId = id, type = kind, delta = delta,
                        beforeQty = before, afterQty = after, reason = reason, createdAt = if (index <= 25) earlier else at))
                val a51 = item("QA-Same", a, code = "QA-SAME")
                val a50 = item("QA-Same", b, code = "QA-SAME")
                val zero = item("QA-Zero", qty = 0.0)
                val controls = item("QA-Control")
                val ids51 = (1..51).map { index ->
                    if (index == 51) record(a51, index, kind = "IN", reason = "REVERT", delta = -1.125, before = -3.5, after = 0.125)
                    else if (index == 50) record(a51, index, kind = "ADJUST", reason = "COUNT", delta = 0.25, before = 1.5, after = 1.75)
                    else record(a51, index)
                }
                val ids50 = (1..50).map { record(a50, it, kind = "OUT", reason = null, delta = -1.0, before = 5.0, after = 4.0) }
                val row = requireNotNull(db.itemDao().getById(a51))
                db.itemDao().update(row.copy(unit = "g", quantity = 7.25, updatedAt = at + 1))
                db.openHelper.writableDatabase.execSQL("UPDATE stock_record SET reverted_by=? WHERE id=?",
                    arrayOf(ids51.last(), ids51[49]))
                val active = mutableSetOf(a51, a50, controls)
                if (terminal) {
                    val unknown = item("QA-Unknown")
                    val missing = item("QA-Missing")
                    val deleted = item("QA-Deleted")
                    val malformed = item("QA-Malformed")
                    record(unknown, 30, kind = "QA_FUTURE", reason = "QA_UNKNOWN")
                    record(deleted, 30)
                    val bad = record(malformed, 30)
                    db.openHelper.writableDatabase.execSQL("UPDATE stock_record SET reason=CAST(X'80' AS TEXT) WHERE id=?", arrayOf(bad))
                    active.addAll(listOf(unknown, missing, deleted, malformed))
                    Seed(a51, a50, zero, controls, ids51, ids50, active, unknown, missing, deleted, malformed)
                } else Seed(a51, a50, zero, controls, ids51, ids50, active)
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var session: Session
            scenario.onActivity { activity ->
                check(exact(activity.resources.configuration))
                session = Session(scenario, activity, ViewModelProvider(activity)[MainViewModel::class.java], db, seed)
            }
            compose.waitUntil(20_000) {
                val inv = session.vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && !inv.filterLoadFailed &&
                    inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED && inv.expiredDialogShown &&
                    inv.expiredOnLaunch.isEmpty() && inv.items.map { it.id }.toSet() == seed.active &&
                    inv.usedUp.map { it.id } == listOf(seed.zero) &&
                    session.vm.settings.value.consentLoaded && !session.vm.settings.value.updateChannelAvailable
            }
            gate(I18n.lang == Lang.ZH, "STARTUP_LANGUAGE")
            block(session)
        }
    }

    private val vertical = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    private fun inventoryTarget(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag("item-journal.dialog").assertDoesNotExist()
        compose.onAllNodes(vertical).assertCountEquals(1)
        compose.onNode(vertical).performScrollToNode(matcher)
        compose.onAllNodes(matcher).assertCountEquals(1)
        return compose.onNode(matcher)
    }

    private fun dialogTarget(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag("item-journal.dialog").assertIsDisplayed()
        compose.onNodeWithTag("item-journal.list").performScrollToNode(matcher)
        compose.onAllNodes(matcher).assertCountEquals(1)
        return compose.onNode(matcher)
    }

    private fun textWithinDialog(text: String, label: String, record: Long? = null) {
        val m = hasText(text) and (if (record == null) hasAnyAncestor(hasTestTag("item-journal.list"))
            else hasAnyAncestor(hasTestTag("item-journal.record.$record")))
        dialogTarget(m)
        val layout = m and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        compose.onAllNodes(layout, useUnmergedTree = true).assertCountEquals(1)
        val node = compose.onNode(layout, useUnmergedTree = true)
        node.performScrollTo()
        fullText(node, label, text)
    }

    private fun openHistory(id: Long, zh: Boolean) {
        val tag = hasTestTag("item-journal.open.$id")
        val target = inventoryTarget(tag)
        target.performScrollTo()
        val bounds = visibleBounds(target.assertHasClickAction().assertIsEnabled(), "history entry", 48f)
        val label = if (zh) "查看流水" else "History"
        val matcher = hasText(label) and hasAnyAncestor(tag) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        compose.onAllNodes(matcher, useUnmergedTree = true).assertCountEquals(1)
        val textNode = compose.onNode(matcher, useUnmergedTree = true)
        val textBounds = visibleBounds(textNode, "history entry label")
        gate(textBounds.left >= bounds.left && textBounds.right <= bounds.right &&
            textBounds.top >= bounds.top && textBounds.bottom <= bounds.bottom, "HISTORY_LABEL_CONTAINED")
        fullText(textNode, "history entry label", label)
        touch(target, "actual history entry", 48f)
        compose.onNodeWithTag("item-journal.dialog").assertIsDisplayed()
    }

    private fun ready(id: Long, zh: Boolean) {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("item-journal.current.id").fetchSemanticsNodes().size == 1 }
        textWithinDialog(if (zh) "商品 #$id" else "Item #$id", "exact current id")
        compose.onNodeWithTag("item-journal.loading").assertDoesNotExist()
        compose.onNodeWithTag("item-journal.unavailable").assertDoesNotExist()
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("item-journal.list"))).assertCountEquals(0)
    }

    private fun closeHistory(zh: Boolean) {
        val tag = hasTestTag("item-journal.close")
        val target = compose.onNode(tag)
        val bounds = visibleBounds(target, "history close", 48f)
        val label = if (zh) "关闭" else "Close"
        val matcher = hasText(label) and hasAnyAncestor(tag) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        val text = compose.onNode(matcher, useUnmergedTree = true)
        val textBounds = visibleBounds(text, "history close label")
        gate(textBounds.left >= bounds.left && textBounds.right <= bounds.right &&
            textBounds.top >= bounds.top && textBounds.bottom <= bounds.bottom, "CLOSE_LABEL_CONTAINED")
        fullText(text, "history close label", label)
        touch(target, "history close", 48f)
        compose.onNodeWithTag("item-journal.dialog").assertDoesNotExist()
    }

    private fun scopeText(zh: Boolean) = if (zh)
        "最多显示最近 50 条库存流水；历史单位未记录。以下是记录字段，不是重算余额。"
        else "Up to 50 latest stock records; historical units were not recorded. These are recorded fields, not a reconstructed balance."

    private fun usedUp(zh: Boolean, session: Session) {
        if (!session.vm.inventory.value.usedUpExpanded) {
            touch(inventoryTarget(hasText(if (zh) "已用完 · 1 种" else "Used up · 1") and hasClickAction()), "expand used-up")
        }
        compose.waitUntil(10_000) { session.vm.inventory.value.usedUpExpanded }
        inventoryTarget(hasTestTag("used-up.card.${session.seed.zero}")).assertIsDisplayed()
    }

    private fun canonical(session: Session) = runBlocking(Dispatchers.IO) {
        RecoveryCapture(session.db).capture("synthetic-journal-ui", at)
    }

    private fun functional(mode: String) = withSession(mode) { session ->
        val seed = session.seed
        val before = canonical(session)
        fun exercise(zh: Boolean) {
            openHistory(seed.fiftyOne, zh)
            ready(seed.fiftyOne, zh)
            textWithinDialog(if (zh) "读取时账面库存：7.25 g" else "Recorded stock when read: 7.25 g", "current unit separate")
            textWithinDialog(scopeText(zh), "scope and historical units")
            textWithinDialog(if (zh) "本次读取发现更早记录，未显示。" else "Older records found in this read, not shown.", "older actual lookahead")
            val newest = seed.ids51.last()
            textWithinDialog(if (zh) "流水 #$newest" else "Record #$newest", "newest id", newest)
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.ROOT).apply { timeZone = TimeZone.getDefault() }.format(Date(at))
            textWithinDialog(if (zh) "记录时间：$time" else "Recorded time: $time", "recorded timestamp", newest)
            textWithinDialog(if (zh) "记录类型：入库" else "Recorded kind: Inbound", "independent kind", newest)
            textWithinDialog(if (zh) "记录原因：撤销" else "Recorded reason: Reversal", "independent reason", newest)
            textWithinDialog(if (zh) "变动前：-3.5" else "Before: -3.5", "raw before", newest)
            textWithinDialog(if (zh) "记录变动：-1.125" else "Recorded change: -1.125", "raw delta", newest)
            textWithinDialog(if (zh) "变动后：0.125" else "After: 0.125", "raw after", newest)
            val second = seed.ids51[49]
            textWithinDialog(if (zh) "记录原因：实盘" else "Recorded reason: Physical count", "count reason", second)
            textWithinDialog(if (zh) "记录的撤销引用 #$newest（未核实）" else "Recorded reversal reference #$newest (not verified)",
                "recorded reference neutral", second)
            val lastShown = seed.ids51[1]
            textWithinDialog(if (zh) "流水 #$lastShown" else "Record #$lastShown", "last included record", lastShown)
            compose.onAllNodesWithTag("item-journal.record.${seed.ids51.first()}").assertCountEquals(0)
            // Stage A real Room verifies exact whole 50-row result. Here the
            // first/last and actual positive lookahead UI are visible evidence.
            closeHistory(zh)
            openHistory(seed.fifty, zh)
            ready(seed.fifty, zh)
            textWithinDialog(scopeText(zh), "scope exact fifty")
            compose.onNodeWithTag("item-journal.older").assertDoesNotExist()
            val otherNewest = seed.ids50.last()
            textWithinDialog(if (zh) "流水 #$otherNewest" else "Record #$otherNewest", "different exact item newest", otherNewest)
            val otherLast = seed.ids50.first()
            textWithinDialog(if (zh) "流水 #$otherLast" else "Record #$otherLast", "exact fifty last", otherLast)
            closeHistory(zh)
            usedUp(zh, session)
            openHistory(seed.zero, zh)
            ready(seed.zero, zh)
            textWithinDialog(if (zh) "本次读取未找到此商品流水。" else "No records found for this item in this read.", "ready empty")
            compose.onNodeWithTag("item-journal.older").assertDoesNotExist()
            closeHistory(zh)
            // Inspect existing controls without dispatching any stock action.
            inventoryTarget(hasTestTag("physical-count.entry.${seed.controls}")).assertIsDisplayed().assertIsEnabled()
            val minus = hasContentDescription(if (zh) "减少库存：QA-Control（QA Spec）" else "Remove stock: QA-Control (QA Spec)") and hasClickAction()
            val plus = hasContentDescription(if (zh) "增加库存：QA-Control（QA Spec）" else "Add stock: QA-Control (QA Spec)") and hasClickAction()
            inventoryTarget(minus).assertIsDisplayed().assertIsEnabled()
            inventoryTarget(plus).assertIsDisplayed().assertIsEnabled()
            val restore = hasContentDescription(if (zh) "入库 1 件：QA-Zero (QA Spec)" else "Add 1 pcs: QA-Zero (QA Spec)") and hasClickAction()
            val delete = hasContentDescription(if (zh) "删除已用完商品：QA-Zero (QA Spec)" else "Delete used-up item: QA-Zero (QA Spec)") and hasClickAction()
            inventoryTarget(restore).assertIsDisplayed().assertIsEnabled()
            inventoryTarget(delete).assertIsDisplayed().assertIsEnabled()
            inventoryTarget(hasTestTag("item-journal.open.${seed.controls}")).assertIsDisplayed()
            visibleBounds(compose.onNodeWithTag("restock.open").assertIsEnabled(), "existing Restock footer", 48f)
            visibleBounds(compose.onNodeWithTag("expiry.review.open").assertIsEnabled(), "existing Expiry footer", 48f)
            visibleBounds(compose.onNode(hasContentDescription(if (zh) "入库" else "Add Stock") and hasClickAction()).assertIsEnabled(),
                "existing Add footer", 48f)
            gate(before.contentEquals(canonical(session)), "CANONICAL_FUNCTIONAL_UNCHANGED")
        }
        exercise(true)
        touch(compose.onNodeWithText("EN"), "language")
        compose.waitUntil(10_000) { I18n.lang == Lang.EN }
        exercise(false)
        touch(compose.onNodeWithText("中文"), "language")
        compose.waitUntil(10_000) { I18n.lang == Lang.ZH }
        gate(before.contentEquals(canonical(session)), "CANONICAL_FINAL_UNCHANGED")
    }

    private class Hold(db: AppDatabase) {
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        private val entered = CompletableDeferred<Unit>()
        private val released = CompletableDeferred<Unit>()
        private val job = scope.launch { db.withTransaction { entered.complete(Unit); released.await() } }
        fun await() = runBlocking { withTimeout(10_000) { entered.await() } }
        fun release() {
            released.complete(Unit)
            try { runBlocking { withTimeout(10_000) { job.join() } } } finally { scope.cancel() }
        }
    }

    private fun back(session: Session) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
        session.scenario.onActivity {
            gate(it === session.activity && ViewModelProvider(it)[MainViewModel::class.java] === session.vm,
                "SAME_ACTIVITY_VM")
        }
    }

    private fun blockedHistoryIfComposed(id: Long) {
        val nodes = compose.onAllNodesWithTag("item-journal.open.$id").fetchSemanticsNodes()
        gate(nodes.isEmpty() || (nodes.size == 1 && nodes.single().config.contains(SemanticsProperties.Disabled)),
            "BACKGROUND_HISTORY_DISABLED_OR_NOT_COMPOSED")
    }

    private fun priorityAndLifecycle() = withSession("normal") { session ->
        val before = canonical(session)
        val target = session.seed.controls
        inventoryTarget(hasTestTag("item-journal.open.$target")).assertIsDisplayed().assertIsEnabled()
        touch(compose.onNodeWithTag("restock.open"), "restock read-only", 48f)
        compose.onNodeWithTag("restock.dialog").assertIsDisplayed()
        blockedHistoryIfComposed(target)
        touch(compose.onNodeWithTag("restock.close"), "restock close", 48f)
        compose.onNodeWithTag("restock.dialog").assertDoesNotExist()
        touch(inventoryTarget(hasTestTag("physical-count.entry.$target")), "count preview", 48f)
        compose.onNodeWithTag("physical-count.dialog").assertIsDisplayed()
        blockedHistoryIfComposed(target)
        touch(compose.onNodeWithTag("physical-count.close"), "close without count confirmation")
        compose.onNodeWithTag("physical-count.dialog").assertDoesNotExist()
        touch(inventoryTarget(hasText("QA-Control") and hasClickAction()), "existing item opens inbound")
        compose.waitUntil(15_000) { session.vm.inbound.value.existingItemId == target && !session.vm.inbound.value.initializing }
        compose.onNodeWithText("入库").assertIsDisplayed()
        blockedHistoryIfComposed(target)
        // Inbound overlay has an actual toolbar close; system Back is tested
        // separately on the journal Dialog below, not assumed for this overlay.
        val inboundBack = hasContentDescription("返回") and hasClickAction()
        compose.onAllNodes(inboundBack).assertCountEquals(1)
        touch(compose.onNode(inboundBack), "actual inbound toolbar Back", 48f)
        val inventoryTab = hasText("库存") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.waitUntil(15_000) {
            session.vm.inbound.value == InboundUiState() &&
                compose.onAllNodes(inventoryTab).fetchSemanticsNodes().size == 1
        }
        compose.onAllNodes(inventoryTab).assertCountEquals(1)
        compose.onNode(inventoryTab).assertIsDisplayed().assertIsSelected()
        compose.onNode(inboundBack).assertDoesNotExist()
        compose.onNodeWithText("入库").assertDoesNotExist()
        session.scenario.onActivity {
            gate(it === session.activity && ViewModelProvider(it)[MainViewModel::class.java] === session.vm,
                "SAME_ACTIVITY_VM")
        }
        inventoryTarget(hasTestTag("item-journal.open.$target")).assertIsDisplayed().assertIsEnabled()

        val displayed = session.vm.inventory.value
        val hold = Hold(session.db)
        try {
            hold.await()
            openHistory(target, true)
            compose.onNodeWithTag("item-journal.loading").assertIsDisplayed()
            val countNodes = compose.onAllNodesWithTag("physical-count.entry.$target").fetchSemanticsNodes()
            gate(countNodes.isEmpty() || (countNodes.size == 1 &&
                countNodes.single().config.contains(SemanticsProperties.Disabled)), "BACKGROUND_COUNT_DISABLED_OR_NOT_COMPOSED")
            val restockNodes = compose.onAllNodesWithTag("restock.open").fetchSemanticsNodes()
            gate(restockNodes.isEmpty() || (restockNodes.size == 1 &&
                restockNodes.single().config.contains(SemanticsProperties.Disabled)), "BACKGROUND_RESTOCK_DISABLED_OR_NOT_COMPOSED")
            session.scenario.moveToState(Lifecycle.State.STARTED)
            session.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            session.scenario.onActivity {
                gate(it === session.activity && ViewModelProvider(it)[MainViewModel::class.java] === session.vm, "SAME_ACTIVITY_VM_AFTER_RESUME")
            }
            compose.onNodeWithTag("item-journal.dialog").assertDoesNotExist()
            gate(session.vm.inventory.value === displayed, "SAME_RENDERED_VM_SNAPSHOT_AFTER_RESUME")
        } finally { hold.release() }
        compose.waitForIdle()
        compose.onNodeWithTag("item-journal.dialog").assertDoesNotExist()
        gate(session.vm.inventory.value === displayed, "SAME_VM_SNAPSHOT_AFTER_RELEASE")
        openHistory(target, true)
        ready(target, true)
        back(session)
        compose.onNodeWithTag("item-journal.dialog").assertDoesNotExist()

        fun tab(label: String) {
            val m = hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            compose.onAllNodes(m).assertCountEquals(1)
            touch(compose.onNode(m), "actual tab")
            compose.onNode(m).assertIsSelected()
        }
        tab("统计")
        compose.onAllNodesWithTag("item-journal.open.$target").assertCountEquals(0)
        tab("库存")
        openHistory(target, true)
        ready(target, true)
        closeHistory(true)
        gate(before.contentEquals(canonical(session)), "CANONICAL_PRIORITY_UNCHANGED")
        // Stale pre-pause callback invocation is covered by pure epoch test.
        // This proves held-transaction Loading, real lifecycle close, same
        // Activity/VM and fresh pointer after release, not an immutable stale pointer.
    }

    private fun terminalStates() = withSession("normal", terminal = true) { session ->
        val seed = session.seed
        val missing = requireNotNull(seed.missing)
        val deleted = requireNotNull(seed.deleted)
        val malformed = requireNotNull(seed.malformed)
        val unknown = requireNotNull(seed.unknown)
        val displayed = session.vm.inventory.value
        // Synthetic controls only, AFTER actual list publication. Missing has no
        // records; soft-delete preserves its records. No user or production data.
        runBlocking(Dispatchers.IO) {
            session.db.withTransaction {
                val sql = session.db.openHelper.writableDatabase
                sql.execSQL("DELETE FROM item WHERE id=?", arrayOf(missing))
                sql.execSQL("UPDATE item SET deleted_at=? WHERE id=?", arrayOf(at + 2, deleted))
                sql.query("SELECT id,deleted_at FROM item WHERE id IN (?,?) ORDER BY id", arrayOf(missing, deleted)).use { c ->
                    gate(c.moveToFirst() && c.getLong(0) == deleted && c.getLong(1) == at + 2 && !c.moveToNext(),
                        "SYNTHETIC_MISSING_DELETED_CONTROL")
                }
            }
        }
        gate(session.vm.inventory.value === displayed, "SYNTHETIC_STALE_LIST_SNAPSHOT")
        val before = runBlocking(Dispatchers.IO) { rawWitness(session.db) }
        fun unavailable(id: Long, expected: String, zh: Boolean, retry: Boolean) {
            openHistory(id, zh)
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("item-journal.unavailable").fetchSemanticsNodes().size == 1 }
            textWithinDialog(expected, "distinct terminal message")
            compose.onNodeWithTag("item-journal.empty").assertDoesNotExist()
            compose.onNodeWithTag("item-journal.current.id").assertDoesNotExist()
            if (retry) {
                val hold = Hold(session.db)
                try {
                    hold.await()
                    touch(compose.onNodeWithTag("item-journal.reread"), "explicit retry", 48f)
                    compose.onNodeWithTag("item-journal.loading").assertIsDisplayed()
                    compose.onNodeWithTag("item-journal.unavailable").assertDoesNotExist()
                } finally { hold.release() }
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("item-journal.unavailable").fetchSemanticsNodes().size == 1 }
                textWithinDialog(expected, "retry still unsupported")
            } else compose.onNodeWithTag("item-journal.reread").assertDoesNotExist()
            closeHistory(zh)
        }
        fun exercise(zh: Boolean) {
            unavailable(missing, if (zh) "未找到此商品。" else "This item could not be found.", zh, false)
            unavailable(deleted, if (zh) "此商品已删除。" else "This item is deleted.", zh, false)
            unavailable(malformed, if (zh) "无法安全显示此商品的流水。" else "This item's records cannot be displayed safely.", zh, true)
            openHistory(unknown, zh)
            ready(unknown, zh)
            textWithinDialog(if (zh) "记录类型：未知" else "Recorded kind: Unknown", "fixed unknown kind")
            textWithinDialog(if (zh) "记录原因：未知" else "Recorded reason: Unknown", "fixed unknown reason")
            compose.onAllNodes(hasText("QA_FUTURE", substring = true)).assertCountEquals(0)
            compose.onAllNodes(hasText("QA_UNKNOWN", substring = true)).assertCountEquals(0)
            closeHistory(zh)
            verifyRaw(before, runBlocking(Dispatchers.IO) { rawWitness(session.db) })
        }
        exercise(true)
        touch(compose.onNodeWithText("EN"), "language")
        compose.waitUntil(10_000) { I18n.lang == Lang.EN }
        exercise(false)
        touch(compose.onNodeWithText("中文"), "language")
        compose.waitUntil(10_000) { I18n.lang == Lang.ZH }
        verifyRaw(before, runBlocking(Dispatchers.IO) { rawWitness(session.db) })
        // ReadFailed and InvalidTarget are covered by the actual Stage A reader
        // and pure controller; do not force-close the application's DB.
    }

    // QA-only bounded observable typed witness. Never a recovery reader or export.
    private data class TableSpec(val name: String, val columns: List<String>, val cap: Int = 1000)
    private val tables = listOf(
        TableSpec("category", listOf("id","name","parent_id","depth","source","icon","sort","created_at")),
        TableSpec("item", listOf("id","name","spec","unit","barcode","category_id","quantity","low_threshold","image_uri","note",
            "expiry_enabled","production_date","shelf_life_days","created_at","updated_at","deleted_at")),
        TableSpec("stock_record", listOf("id","item_id","type","delta","before_qty","after_qty","batch_id","reason","note","reverted_by","created_at")),
        TableSpec("category_rule", listOf("id","token","category_id","weight","source","hit_count","updated_at")),
        TableSpec("form_memo", listOf("key","value","updated_at")),
        TableSpec("barcode_memo", listOf("id","barcode","name","brand","spec","category_id","hit_count","source","updated_at")),
        TableSpec("sqlite_sequence", listOf("name","seq"), 32)
    )
    private val cellCap = 65_536L
    private val aggregateCap = 16L * 1024 * 1024
    private fun quote(identifier: String): String = "\"$identifier\""
    private data class TableWitness(val spec: TableSpec, val rows: List<ByteArray>)

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (index in 0 until minOf(a.size, b.size)) {
            val compared = (a[index].toInt() and 255).compareTo(b[index].toInt() and 255)
            if (compared != 0) return compared
        }
        return a.size.compareTo(b.size)
    }

    private suspend fun rawWitness(db: AppDatabase): List<TableWitness> = db.withTransaction {
        val sql = db.openHelper.readableDatabase
        gate(sql.inTransaction(), "RAW_TRANSACTION")
        sql.query("PRAGMA encoding").use { cur ->
            gate(cur.moveToFirst() && cur.getString(0) == "UTF-8" && !cur.moveToNext(), "RAW_UTF8")
        }
        var remaining = aggregateCap
        fun reserve(bytes: Long) {
            gate(bytes >= 0 && bytes <= remaining, "RAW_AGGREGATE_BOUND")
            remaining -= bytes
        }
        tables.map { spec ->
            val names = mutableListOf<String>()
            sql.query("PRAGMA table_info(${quote(spec.name)})").use { cur ->
                while (cur.moveToNext()) {
                    gate(names.size < spec.columns.size, "RAW_SCHEMA_COLUMN_BOUND")
                    names += cur.getString(1)
                }
            }
            gate(names.size == spec.columns.size && names.toSet() == spec.columns.toSet(), "RAW_SCHEMA_COLUMNS")
            reserve(8L + spec.name.length + spec.columns.sumOf { 4L + it.length })
            val projection = spec.columns.joinToString(", ") { name ->
                val column = quote(name)
                "typeof($column), CASE WHEN typeof($column) IN ('text','blob') THEN length(CAST($column AS BLOB)) END, " +
                    "CASE WHEN typeof($column)='text' AND length(CAST($column AS BLOB)) <= $cellCap THEN CAST($column AS BLOB) " +
                    "WHEN typeof($column)='blob' AND length($column) <= $cellCap THEN $column " +
                    "WHEN typeof($column) IN ('integer','real') THEN $column END"
            }
            val rows = sql.query("SELECT $projection FROM ${quote(spec.name)} LIMIT ?", arrayOf(spec.cap + 1)).use { cur ->
                val count = cur.count
                gate(count in 0..spec.cap && cur.columnCount == spec.columns.size * 3, "RAW_CURSOR_BOUND")
                val rows = ArrayList<ByteArray>(count)
                while (cur.moveToNext()) {
                    gate(rows.size < count, "RAW_CURSOR_COUNT")
                    reserve(4) // row length envelope in overall bound
                    val bytes = ByteArrayOutputStream()
                    DataOutputStream(bytes).use { out ->
                        for (i in spec.columns.indices) {
                            val tag = i * 3
                            val length = tag + 1
                            val value = tag + 2
                            gate(cur.getType(tag) == Cursor.FIELD_TYPE_STRING, "RAW_TYPE_TAG")
                            when (cur.getString(tag)) {
                                "null" -> {
                                    gate(cur.isNull(length) && cur.isNull(value), "RAW_NULL")
                                    reserve(1); out.writeByte(0)
                                }
                                "integer" -> {
                                    gate(cur.isNull(length) && cur.getType(value) == Cursor.FIELD_TYPE_INTEGER, "RAW_INTEGER")
                                    reserve(9); out.writeByte(1); out.writeLong(cur.getLong(value))
                                }
                                "real" -> {
                                    gate(cur.isNull(length) && cur.getType(value) == Cursor.FIELD_TYPE_FLOAT, "RAW_REAL")
                                    reserve(9); out.writeByte(2); out.writeLong(cur.getDouble(value).toRawBits())
                                }
                                "text", "blob" -> {
                                    gate(cur.getType(length) == Cursor.FIELD_TYPE_INTEGER &&
                                        cur.getType(value) == Cursor.FIELD_TYPE_BLOB, "RAW_BOUNDED_BYTES")
                                    val n = cur.getLong(length)
                                    gate(n in 0L..cellCap, "RAW_CELL_BOUND")
                                    reserve(5 + n)
                                    val raw = cur.getBlob(value)
                                    gate(raw != null && raw.size.toLong() == n, "RAW_BYTE_LENGTH")
                                    out.writeByte(if (cur.getString(tag) == "text") 3 else 4)
                                    out.writeInt(n.toInt()); out.write(raw!!)
                                }
                                else -> throw AssertionError("QA_ITEM_JOURNAL_RAW_UNEXPECTED_TYPE")
                            }
                        }
                    }
                    rows += bytes.toByteArray()
                }
                gate(rows.size == count, "RAW_CURSOR_COUNT_FINAL")
                rows.sortedWith(Comparator(::compareBytes))
            }
            TableWitness(spec, rows)
        }
    }

    private fun verifyRaw(before: List<TableWitness>, after: List<TableWitness>) {
        gate(before.size == tables.size && after.size == tables.size, "RAW_TABLE_COUNT")
        for (index in tables.indices) {
            val a = before[index]; val b = after[index]
            gate(a.spec == tables[index] && b.spec == tables[index] && a.rows.size == b.rows.size, "RAW_TABLE_SHAPE")
            gate(a.rows.indices.all { a.rows[it].contentEquals(b.rows[it]) }, "RAW_SIX_TABLES_SEQUENCE_CHANGED")
        }
    }
}
