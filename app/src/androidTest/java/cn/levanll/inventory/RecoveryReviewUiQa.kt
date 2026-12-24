package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.LaunchExpiryDecision
import cn.levanll.inventory.ui.DownloadUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import java.io.File
import kotlin.math.abs

/** QA-only actual Compose interaction helpers, no production test hook. */
@OptIn(ExperimentalTestApi::class)
internal class RecoveryReviewUiQa(private val compose: ComposeTestRule) {
    val inst = InstrumentationRegistry.getInstrumentation()
    val context = inst.targetContext
    val mode = InstrumentationRegistry.getArguments().getString("responsiveGeometryMode") ?: error("Missing fixed mode")
    val at = System.currentTimeMillis()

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
            listOf(path, File(path.path + "-wal"), File(path.path + "-shm"), File(path.path + "-journal")).none { it.exists() })
    }

    fun snapshot(db: AppDatabase) = runBlocking(Dispatchers.IO) {
        RecoveryCapture(db).capture("synthetic-recovery-review-ui", at)
    }

    fun awaitReady(vm: MainViewModel) {
        compose.waitUntil(20_000) {
            val inv = vm.inventory.value
            val st = vm.settings.value
            inv.ownsVisibleRows && !inv.loading && inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                inv.expiredDialogShown && inv.expiredOnLaunch.isEmpty() && st.consentLoaded &&
                !st.updateChannelAvailable && st.updateCheckEnabled == false && st.currentVersion == "1.4.0" &&
                vm.download.value === DownloadUiState.Idle
        }
    }

    fun role(value: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, value)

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

    fun waitTag(tag: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
    }

    fun openSettings(zh: Boolean) {
        val tab = hasText(if (zh) "统计" else "Stats") and role(Role.Tab)
        compose.onAllNodes(tab).assertCountEquals(1)
        touch(compose.onNode(tab), "Stats tab")
        compose.onNode(tab).assertIsSelected()
        val settings = hasContentDescription(if (zh) "设置" else "Settings") and role(Role.Button)
        compose.waitUntil(10_000) { compose.onAllNodes(settings).fetchSemanticsNodes().size == 1 }
        touch(compose.onNode(settings), "Settings entry")
        waitTag("settings.version")
    }

    fun assertDisclaimer(zh: Boolean) {
        val noMigration = if (zh) "旧版不会被覆盖，Next 不会读取或迁移旧版数据。"
            else "It does not overwrite the old edition, read its data, or migrate it."
        val noBackup = if (zh) "当前不支持备份、导出或恢复。"
            else "Backup, export and restore are not supported currently."
        compose.onNodeWithText(noMigration, substring = true).performScrollTo()
            .assertIsDisplayed().assert(hasText(noBackup, substring = true))
    }

    fun openReview(zh: Boolean) {
        waitTag("settings.recovery.review")
        val label = if (zh) "本地恢复合约检查" else "Local recovery contract review"
        val entry = compose.onNodeWithTag("settings.recovery.review").performScrollTo()
        visibleBounds(entry, "Settings review entry", 48f)
        fullText(compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("settings.recovery.review")), useUnmergedTree = true), "Settings review label", label)
        touch(entry, "Settings review center", 48f)
        waitTag("recovery.review.screen")
        compose.onAllNodesWithTag("settings.version").assertCountEquals(0)
    }

    fun reviewText(tag: String, expected: String, measure: Boolean = true) {
        val full = "recovery.review.$tag"
        compose.onNodeWithTag("recovery.review.list").performScrollToNode(hasTestTag(full))
        val node = compose.onNodeWithTag(full)
        if (measure) fullText(node, tag, expected)
        else node.assertTextEquals(expected).assertIsDisplayed()
    }

    fun idle(zh: Boolean) {
        reviewText("idle", if (zh) "尚未检查。点击下方按钮开始。" else "Not checked yet. Use the button below to begin.")
        compose.onNodeWithTag("recovery.review.check").assertTextEquals(if (zh) "开始检查" else "Check now").assertIsEnabled()
        compose.onAllNodesWithTag("recovery.review.ready").assertCountEquals(0)
        compose.onAllNodesWithTag("recovery.review.unavailable").assertCountEquals(0)
        compose.onAllNodesWithTag("recovery.review.loading").assertCountEquals(0)
    }

    fun check() {
        touch(compose.onNodeWithTag("recovery.review.check"), "manual review", 48f)
    }

    fun awaitTerminal() {
        val terminalButton = hasTestTag("recovery.review.check") and
            (hasText("重新检查") or hasText("Check again"))
        compose.waitUntil(20_000) { compose.onAllNodes(terminalButton).fetchSemanticsNodes().size == 1 }
        compose.onNode(terminalButton).assertIsEnabled()
    }

    fun closeReview() {
        touch(compose.onNodeWithTag("recovery.review.close"), "review close", 48f)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("recovery.review.screen").fetchSemanticsNodes().isEmpty() }
        waitTag("settings.version")
    }

    fun changeLanguage(zh: Boolean) {
        val button = compose.onNodeWithText(if (zh) "English" else "中文").performScrollTo()
        // zh is the desired new language, current UI uses opposite self-label.
        touch(button, "language")
        compose.waitUntil(10_000) { (I18n.lang == Lang.ZH) == zh }
    }

    fun scopeText(zh: Boolean): LinkedHashMap<String, String> = linkedMapOf(
        "title" to if (zh) "本地恢复合约检查" else "Local recovery contract review",
        "scope" to if (zh) "手动按现有恢复合约检查 Next 当前库存数据库。" else "Manually review the current Next inventory database against the existing recovery contract.",
        "memory" to if (zh) "检查在本机内存读取合约所需的完整记录，包括私密字段。" else "The check reads complete records required by the contract in local memory, including private fields.",
        "privacy" to if (zh) "仅显示发现类别及数量，不显示原始记录，不导出、不上传。" else "Only finding categories and counts are shown. No raw records, export or upload.",
        "limits" to if (zh) "检查有数据量上限；异常或超限时不会显示部分结果。" else "The check has data limits. Invalid or excessive data produces no partial result.",
        "safety" to if (zh) "这不是备份、导出、恢复或恢复安全证明。不会修改库存。" else "This is not a backup, export, restore or proof of restore safety. It does not change stock."
    )

    /** Full actual viewport traversal, all and only exact tags and text. */
    fun entireReview(expected: Map<String, String>, measure: Boolean = true) {
        val listTag = "recovery.review.list"
        val list = compose.onNodeWithTag(listTag)
        val values = expected.mapKeys { "recovery.review.${it.key}" }
        val seen = linkedSetOf<String>()
        val ancestor = hasAnyAncestor(hasTestTag(listTag))
        fun visible(node: androidx.compose.ui.semantics.SemanticsNode, view: Rect): Boolean {
            val b = node.boundsInRoot
            return b.width > 0f && b.height > 0f && b.left < view.right &&
                b.right > view.left && b.top < view.bottom && b.bottom > view.top
        }
        fun visibleTags(): Set<String> {
            val view = list.fetchSemanticsNode().boundsInRoot
            val tags = compose.onAllNodes(ancestor and SemanticsMatcher.keyIsDefined(SemanticsProperties.TestTag),
                useUnmergedTree = true).fetchSemanticsNodes().filter { visible(it, view) }
            val current = tags.map { it.config[SemanticsProperties.TestTag] }
            assertEquals(current.size, current.toSet().size)
            assertTrue("unexpected raw/stale/partial data or scope tag", current.all { it in values })
            assertTrue(current.isNotEmpty())
            for (node in compose.onAllNodes(ancestor and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
                useUnmergedTree = true).fetchSemanticsNodes().filter { visible(it, view) }) {
                val texts = node.config[SemanticsProperties.Text].map { it.text }
                assertTrue("unexpected visible text in review", texts.all { it in values.values })
            }
            seen += current
            return current.toSet()
        }
        fun position(): Pair<Float, Float> {
            val axis = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            return axis.value().let { value ->
                axis.maxValue().let { max ->
                    assertTrue(value.isFinite() && max.isFinite() && value >= 0f && max >= value)
                    value to max
                }
            }
        }
        list.performScrollToIndex(0)
        compose.waitForIdle()
        var p = position()
        assertEquals("actual list begins at zero", 0f, p.first, 0.00001f)
        var previous = visibleTags()
        var reachedEnd = p.first == p.second
        repeat(100) {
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
        assertEquals(values.keys, seen)
        // Independently reach every expected exact text and inspect actual layout.
        expected.forEach { (tag, text) -> reviewText(tag, text, measure) }
    }
}
