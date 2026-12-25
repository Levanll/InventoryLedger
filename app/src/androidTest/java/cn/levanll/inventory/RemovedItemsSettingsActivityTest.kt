package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.database.Cursor
import android.os.Build
import android.view.KeyEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.domain.recovery.RecoverySnapshotV1
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.math.abs

/** Actual Next Activity Settings routes, private synthetic data only; no stock operations. */
@OptIn(ExperimentalTestApi::class)
class RemovedItemsSettingsActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val at = 1764979200123L
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private data class Seed(val removed: List<Long>, val active: Long, val zero: Long, val expired: Long? = null, val longId: Long? = null, val specialId: Long? = null)
    private data class Session(val scenario: ActivityScenario<MainActivity>, val activity: MainActivity,
        val vm: MainViewModel, val db: AppDatabase, val seed: Seed)
    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_REMOVED_SETTINGS_UI_" + stage)
    }
    private fun exact(c: Configuration, mode: String) = c.orientation == Configuration.ORIENTATION_PORTRAIT &&
        c.densityDpi == 320 && ((mode == "normal" && c.screenWidthDp == 400 && c.fontScale.toRawBits() == 1f.toRawBits()) ||
        (mode == "compact" && c.screenWidthDp == 320 && c.fontScale.toRawBits() == 2f.toRawBits()))

    private suspend fun seed(db: AppDatabase, kind: String): Seed = db.withTransaction {
        val cats = db.categoryDao()
        val items = db.itemDao()
        val a = cats.insert(CategoryEntity(name = "QA/A", sort = 9001, createdAt = at))
        val b = cats.insert(CategoryEntity(name = "QA/B", sort = 9002, createdAt = at))
        suspend fun item(name: String, cat: Long?, qty: Double = 0.0, spec: String = "",
            deletedAt: Long? = null, expired: Boolean = false) =
            items.insert(ItemEntity(name = name, categoryId = cat, quantity = qty, unit = "件",
                spec = spec, createdAt = at, updatedAt = at, deletedAt = deletedAt, expiryEnabled = expired,
                productionDate = if (expired) 946684800000L else null, shelfLifeDays = if (expired) 1 else null))
        val active = item("QA Active", a, 3.0, expired = kind == "startup")
        val zero = item("QA Used Up", b)
        if (kind == "long") {
            val longId = item("A\n".repeat(2048), a, spec = "\u0000".repeat(4096), deletedAt = at + 2)
            val special = item("A \u0000\u202e\u0301😀\\\u3164", b, deletedAt = Long.MIN_VALUE)
            return@withTransaction Seed(listOf(longId, special), active, zero, longId = longId, specialId = special)
        }
        val count = when (kind) { "functional" -> 51; "empty" -> 0; else -> 2 }
        val ids = (1..count).map { index ->
            item("QA Same", if (index % 2 == 0) b else a, spec = "QA Spec", deletedAt = at + index)
        }.reversed()
        Seed(ids, active, zero, expired = active.takeIf { kind == "startup" })
    }

    private fun verifyEnvironment(mode: String) {
        val c = inst.targetContext
        val file = c.getDatabasePath("inventory.db")
        gate(InstrumentationRegistry.getArguments().getString("responsiveGeometryMode") == mode &&
            InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" && Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            c.packageName == "cn.levanll.inventory.next" &&
            (c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            exact(c.resources.configuration, mode) &&
            listOf(file, File(file.path + "-wal"), File(file.path + "-shm"), File(file.path + "-journal")).none { it.exists() },
            "IDENTITY_VIRGIN_PROFILE")
    }
    private fun session(scenario: ActivityScenario<MainActivity>, db: AppDatabase, seed: Seed, mode: String): Session {
        lateinit var s: Session
        scenario.onActivity { a ->
            gate(exact(a.resources.configuration, mode), "ACTUAL_ACTIVITY_PROFILE")
            s = Session(scenario, a, ViewModelProvider(a)[MainViewModel::class.java], db, seed)
        }
        return s
    }
    private fun awaitReady(s: Session) {
        compose.waitUntil(30_000) {
            val v = s.vm.inventory.value
            v.ownsVisibleRows && !v.loading && !v.filterLoadFailed && v.hierarchySelection == null &&
                v.selectedCat == null && v.keyword.isEmpty() && v.expiredDialogShown &&
                v.launchExpiryDecision == LaunchExpiryDecision.RESOLVED && v.expiredOnLaunch.isEmpty() &&
                s.vm.settings.value.consentLoaded && !s.vm.settings.value.updateChannelAvailable &&
                s.vm.settings.value.updateCheckEnabled == false && s.vm.download.value === DownloadUiState.Idle
        }
        awaitVmIdle(s)
        gate(s.vm.inventory.value.items.map { it.id } == listOf(s.seed.active) &&
            s.vm.inventory.value.usedUp.map { it.id } == listOf(s.seed.zero) &&
            s.vm.inventory.value.inStockKinds == 1 && s.vm.inventory.value.totalQty == 3.0,
            "EXACT_ACTIVE_USED_UP")
    }
    private fun withSession(mode: String, kind: String, block: (Session) -> Unit) {
        verifyEnvironment(mode)
        val db = AppDatabase.get(inst.targetContext)
        val seed = runBlocking(Dispatchers.IO) { seed(db, kind) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val s = session(scenario, db, seed, mode)
            awaitReady(s)
            gate(I18n.lang == Lang.ZH, "VIRGIN_LANGUAGE")
            block(s)
        }
    }

    private fun awaitVmIdle(s: Session) {
        compose.waitUntil(30_000) {
            s.vm.viewModelScope.coroutineContext[Job]?.children?.none { !it.isCompleted } == true
        }
    }

    private fun sameActivity(s: Session) {
        s.scenario.onActivity { a ->
            gate(a === s.activity && ViewModelProvider(a)[MainViewModel::class.java] === s.vm, "SAME_ACTIVITY_VM")
        }
    }
    private fun witness(s: Session): ByteArray = runBlocking(Dispatchers.IO) {
        RecoveryCapture(s.db).capture("QA-REMOVED-SETTINGS-UI", at)
    }
    private fun unchanged(s: Session, before: ByteArray, stage: String) =
        gate(witness(s).contentEquals(before), stage)
    private fun visibleBounds(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f): Rect {
        node.assertIsDisplayed()
        val clipped = node.getBoundsInRoot()
        val whole = node.getUnclippedBoundsInRoot()
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val cw = clipped.right.value - clipped.left.value
        val ch = clipped.bottom.value - clipped.top.value
        val ww = whole.right.value - whole.left.value
        val wh = whole.bottom.value - whole.top.value
        gate(listOf(cw, ch, ww, wh, bounds.left, bounds.top, bounds.right, bounds.bottom).all { it.isFinite() } &&
            cw > 0 && ch > 0 && ww > 0 && wh > 0 && bounds.width > 0 && bounds.height > 0, "POSITIVE_GEOMETRY_" + label)
        gate(abs(cw - ww) <= 1f && abs(ch - wh) <= 1f &&
            abs(clipped.left.value - whole.left.value) <= 1f && abs(clipped.top.value - whole.top.value) <= 1f &&
            abs(clipped.right.value - whole.right.value) <= 1f && abs(clipped.bottom.value - whole.bottom.value) <= 1f,
            "UNCLIPPED_GEOMETRY_" + label)
        gate(cw >= minDp && ch >= minDp, "MIN_TARGET_" + label)
        return bounds
    }
    private fun touch(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f) {
        visibleBounds(node.assertIsEnabled().assertHasClickAction(), label, minDp)
        node.performTouchInput { click(center) }
    }
    private fun fullText(node: SemanticsNodeInteraction, expected: String, label: String) {
        node.assertTextEquals(expected)
        visibleBounds(node, label)
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            gate(action(layouts), "TEXT_LAYOUT_AVAILABLE_" + label)
        }
        gate(layouts.size == 1, "TEXT_LAYOUT_UNIQUE_" + label)
        val layout = layouts.single()
        gate(layout.layoutInput.text.text == expected && !layout.didOverflowWidth && !layout.didOverflowHeight &&
            !layout.hasVisualOverflow && layout.lineCount > 0 &&
            (0 until layout.lineCount).none { layout.isLineEllipsized(it) }, "FULL_TEXT_" + label)
    }
    private fun one(m: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
        compose.onAllNodes(m, useUnmergedTree = unmerged).assertCountEquals(1)
        return compose.onNode(m, useUnmergedTree = unmerged)
    }
    private fun button(tag: String, label: String, text: String? = null) {
        val m = hasTestTag(tag)
        val n = one(m)
        val bounds = visibleBounds(n.assertHasClickAction().assertIsEnabled(), label, 48f)
        if (text != null) {
            val child = one(hasAnyAncestor(m) and hasText(text) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), true)
            val tb = visibleBounds(child, label + "_LABEL")
            gate(tb.left >= bounds.left && tb.right <= bounds.right && tb.top >= bounds.top && tb.bottom <= bounds.bottom,
                "LABEL_CONTAINED_" + label)
            fullText(child, text, label + "_LABEL")
        }
        touch(n, label, 48f)
    }
    private val vertical = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    private fun waitTag(tag: String) = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
    }
    private fun tab(zh: Boolean, stats: Boolean) = hasText(
        if (stats) (if (zh) "统计" else "Stats") else (if (zh) "库存" else "Inventory")
    ) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun openSettings(zh: Boolean) {
        touch(one(tab(zh, true)), "STATS_TAB")
        one(tab(zh, true)).assertIsSelected()
        val matcher = hasContentDescription(if (zh) "设置" else "Settings") and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        compose.waitUntil(20_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        touch(one(matcher), "SETTINGS_ENTRY")
        waitTag("settings.version")
    }
    private fun openRemoved(zh: Boolean) {
        val tag = "settings.removed.review"
        one(hasTestTag(tag)).performScrollTo()
        button(tag, "REMOVED_ENTRY", if (zh) "已从库存移除（只读）" else "Removed items (read-only)")
        waitTag("removed.review.screen")
        compose.onNodeWithTag("recovery.review.screen").assertDoesNotExist()
        compose.onNodeWithTag("settings.version").assertDoesNotExist()
    }
    private fun listTarget(tag: String, list: String = "removed.review.list"): SemanticsNodeInteraction {
        one(hasTestTag(list)).performScrollToNode(hasTestTag(tag))
        return one(hasTestTag(tag), true).performScrollTo()
    }
    private fun checkText(tag: String, expected: String, label: String = "LIST_TEXT") =
        fullText(listTarget(tag), expected, label)

    private fun controls(zh: Boolean, primary: String, label: String) {
        val list = visibleBounds(one(hasTestTag("removed.review.list")), "SCROLL_VIEWPORT", 48f)
        val a = visibleBounds(one(hasTestTag(primary)).assertHasClickAction().assertIsEnabled(), "PRIMARY", 48f)
        val b = visibleBounds(one(hasTestTag("removed.review.close")).assertHasClickAction().assertIsEnabled(), "CLOSE", 48f)
        gate(list.bottom <= a.top + 1f && a.bottom <= b.top + 1f, "CONTROLS_OUTSIDE_SCROLL")
        for ((tag, text) in listOf(primary to label, "removed.review.close" to if (zh) "关闭" else "Close")) {
            val child = one(hasAnyAncestor(hasTestTag(tag)) and hasText(text) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), true)
            fullText(child, text, "PERSISTENT_LABEL")
        }
    }
    private fun idle(zh: Boolean) {
        checkText("removed.review.idle", if (zh) "尚未查看。点击下方按钮开始。" else "Not checked yet. Use Check below.", "IDLE")
        controls(zh, "removed.review.check", if (zh) "查看" else "Check")
    }
    private fun check(zh: Boolean) = button("removed.review.check", "EXPLICIT_CHECK", if (zh) "查看" else "Check")
    private fun awaitList(zh: Boolean, ready: Boolean = true) {
        val label = if (ready) (if (zh) "刷新" else "Refresh") else (if (zh) "重试" else "Retry")
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasTestTag("removed.review.check") and hasText(label))
                .fetchSemanticsNodes().size == 1
        }
        controls(zh, "removed.review.check", label)
    }
    private fun close(zh: Boolean) {
        button("removed.review.close", "CLOSE_PAGE", if (zh) "关闭" else "Close")
        waitTag("settings.version")
        compose.onNodeWithTag("removed.review.screen").assertDoesNotExist()
    }
    private fun changeLanguage(zh: Boolean) {
        val n = one(hasText(if (zh) "English" else "中文") and hasClickAction()).performScrollTo()
        touch(n, "SETTINGS_LANGUAGE")
        compose.waitUntil(10_000) { (I18n.lang == Lang.ZH) == zh }
    }
    private fun verifyOldSettings(zh: Boolean) {
        one(hasTestTag("settings.update.switch")).performScrollTo().assertIsNotEnabled()
        one(hasTestTag("settings.version")).performScrollTo().assertIsDisplayed()
        val noMigration = if (zh) "旧版不会被覆盖，Next 不会读取或迁移旧版数据。"
            else "It does not overwrite the old edition, read its data, or migrate it."
        val noBackup = if (zh) "当前不支持备份、导出或恢复。" else "Backup, export and restore are not supported currently."
        compose.onNodeWithText(noMigration, substring = true).performScrollTo().assertIsDisplayed()
            .assert(hasText(noBackup, substring = true))
    }
    private fun recoveryRoundTrip(zh: Boolean) {
        one(hasTestTag("settings.recovery.review")).performScrollTo()
        button("settings.recovery.review", "RECOVERY_ENTRY", if (zh) "本地恢复合约检查" else "Local recovery contract review")
        waitTag("recovery.review.screen")
        compose.onNodeWithTag("removed.review.screen").assertDoesNotExist()
        listTarget("recovery.review.idle", "recovery.review.list").assertTextEquals(
            if (zh) "尚未检查。点击下方按钮开始。" else "Not checked yet. Use the button below to begin.")
        button("recovery.review.check", "RECOVERY_CHECK", if (zh) "开始检查" else "Check now")
        val label = if (zh) "重新检查" else "Check again"
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("recovery.review.check") and hasText(label)).fetchSemanticsNodes().size == 1 }
        button("recovery.review.close", "RECOVERY_CLOSE", if (zh) "关闭" else "Close")
        waitTag("settings.version")
        compose.onNodeWithTag("recovery.review.screen").assertDoesNotExist()
    }
    private fun chooseDetail(id: Long, zh: Boolean) {
        listTarget("removed.review.detail.$id")
        button("removed.review.detail.$id", "OPEN_DETAILS", if (zh) "查看名称和规格（ID $id）" else "View name and spec (ID $id)")
        controls(zh, "removed.review.back", if (zh) "返回列表" else "Back to list")
    }
    private fun backDetail(zh: Boolean) {
        button("removed.review.back", "DETAIL_BACK", if (zh) "返回列表" else "Back to list")
        awaitList(zh)
    }
    private fun prefix(zh: Boolean, count: Int, more: Boolean) {
        checkText("removed.review.prefix", if (zh) "本次观察到的最近保留项：$count 项。" else "Latest retained rows shown in this observation: $count.", "PREFIX")
        if (more) checkText("removed.review.more", if (zh) "另观察到更早的保留记录；其余未加载。"
            else "More retained rows were observed; older rows not loaded.", "MORE")
    }
    private fun exactOrdinaryRow(id: Long, time: Long, zh: Boolean) {
        checkText("removed.review.id.$id", if (zh) "商品 ID：$id" else "Item ID: $id", "ROW_ID")
        checkText("removed.review.name.$id", "QA Same", "ROW_NAME")
        checkText("removed.review.spec.$id", "QA Spec", "ROW_SPEC")
        checkText("removed.review.epoch.$id", time.toString(), "ROW_EPOCH")
    }

    private fun withHeldWriter(db: AppDatabase, block: (() -> Unit, () -> Unit) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = scope.async {
            db.withTransaction {
                gate(entered.complete(Unit), "HELD_ENTER_ONCE")
                withTimeout(45_000) { release.await() }
            }
        }
        val held: () -> Unit = {
            gate(entered.isCompleted && holder.isActive && !holder.isCompleted && !release.isCompleted, "HELD_ACTIVE_UNRELEASED")
        }
        val finish: () -> Unit = {
            held()
            gate(release.complete(Unit), "HELD_RELEASE_ONCE")
            runBlocking { withTimeout(15_000) { holder.await() } }
            gate(holder.isCompleted && !holder.isCancelled, "HELD_COMPLETED_SUCCESS")
        }
        try {
            runBlocking { withTimeout(15_000) { entered.await() } }
            held()
            block(held, finish)
            gate(release.isCompleted && holder.isCompleted && !holder.isCancelled, "HELD_FINISHED")
        } finally {
            scope.cancel()
            runBlocking { withTimeout(20_000) { holder.join() } }
        }
    }
    private fun loading(zh: Boolean, held: () -> Unit) {
        listTarget("removed.review.loading").assertTextEquals(if (zh) "正在查看…" else "Checking…")
        one(hasTestTag("removed.review.check")).assertIsNotEnabled()
        held()
    }

    @Test fun actualNormalBilingualSettingsRemovedReviewAndRecoveryRegression() = functional("normal")
    @Test fun actualCompactBilingualSettingsRemovedReviewAndRecoveryRegression() = functional("compact")
    private fun functional(mode: String) = withSession(mode, "functional") { s ->
        val before = witness(s)
        openSettings(true)
        awaitVmIdle(s)
        val ids = s.seed.removed
        gate(ids.size == 51, "CANONICAL_FIXTURE_COUNT")
        for (zh in listOf(true, false)) {
            if (!zh) changeLanguage(false)
            verifyOldSettings(zh)
            recoveryRoundTrip(zh)
            withHeldWriter(s.db) { held, finish ->
                openRemoved(zh)
                idle(zh)
                held()
                check(zh)
                loading(zh, held)
                finish()
            }
            awaitList(zh)
            prefix(zh, 50, true)
            exactOrdinaryRow(ids[0], at + 51, zh)
            exactOrdinaryRow(ids[1], at + 50, zh)
            chooseDetail(ids[0], zh)
            checkText("removed.review.id.${ids[0]}", if (zh) "商品 ID：${ids[0]}" else "Item ID: ${ids[0]}", "DETAIL_ID")
            checkText("removed.review.codepoints.NAME.1", "U+0051 U+0041 U+0020 U+0053 U+0061 U+006D U+0065", "DETAIL_EXACT_NAME")
            backDetail(zh)
            // Sample the last expected loaded row and actual scroll end. No
            // global assertion using absence of an offscreen lazy node.
            val last = ids[49]
            exactOrdinaryRow(last, at + 2, zh)
            listTarget("removed.review.detail.$last")
            val list = one(hasTestTag("removed.review.list"))
            fun atEnd(): Boolean {
                val axis = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                val current = axis.value()
                val max = axis.maxValue()
                gate(current.isFinite() && max.isFinite() && current >= 0f && max >= current, "FINITE_SCROLL_END")
                return abs(current - max) < 0.01f
            }
            repeat(5) {
                if (!atEnd()) {
                    list.performTouchInput {
                        swipe(androidx.compose.ui.geometry.Offset(center.x, height * 0.8f),
                            androidx.compose.ui.geometry.Offset(center.x, height * 0.2f), 500L)
                    }
                    compose.waitForIdle()
                }
            }
            gate(atEnd(), "ACTUAL_LOADED_SCROLL_END")
            controls(zh, "removed.review.check", if (zh) "刷新" else "Refresh")
            button("removed.review.check", "EXPLICIT_REFRESH", if (zh) "刷新" else "Refresh")
            awaitList(zh)
            prefix(zh, 50, true)
            close(zh)
            verifyOldSettings(zh)
            sameActivity(s)
            unchanged(s, before, "FUNCTIONAL_CANONICAL_UNCHANGED")
        }
    }

    @Test fun actualCompactLongRawDetailsAndPersistentEscape() = withSession("compact", "long") { s ->
        val before = witness(s)
        openSettings(true)
        awaitVmIdle(s)
        openRemoved(true)
        idle(true)
        check(true)
        awaitList(true)
        prefix(true, 2, false)
        val long = requireNotNull(s.seed.longId)
        val special = requireNotNull(s.seed.specialId)
        chooseDetail(long, true)
        val list = one(hasTestTag("removed.review.list"))
        val controlsBefore = visibleBounds(one(hasTestTag("removed.review.close")), "CLOSE_LONG", 48f)
        // Four top items (title/scope/boundary/identity) + explanation,
        // field heading and 512 NAME chunks then field heading and SPEC chunks.
        for ((field, firstIndex) in listOf("NAME" to 6, "SPEC" to 519)) {
            for (n in listOf(1, 256, 512)) {
                list.performScrollToIndex(firstIndex + n - 1)
                val key = "$field.$n"
                val codes = if (field == "NAME") "U+0041 U+000A U+0041 U+000A U+0041 U+000A U+0041 U+000A"
                    else "U+0000 U+0000 U+0000 U+0000 U+0000 U+0000 U+0000 U+0000"
                val display = if (field == "NAME") "A\\u{000A}".repeat(4) else "\\u{0000}".repeat(8)
                val code = one(hasTestTag("removed.review.codepoints.$key"), true).performScrollTo()
                fullText(code, codes, "LONG_CODEPOINT_SAMPLE")
                val escaped = one(hasTestTag("removed.review.escaped.$key"), true).performScrollTo()
                fullText(escaped, display, "LONG_ESCAPE_SAMPLE")
                controls(true, "removed.review.back", "返回列表")
                gate(visibleBounds(one(hasTestTag("removed.review.close")), "LONG_PERSISTENT_CLOSE", 48f) == controlsBefore,
                    "LONG_CLOSE_STABLE")
            }
        }
        // Real Android Back while current Details -> list, not stale request.
        inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        awaitList(true)
        chooseDetail(special, true)
        checkText("removed.review.epoch.$special", Long.MIN_VALUE.toString(), "SIGNED_RAW_EPOCH")
        checkText("removed.review.codepoints.NAME.1", "U+0041 U+0020 U+0000 U+202E U+0301 U+1F600 U+005C U+3164", "SPECIAL_CODEPOINTS")
        checkText("removed.review.escaped.NAME.1", "A\\u{0020}\\u{0000}\\u{202E}\\u{0301}\\u{1F600}\\\\\\u{3164}", "SPECIAL_ESCAPES")
        checkText("removed.review.details.empty.SPEC", "空字符串", "EXACT_EMPTY_SPEC")
        close(true)
        unchanged(s, before, "LONG_CANONICAL_UNCHANGED")
    }

    @Test fun actualHeldReadCloseBackTabAndSameActivityLifecycle() = withSession("normal", "general") { s ->
        val before = witness(s)
        openSettings(true)
        awaitVmIdle(s)
        openRemoved(true)
        for (action in listOf("close", "back", "tab", "pause")) {
            idle(true)
            withHeldWriter(s.db) { held, finish ->
                check(true)
                loading(true, held)
                when (action) {
                    "close" -> close(true)
                    "back" -> {
                        inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                        waitTag("settings.version")
                        compose.onNodeWithTag("removed.review.screen").assertDoesNotExist()
                    }
                    "tab" -> {
                        touch(one(tab(true, false)), "INVENTORY_TAB")
                        one(tab(true, false)).assertIsSelected()
                        compose.onNodeWithTag("removed.review.screen").assertDoesNotExist()
                    }
                    "pause" -> {
                        s.scenario.moveToState(Lifecycle.State.STARTED)
                        gate(s.scenario.state == Lifecycle.State.STARTED, "ACTUAL_PAUSE")
                    }
                }
                held()
                finish()
            }
            when (action) {
                "close", "back" -> openRemoved(true)
                "tab" -> { openSettings(true); awaitVmIdle(s); openRemoved(true) }
                "pause" -> { s.scenario.moveToState(Lifecycle.State.RESUMED); sameActivity(s); waitTag("removed.review.screen") }
            }
            idle(true)
            sameActivity(s)
            unchanged(s, before, "PREEMPTED_CANONICAL_UNCHANGED")
        }
        check(true)
        awaitList(true)
        prefix(true, 2, false)
        close(true)
        recoveryRoundTrip(true)
        unchanged(s, before, "LIFECYCLE_CANONICAL_FINAL")
    }

    @Test fun actualObservedEmptyAndMalformedRefusalManualRetry() = withSession("normal", "empty") { s ->
        val before = witness(s)
        openSettings(true)
        awaitVmIdle(s)
        openRemoved(true)
        idle(true)
        check(true)
        awaitList(true)
        prefix(true, 0, false)
        checkText("removed.review.empty", "本次未观察到保留的已移除商品。", "OBSERVED_EMPTY")
        close(true)
        unchanged(s, before, "EMPTY_NO_WRITE")
        runBlocking(Dispatchers.IO) {
            s.db.withTransaction {
                val id = s.db.itemDao().insert(ItemEntity(name = "QA malformed", createdAt = at, updatedAt = at, deletedAt = at))
                val db = s.db.openHelper.writableDatabase
                db.execSQL("UPDATE main.item SET name=CAST(X'80' AS TEXT) WHERE id=?", arrayOf(id))
                db.query("SELECT typeof(name),hex(CAST(name AS BLOB)) FROM main.item WHERE id=?", arrayOf(id)).use { c ->
                    gate(c.moveToFirst() && c.getString(0) == "text" && c.getString(1) == "80" && !c.moveToNext(),
                        "MALFORMED_ACTUAL_STORAGE")
                }
            }
        }
        val rawBefore = runBlocking(Dispatchers.IO) { rawWitness(s.db) }
        openRemoved(true)
        idle(true)
        check(true)
        awaitList(true, false)
        checkText("removed.review.unsupported", "保留记录含不支持或超限的数据，未显示部分结果。", "UNSUPPORTED")
        button("removed.review.check", "EXPLICIT_RETRY", "重试")
        awaitList(true, false)
        checkText("removed.review.unsupported", "保留记录含不支持或超限的数据，未显示部分结果。", "UNSUPPORTED_RETRY")
        close(true)
        verifyRaw(rawBefore, runBlocking(Dispatchers.IO) { rawWitness(s.db) })
    }

    @Test fun actualStartupPendingAndExpiredDecisionBlockRemovedRead() {
        verifyEnvironment("normal")
        val db = AppDatabase.get(inst.targetContext)
        val seed = runBlocking(Dispatchers.IO) { seed(db, "startup") }
        fun wire() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("QA-REMOVED-SETTINGS-UI", at) }
        val before = RecoverySnapshotDecoderV1.decode(wire())
        gate(before.rules.isEmpty() && before.memos.none { it.key == "seed_version" }, "VIRGIN_SEED_MEMO")
        withHeldWriter(db) { held, finish ->
            val from = System.currentTimeMillis()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val s = session(scenario, db, seed, "normal")
                gate(s.vm.inventory.value.launchExpiryDecision == LaunchExpiryDecision.PENDING, "STARTUP_PENDING")
                openSettings(true)
                openRemoved(true)
                fun blocked() {
                    checkText("removed.review.blocked", "暂不可查看。请等待初始化或结束当前库存、更新操作。", "STARTUP_BLOCKED")
                    val disabled = one(hasTestTag("removed.review.check"))
                    disabled.assertIsNotEnabled()
                    visibleBounds(disabled, "STARTUP_DISABLED_CHECK", 48f)
                }
                blocked()
                gate(s.vm.inventory.value.launchExpiryDecision == LaunchExpiryDecision.PENDING &&
                    !s.vm.inventory.value.expiredDialogShown, "PENDING_BEFORE_POINTER")
                held()
                compose.onAllNodes(isDialog()).assertCountEquals(0)
                one(hasTestTag("removed.review.check")).performTouchInput { click(center) }
                blocked()
                compose.onAllNodes(isDialog()).assertCountEquals(0)
                held()
                finish()
                compose.waitUntil(30_000) {
                    s.vm.inventory.value.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                        s.vm.inventory.value.expiredDialogShown &&
                        s.vm.inventory.value.expiredOnLaunch.map { it.id } == listOf(requireNotNull(seed.expired)) &&
                        s.vm.settings.value.consentLoaded
                }
                blocked()
                awaitVmIdle(s)
                val seeded = wire()
                verifyExactSeed(before, RecoverySnapshotDecoderV1.decode(seeded), from, System.currentTimeMillis())
                touch(one(tab(true, false)), "EXPIRED_INVENTORY_TAB")
                compose.waitUntil(20_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().size == 1 }
                one(hasText("有 1 件商品已过期") and hasAnyAncestor(isDialog())).assertIsDisplayed()
                one(hasText("QA Active") and hasAnyAncestor(isDialog())).assertIsDisplayed()
                touch(one(hasText("知道了") and hasClickAction() and hasAnyAncestor(isDialog())), "GOT_IT_ONLY")
                awaitReady(s)
                gate(wire().contentEquals(seeded), "STARTUP_ACK_UNCHANGED")
                openSettings(true)
                awaitVmIdle(s)
                openRemoved(true)
                idle(true)
                check(true)
                awaitList(true)
                prefix(true, 2, false)
                close(true)
                gate(wire().contentEquals(seeded), "STARTUP_FINAL_UNCHANGED")
            }
        }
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
        sql.query("PRAGMA main.encoding").use { cur ->
            gate(cur.moveToFirst() && cur.getString(0) == "UTF-8" && !cur.moveToNext(), "RAW_UTF8")
        }
        var remaining = aggregateCap
        fun reserve(bytes: Long) {
            gate(bytes >= 0 && bytes <= remaining, "RAW_AGGREGATE_BOUND")
            remaining -= bytes
        }
        tables.map { spec ->
            val names = mutableListOf<String>()
            sql.query("PRAGMA main.table_info(${quote(spec.name)})").use { cur ->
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
            val rows = sql.query("SELECT $projection FROM main.${quote(spec.name)} LIMIT ?", arrayOf(spec.cap + 1)).use { cur ->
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
                                else -> throw AssertionError("QA_REMOVED_SETTINGS_UI_RAW_UNEXPECTED_TYPE")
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
