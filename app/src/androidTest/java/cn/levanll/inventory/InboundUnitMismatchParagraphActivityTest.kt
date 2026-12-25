package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.ParagraphIntrinsics
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.*
import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.recovery.*
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.*
import kotlinx.coroutines.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil

/** Separate source-backed Paragraph acceptance, never a pixel/glyph paint claim. Original strict class stays intact. */
@OptIn(ExperimentalTestApi::class)
class InboundUnitMismatchParagraphActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val at = 1764979200123L
    private val name = "QZX Unit Witness"
    private val spec = "QZX lot"
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private var expectedFontBits = 0
    private var controlsChecked = false
    private var paragraphChecks = 0
    private data class Session(val scenario: ActivityScenario<MainActivity>, val activity: MainActivity,
        val vm: MainViewModel, val db: AppDatabase, val id: Long)
    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_INBOUND_UNIT_UI_" + stage)
    }
    private fun exact(c: Configuration, mode: String) = c.orientation == Configuration.ORIENTATION_PORTRAIT &&
        c.densityDpi == 320 && ((mode == "normal" && c.screenWidthDp == 400 && c.fontScale.toRawBits() == 1f.toRawBits()) ||
        (mode == "compact" && c.screenWidthDp == 320 && c.fontScale.toRawBits() == 2f.toRawBits()))
    private fun verifyEnvironment(mode: String) {
        expectedFontBits = if (mode == "normal") 1f.toRawBits() else 2f.toRawBits()
        val c = inst.targetContext
        val file = c.getDatabasePath("inventory.db")
        gate(InstrumentationRegistry.getArguments().getString("responsiveGeometryMode") == mode &&
            InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" && Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            c.packageName == "cn.levanll.inventory.next" &&
            (c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 && exact(c.resources.configuration, mode) &&
            listOf(file, File(file.path+"-wal"), File(file.path+"-shm"), File(file.path+"-journal")).none { it.exists() },
            "IDENTITY_VIRGIN_PROFILE")
    }
    private fun awaitVmIdle(s: Session) {
        compose.waitUntil(30_000) { s.vm.viewModelScope.coroutineContext[Job]?.children?.none { !it.isCompleted } == true }
    }
    private fun same(s: Session) {
        s.scenario.onActivity { a ->
            gate(a === s.activity && ViewModelProvider(a)[MainViewModel::class.java] === s.vm, "SAME_ACTIVITY_VM")
        }
    }
    private fun witness(s: Session) = runBlocking(Dispatchers.IO) {
        RecoveryCapture(s.db).capture("QA-INBOUND-UNIT-UI", at)
    }
    private fun unchanged(s: Session, prior: ByteArray, stage: String) = gate(witness(s).contentEquals(prior), stage)
    private fun withSession(mode: String, block: (Session) -> Unit) {
        verifyEnvironment(mode)
        val db = AppDatabase.get(inst.targetContext)
        val id = runBlocking(Dispatchers.IO) {
            db.withTransaction {
                val id = db.itemDao().insert(ItemEntity(name = name, spec = spec, unit = "克", quantity = 500.0,
                    expiryEnabled = true, productionDate = at, shelfLifeDays = 3650, createdAt = at, updatedAt = at))
                db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN, delta = 500.0,
                    beforeQty = 0.0, afterQty = 500.0, createdAt = at))
                db.categoryDao().insertMemo(FormMemoEntity(key = Constants.MEMO_LAST_UNIT, value = "件", updatedAt = at))
                id
            }
        }
        gate(id == 1L, "VIRGIN_SYNTHETIC_ID")
        val before = runBlocking(Dispatchers.IO) {
            RecoverySnapshotDecoderV1.decode(RecoveryCapture(db).capture("QA-INBOUND-UNIT-UI", at))
        }
        gate(sequenceRows(db) == mapOf("item" to 1L, "stock_record" to 1L), "PRELAUNCH_SEQUENCE_PRESENCE")
        val from = System.currentTimeMillis()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var s: Session
            scenario.onActivity { a ->
                gate(exact(a.resources.configuration, mode), "ACTUAL_ACTIVITY_PROFILE")
                s = Session(scenario, a, ViewModelProvider(a)[MainViewModel::class.java], db, id)
            }
            compose.waitUntil(30_000) {
                val v = s.vm.inventory.value
                v.ownsVisibleRows && !v.loading && !v.filterLoadFailed && v.expiredDialogShown &&
                    v.launchExpiryDecision == LaunchExpiryDecision.RESOLVED && v.expiredOnLaunch.isEmpty() &&
                    s.vm.settings.value.consentLoaded && !s.vm.settings.value.updateChannelAvailable &&
                    s.vm.settings.value.updateCheckEnabled == false && s.vm.download.value === DownloadUiState.Idle
            }
            awaitVmIdle(s)
            gate(s.vm.inventory.value.items.map { it.id } == listOf(id) &&
                s.vm.inventory.value.inStockKinds == 1 && s.vm.inventory.value.totalQty == 500.0 &&
                I18n.lang == Lang.ZH, "EXACT_STARTUP_STOCK_AND_LANGUAGE")
            verifyExactStartupSeed(before, RecoverySnapshotDecoderV1.decode(witness(s)), from, System.currentTimeMillis())
            gate(sequenceRows(db) == mapOf("category" to 80L, "category_rule" to 83L,
                "item" to 1L, "stock_record" to 1L), "POSTLAUNCH_SEQUENCE_PRESENCE")
            block(s)
        }
    }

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
    // Exact current duplicate dialog ordinary String Text only: simple renderer,
    // unweighted Material3 Row / scrollable Column children, zero min axes.
    // Source: Compose Foundation 1.6.8 TextStringSimpleNode / ParagraphLayoutCache /
    // LayoutUtils / RowColumnMeasurementHelper; actual resolved versions gated by workflow.
    // The semantic TextLayoutResult has cached actual size but a reconstructed
    // MultiParagraph at full width. Do NOT use that paragraph's width flags as paint evidence.
    private data class Observation(
        val id: Int,
        val bounds: Rect,
        val config: SemanticsConfiguration,
        val layout: TextLayoutResult,
        val densityBits: Int,
        val fontBits: Int,
        val staleAtCapture: Boolean
    )

    private fun noTextSubstitution(config: SemanticsConfiguration): Boolean =
        SemanticsProperties.TextSubstitution !in config &&
            (SemanticsProperties.IsShowingTextSubstitution !in config ||
                config[SemanticsProperties.IsShowingTextSubstitution] == false)

    private fun exactPlainText(config: SemanticsConfiguration, expected: AnnotatedString): Boolean =
        SemanticsProperties.Text in config && config[SemanticsProperties.Text] == listOf(expected)

    private fun sameObservation(before: Observation, after: Observation): Boolean =
        noTextSubstitution(before.config) && noTextSubstitution(after.config) &&
            exactPlainText(before.config, before.layout.layoutInput.text) &&
            exactPlainText(after.config, after.layout.layoutInput.text) &&
            !before.staleAtCapture && !after.staleAtCapture &&
            before.id == after.id && before.bounds == after.bounds &&
            before.layout.size == after.layout.size &&
            before.layout.layoutInput == after.layout.layoutInput &&
            before.layout.layoutInput.fontFamilyResolver === after.layout.layoutInput.fontFamilyResolver &&
            before.densityBits == after.densityBits && before.fontBits == after.fontBits &&
            !before.layout.multiParagraph.intrinsics.hasStaleResolvedFonts &&
            !after.layout.multiParagraph.intrinsics.hasStaleResolvedFonts

    private fun takeObservation(node: SemanticsNodeInteraction, expected: String, label: String): Observation {
        node.assertTextEquals(expected)
        val bounds = visibleBounds(node, label)
        val first = node.fetchSemanticsNode()
        val firstConfig = first.config.copy()
        gate(noTextSubstitution(firstConfig) && exactPlainText(firstConfig, AnnotatedString(expected)) &&
            first.boundsInRoot == bounds, "PARAGRAPH_SUBSTITUTION_OR_DRIFT_" + label)
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            gate(action(layouts), "TEXT_LAYOUT_AVAILABLE_" + label)
        }
        gate(layouts.size == 1, "TEXT_LAYOUT_UNIQUE_" + label)
        val layout = layouts.single()
        val last = node.fetchSemanticsNode()
        val lastConfig = last.config.copy()
        gate(last.id == first.id && last.boundsInRoot == bounds &&
            noTextSubstitution(lastConfig) && exactPlainText(lastConfig, AnnotatedString(expected)),
            "PARAGRAPH_SUBSTITUTION_OR_DRIFT_" + label)
        return Observation(last.id, bounds, lastConfig, layout,
            layout.layoutInput.density.density.toRawBits(), layout.layoutInput.density.fontScale.toRawBits(),
            layout.multiParagraph.intrinsics.hasStaleResolvedFonts)
    }

    private fun actualIntrinsics(text: String, input: TextLayoutInput) = ParagraphIntrinsics(
        text = text,
        style = resolveDefaults(input.style, input.layoutDirection),
        density = input.density,
        fontFamilyResolver = input.fontFamilyResolver
    )

    private fun realParagraph(intrinsics: ParagraphIntrinsics, input: TextLayoutInput): Paragraph {
        val natural = intrinsics.maxIntrinsicWidth
        gate(natural.isFinite() && natural > 0f && natural <= 65536f && !intrinsics.hasStaleResolvedFonts, "PARAGRAPH_INTRINSICS")
        // For exact current plain Text: wrapping, Clip, minLines=1, unweighted
        // child minWidth/minHeight=0. Actual cache min constraints are source-proven.
        val width = ceil(natural).toInt().coerceIn(0, input.constraints.maxWidth)
        gate(width in 1..4096, "PARAGRAPH_WIDTH_BOUND")
        return Paragraph(intrinsics, Constraints(maxWidth = width, maxHeight = input.constraints.maxHeight),
            maxLines = input.maxLines, ellipsis = false)
    }

    private fun boundedSize(p: Paragraph, constraints: Constraints): IntSize? {
        if (!p.width.isFinite() || !p.height.isFinite() ||
            p.width <= 0f || p.height <= 0f || p.width > 4096f || p.height > 4096f) return null
        return constraints.constrain(IntSize(ceil(p.width).toInt(), ceil(p.height).toInt()))
    }

    private fun cacheMatches(p: Paragraph, constraints: Constraints, size: IntSize): Boolean =
        boundedSize(p, constraints) == size

    private data class LineObservation(
        val start: Int, val end: Int, val left: Float, val right: Float, val top: Float, val bottom: Float
    )
    private fun lineFailure(line: LineObservation, previousEnd: Int, width: Float, height: Float, length: Int): String? {
        if (line.start != previousEnd || line.end <= line.start || line.end > length) return "LINE_COVERAGE"
        if (!listOf(line.left, line.right, line.top, line.bottom).all { it.isFinite() } ||
            line.left < 0f || line.right < line.left || line.right > width ||
            line.top < 0f || line.bottom <= line.top || line.bottom > height) return "LINE_EXTENTS"
        return null
    }
    private fun getLine(p: Paragraph, line: Int) =
        LineObservation(p.getLineStart(line), p.getLineEnd(line, visibleEnd = false),
            p.getLineLeft(line), p.getLineRight(line), p.getLineTop(line), p.getLineBottom(line))

    // Shared exact layout predicate: also used by actual positive/negative controls.
    private fun paragraphFailure(p: Paragraph, size: IntSize, length: Int): String? {
        if (boundedSize(p, Constraints()) == null || size.width !in 1..4096 || size.height !in 1..4096) return "SIZE_BOUND"
        if (size.width < p.width) return "WIDTH_OVERFLOW"
        if (size.height < p.height) return "HEIGHT_OVERFLOW"
        if (p.didExceedMaxLines) return "LINES_EXCEEDED"
        if (p.lineCount !in 1..64) return "LINE_COUNT"
        var end = 0
        for (i in 0 until p.lineCount) {
            if (p.isLineEllipsized(i)) return "LINE_ELLIPSIZED"
            val line = getLine(p, i)
            lineFailure(line, end, p.width, p.height, length)?.let { return it }
            end = line.end
        }
        if (end != length) return "LINE_COVERAGE"
        return null
    }

    private fun verifyOracleControls(before: Observation, original: Paragraph, input: TextLayoutInput) {
        gate(!controlsChecked, "PARAGRAPH_CONTROLS_ONCE")
        val noSub = before.config.copy()
        gate(noTextSubstitution(noSub), "PARAGRAPH_CONTROL_POSITIVE_SUBSTITUTION_GUARD")
        // Synthetic configs only: never invoke Set/Show/ClearTextSubstitution.
        val absentFalse = noSub.copy().apply { this[SemanticsProperties.IsShowingTextSubstitution] = false }
        gate(noTextSubstitution(absentFalse) && sameObservation(before, before.copy(config = absentFalse)),
            "PARAGRAPH_CONTROL_ABSENT_FALSE")
        val sameHidden = noSub.copy().apply {
            this[SemanticsProperties.TextSubstitution] = input.text
            this[SemanticsProperties.IsShowingTextSubstitution] = false
        }
        val otherShown = noSub.copy().apply {
            this[SemanticsProperties.TextSubstitution] = AnnotatedString("QA substituted")
            this[SemanticsProperties.IsShowingTextSubstitution] = true
        }
        val orphanShown = noSub.copy().apply { this[SemanticsProperties.IsShowingTextSubstitution] = true }
        listOf(sameHidden, otherShown, orphanShown).forEach { bad ->
            val substituted = before.copy(config = bad)
            gate(!noTextSubstitution(bad) && !sameObservation(before, substituted) && !sameObservation(substituted, before),
                "PARAGRAPH_CONTROL_SUBSTITUTION_REFUSED")
        }
        gate(!sameObservation(before, before.copy(id = before.id xor 1)) &&
            !sameObservation(before, before.copy(fontBits = before.fontBits xor 1)) &&
            !sameObservation(before, before.copy(staleAtCapture = true)),
            "PARAGRAPH_CONTROL_IDENTITY_DRIFT")
        val otherText = noSub.copy().apply { this[SemanticsProperties.Text] = listOf(AnnotatedString("QA different")) }
        gate(!exactPlainText(otherText, input.text) && !sameObservation(before, before.copy(config = otherText)),
            "PARAGRAPH_CONTROL_TEXT_MISMATCH")
        gate(cacheMatches(original, input.constraints, before.layout.size) &&
            !cacheMatches(original, input.constraints, IntSize(before.layout.size.width + 1, before.layout.size.height)),
            "PARAGRAPH_CONTROL_CACHE_MISMATCH")

        // Actual Paragraph at same resolved font/density, not a guessed tiny width.
        val text = "QA\nQA"
        val intrinsics = actualIntrinsics(text, input)
        gate(!intrinsics.hasStaleResolvedFonts, "PARAGRAPH_CONTROL_FONTS")
        val width = ceil(intrinsics.maxIntrinsicWidth).toInt()
        gate(width in 1..4096 && intrinsics.maxIntrinsicWidth.isFinite(), "PARAGRAPH_CONTROL_WIDTH")
        val natural = Paragraph(intrinsics, Constraints(maxWidth = width), maxLines = Int.MAX_VALUE, ellipsis = false)
        val naturalSize = requireNotNull(boundedSize(natural, Constraints(maxWidth = width)))
        gate(natural.height > 1f && natural.lineCount >= 2 && paragraphFailure(natural, naturalSize, text.length) == null,
            "PARAGRAPH_CONTROL_MULTILINE_POSITIVE")
        val tinyConstraints = Constraints(maxWidth = width, maxHeight = 1)
        val tiny = Paragraph(intrinsics, tinyConstraints, maxLines = Int.MAX_VALUE, ellipsis = false)
        val tinySize = requireNotNull(boundedSize(tiny, tinyConstraints))
        gate(tiny.height > 1f && tinySize.height == 1 && paragraphFailure(tiny, tinySize, text.length) == "HEIGHT_OVERFLOW",
            "PARAGRAPH_CONTROL_HEIGHT_OVERFLOW")
        val ellipsis = Paragraph(intrinsics, Constraints(maxWidth = width), maxLines = 1, ellipsis = true)
        val ellipseSize = requireNotNull(boundedSize(ellipsis, Constraints(maxWidth = width)))
        val exceeded = ellipsis.didExceedMaxLines
        val ellipsized = (0 until ellipsis.lineCount).any { ellipsis.isLineEllipsized(it) }
        gate((exceeded || ellipsized) && paragraphFailure(ellipsis, ellipseSize, text.length) ==
            (if (exceeded) "LINES_EXCEEDED" else "LINE_ELLIPSIZED"), "PARAGRAPH_CONTROL_EXPLICIT_ELLIPSIS")
        val line = getLine(natural, 0)
        gate(lineFailure(line, 0, natural.width, natural.height, text.length) == null &&
            lineFailure(line.copy(right = natural.width + 1f), 0, natural.width, natural.height, text.length) == "LINE_EXTENTS" &&
            lineFailure(line.copy(start = 1), 0, natural.width, natural.height, text.length) == "LINE_COVERAGE",
            "PARAGRAPH_CONTROL_EXTENTS_COVERAGE")
        gate(!intrinsics.hasStaleResolvedFonts, "PARAGRAPH_CONTROL_FONTS")
        controlsChecked = true
    }

    private fun fullText(node: SemanticsNodeInteraction, expected: String, label: String) {
        node.assertTextEquals(expected)
        visibleBounds(node, label)
        val before = takeObservation(node, expected, label)
        val input = before.layout.layoutInput
        gate(input.text == AnnotatedString(expected) && expected.isNotBlank() &&
            input.placeholders.isEmpty() && input.softWrap && input.overflow == TextOverflow.Clip &&
            input.maxLines == Int.MAX_VALUE && input.layoutDirection == LayoutDirection.Ltr &&
            before.densityBits == 2f.toRawBits() && before.fontBits == expectedFontBits &&
            input.constraints.minWidth == 0 && input.constraints.minHeight == 0 &&
            input.constraints.hasBoundedWidth && input.constraints.maxWidth in 1..4096 &&
            (!input.constraints.hasBoundedHeight || input.constraints.maxHeight in 1..4096) &&
            before.layout.size.width in 1..4096 && before.layout.size.height in 1..4096 &&
            !before.staleAtCapture && !before.layout.multiParagraph.intrinsics.hasStaleResolvedFonts,
            "PARAGRAPH_EXACT_INPUT_" + label)
        // Resolve and reconstruct on UI thread, using the actual resolver and actual
        // density/constraints. No alternate renderer, no translation, no test seam.
        val intrinsics = compose.runOnIdle { actualIntrinsics(expected, input) }
        compose.runOnIdle {
            val p = realParagraph(intrinsics, input)
            gate(cacheMatches(p, input.constraints, before.layout.size) &&
                abs(before.bounds.width - before.layout.size.width.toFloat()) <= 1f &&
                abs(before.bounds.height - before.layout.size.height.toFloat()) <= 1f,
                "PARAGRAPH_MEASURED_CACHE_" + label)
            val failure = paragraphFailure(p, before.layout.size, expected.length)
            gate(failure == null, "PARAGRAPH_" + (failure ?: "OK") + "_" + label)
            if (!controlsChecked) verifyOracleControls(before, p, input)
            gate(!intrinsics.hasStaleResolvedFonts && !before.layout.multiParagraph.intrinsics.hasStaleResolvedFonts,
                "PARAGRAPH_FONT_DRIFT_" + label)
        }
        val after = takeObservation(node, expected, label)
        compose.runOnIdle {
            gate(sameObservation(before, after) && !intrinsics.hasStaleResolvedFonts &&
                after.layout.layoutInput.text == AnnotatedString(expected),
                "PARAGRAPH_RECHECK_" + label)
        }
        ++paragraphChecks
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
    private fun changeLanguage(zh: Boolean) {
        val n = one(hasText(if (zh) "English" else "中文") and hasClickAction()).performScrollTo()
        touch(n, "SETTINGS_LANGUAGE")
        compose.waitUntil(10_000) { (I18n.lang == Lang.ZH) == zh }
    }

    private fun currentIme(s: Session): Boolean {
        var visible = false
        s.scenario.onActivity { a ->
            gate(a === s.activity, "IME_ACTIVITY")
            visible = a.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        }
        return visible
    }
    /** Observe natural Activity IME only. No force/show/input-mode change. */
    private fun settleIme(s: Session) {
        var hiddenSince = 0L
        var sentBack = false
        val end = android.os.SystemClock.uptimeMillis() + 8_000L
        while (android.os.SystemClock.uptimeMillis() < end) {
            if (currentIme(s)) {
                hiddenSince = 0L
                if (!sentBack) {
                    inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    sentBack = true
                }
            } else {
                if (hiddenSince == 0L) hiddenSince = android.os.SystemClock.uptimeMillis()
                if (android.os.SystemClock.uptimeMillis() - hiddenSince >= 900L) return
            }
            Thread.sleep(100L)
        }
        gate(false, "NATURAL_IME_NOT_SETTLED")
    }
    private fun openManual(s: Session, zh: Boolean) {
        touch(one(hasContentDescription(if (zh) "入库" else "Add Stock") and hasClickAction()), "FAB")
        compose.waitUntil(20_000) {
            val v=s.vm.inbound.value
            !v.initializing && v.openError == null &&
                compose.onAllNodes(hasSetTextAction() and hasText(if (zh) "例如：牛奶" else "e.g. Milk")).fetchSemanticsNodes().size == 1
        }
        gate(s.vm.inbound.value.existingItemId == null, "FRESH_UNBOUND")
    }
    private fun replaceField(hint: String, value: String, stage: String) {
        val field = one(hasSetTextAction() and hasText(hint)).performScrollTo()
        field.performTextReplacement(value)
        val observed = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
            .filter { it.config[SemanticsProperties.EditableText].text == value }
        gate(observed.size == 1, "EDITABLE_" + stage)
    }
    private fun chooseUnit(s: Session, zh: Boolean, fromRaw: String, fromText: String, toRaw: String, toText: String) {
        gate(s.vm.inbound.value.unit == fromRaw, "UNIT_BEFORE")
        val before = RecoverySnapshotDecoderV1.decode(witness(s))
        val row = one(hasText(fromText) and hasClickAction()).performScrollTo()
        touch(row, "UNIT_OPEN")
        touch(one(hasText(toText) and hasClickAction()), "UNIT_OPTION")
        compose.waitUntil(10_000) { s.vm.inbound.value.unit == toRaw }
        awaitVmIdle(s)
        val after = RecoverySnapshotDecoderV1.decode(witness(s))
        val key = Constants.MEMO_LAST_UNIT
        val memo = after.memos.singleOrNull { it.key == key }
        gate(memo != null && memo.value == toRaw && memo.updatedAt >= at &&
            after.memos.filterNot { it.key == key } == before.memos.filterNot { it.key == key } &&
            after.copy(memos = before.memos) == before, "ONLY_EXPLICIT_UNIT_PREFERENCE")
        gate(s.vm.inbound.value.existingItemId == null, "UNIT_UNBOUND")
    }
    private fun quantity(s: Session, zh: Boolean, label: String, value: String) {
        val action = if (zh) "输入精确数量" else "Enter exact quantity"
        touch(one(hasText(action) and hasClickAction()).performScrollTo(), "EXACT_QTY_OPEN")
        val field = one(hasSetTextAction() and hasText(if (zh) "数量（$label）" else "Quantity ($label)"))
        field.performTextReplacement(value)
        gate(field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text == value, "EXACT_QTY_DRAFT")
        touch(one(hasText(if (zh) "应用" else "Apply") and hasClickAction()), "EXACT_QTY_APPLY")
        compose.waitUntil(10_000) { s.vm.inbound.value.qty == value.toDouble() }
        settleIme(s)
    }
    private fun expectDraft(s: Session, rawUnit: String, qty: Double) {
        val v = s.vm.inbound.value
        gate(v.name == name && v.spec == spec && v.unit == rawUnit && v.qty == qty &&
            v.existingItemId == null && v.barcode == null && !v.expiryEnabled && !v.saving &&
            !v.selectingSuggestion && !v.lookingUp && !v.showScanner && v.scanSuggestion == null &&
            v.nameConflict == null && v.categoryId == null, "EXACT_MANUAL_DRAFT")
        same(s)
    }
    private fun saveDuplicate(s: Session, zh: Boolean): InboundDuplicateDecision {
        gate(!currentIme(s), "PRE_SAVE_IME")
        touch(one(hasText(if (zh) "保存" else "Save") and hasClickAction()), "SAVE_MANUAL")
        compose.waitUntil(30_000) { s.vm.inbound.value.dupPayload != null && !s.vm.inbound.value.saving }
        val d = requireNotNull(s.vm.inbound.value.dupPayload)
        gate(d.existingId == s.id && d.existingQty == 500.0 && d.stockUnit == "克" &&
            s.vm.inbound.value.existingItemId == null, "EXACT_DUPLICATE_UNBOUND")
        return d
    }
    private fun verifyLabel(tag: String, expected: String, bounds: Rect) {
        val n = one(hasAnyAncestor(hasTestTag(tag)) and hasText(expected) and
            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), true)
        val b = visibleBounds(n, "ACTION_LABEL")
        gate(b.left >= bounds.left && b.right <= bounds.right && b.top >= bounds.top && b.bottom <= bounds.bottom,
            "ACTION_LABEL_CONTAINED")
        fullText(n, expected, "ACTION_LABEL")
    }
    private fun message(text: String, label: String) =
        fullText(one(hasText(text) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), true)
            .performScrollTo(), text, label)
    private fun dialog(s: Session, zh: Boolean, d: InboundDuplicateDecision, mismatch: Boolean, value: Int) {
        gate(!currentIme(s) && s.vm.inbound.value.dupPayload === d && d.canAppend == !mismatch, "ACTUAL_DECISION")
        val a = one(hasTestTag("inbound.duplicate.append"))
        val b = one(hasTestTag("inbound.duplicate.separate")).assertIsEnabled()
        val c = one(hasTestTag("inbound.duplicate.edit")).assertIsEnabled()
        if (mismatch) a.assertIsNotEnabled() else a.assertIsEnabled()
        val aa = visibleBounds(a, "APPEND", 48f); val bb = visibleBounds(b, "SEPARATE", 48f); val cc = visibleBounds(c, "EDIT", 48f)
        gate(aa.bottom <= bb.top + 1f && bb.bottom <= cc.top + 1f, "ACTION_DISJOINT")
        verifyLabel("inbound.duplicate.append", if (zh) "追加数量" else "Add quantity", aa)
        verifyLabel("inbound.duplicate.separate", if (zh) "另建规格" else "Create separate spec", bb)
        verifyLabel("inbound.duplicate.edit", if (zh) "返回修改" else "Return to edit", cc)
        message(if (zh) "当前库存：500 克" else "Current stock: 500 g", "STOCK_UNIT")
        val unit = if (mismatch) (if (zh) "瓶" else "bottle") else (if (zh) "克" else "g")
        message(if (zh) "本次填写：$value $unit" else "Your entry: $value $unit", "DRAFT_UNIT")
        if (mismatch) message(if (zh) "单位不同，未入库。不会自动换算；请返回修改单位并重新核对数量，或另建规格。"
            else "The units differ. Nothing was added. No automatic conversion is made. Return to edit the unit and check the quantity again, or create a separate spec.", "MISMATCH_EXACT_COPY")
    }
    private fun closeManual(s: Session, zh: Boolean) {
        touch(one(hasContentDescription(if (zh) "返回" else "Back") and hasClickAction()), "FORM_BACK", 48f)
        compose.waitUntil(20_000) { compose.onAllNodes(hasContentDescription(if (zh) "入库" else "Add Stock") and hasClickAction()).fetchSemanticsNodes().size == 1 }
        awaitVmIdle(s)
    }
    @Test fun actualParagraphNormalBilingualMismatchAndExpiryRefusal() = functional("normal")
    @Test fun actualParagraphCompactBilingualMismatchAndExpiryRefusal() = functional("compact")
    private fun functional(mode: String) = withSession(mode) { s ->
        for (zh in listOf(true, false)) {
            if (!zh) {
                val baseline = witness(s)
                openSettings(true)
                changeLanguage(false)
                touch(one(hasContentDescription("Back") and hasClickAction()), "SETTINGS_BACK", 48f)
                touch(one(tab(false, false)), "INVENTORY_TAB")
                one(tab(false, false)).assertIsSelected()
                awaitVmIdle(s)
                unchanged(s, baseline, "LANGUAGE_ONLY")
            }
            openManual(s, zh)
            replaceField(if (zh) "例如：牛奶" else "e.g. Milk", name, "NAME")
            replaceField(if (zh) "例如：全脂 250ml" else "e.g. Whole 250ml", spec, "SPEC")
            settleIme(s)
            compose.waitUntil(20_000) { s.vm.inbound.value.suggests.any { it.id == s.id } }
            awaitVmIdle(s)
            val from = if (zh) "件" else "克"
            chooseUnit(s, zh, from, if (zh) "件" else "g", "瓶", if (zh) "瓶" else "bottle")
            quantity(s, zh, if (zh) "瓶" else "bottle", "2")
            expectDraft(s, "瓶", 2.0)
            val before = witness(s)
            val d = saveDuplicate(s, zh)
            dialog(s, zh, d, true, 2)
            one(hasTestTag("inbound.duplicate.append")).performTouchInput { click(center) }
            compose.waitForIdle()
            gate(s.vm.inbound.value.dupPayload === d && !s.vm.inbound.value.saving, "DISABLED_PHYSICAL_TAP")
            unchanged(s, before, "MISMATCH_NO_DML")
            button("inbound.duplicate.edit", "RETURN_EDIT")
            compose.waitUntil(10_000) { s.vm.inbound.value.dupPayload == null }
            expectDraft(s, "瓶", 2.0)
            unchanged(s, before, "EDIT_NO_DML")
            val next = saveDuplicate(s, zh)
            gate(next !== d, "FRESH_DUPLICATE")
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(10_000) { s.vm.inbound.value.dupPayload == null }
            expectDraft(s, "瓶", 2.0)
            unchanged(s, before, "SYSTEM_BACK_NO_DML")
            chooseUnit(s, zh, "瓶", if (zh) "瓶" else "bottle", "克", if (zh) "克" else "g")
            quantity(s, zh, if (zh) "克" else "g", "125")
            expectDraft(s, "克", 125.0)
            val matchingBefore = witness(s)
            val match = saveDuplicate(s, zh)
            dialog(s, zh, match, false, 125)
            button("inbound.duplicate.append", "SAME_UNIT_ACTUAL_APPEND")
            compose.waitUntil(30_000) { s.vm.inbound.value.expiryBatchConflict && !s.vm.inbound.value.saving }
            gate(s.vm.inbound.value.existingItemId == null && s.vm.inbound.value.dupPayload == null, "EXPIRY_REFUSAL_UNBOUND")
            one(hasText(if (zh) "不能合并保质期不同的批次" else "Expiry details do not match")).assertIsDisplayed()
            touch(one(hasText(if (zh) "返回当前表单" else "Back to this form") and hasClickAction()), "EXPIRY_BACK")
            compose.waitUntil(10_000) { !s.vm.inbound.value.expiryBatchConflict }
            expectDraft(s, "克", 125.0)
            unchanged(s, matchingBefore, "SAME_UNIT_EXPIRY_NO_DML")
            closeManual(s, zh)
            unchanged(s, matchingBefore, "FORM_CLOSE_NO_DML")
        }
        // Per language: mismatch has 3 labels + stock/draft/warning, matching has 3 + stock/draft.
        gate(controlsChecked && paragraphChecks == 22, "PARAGRAPH_ALL_22_AND_CONTROLS")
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

    private fun sequenceRows(db: AppDatabase): Map<String, Long> = runBlocking(Dispatchers.IO) {
        db.withTransaction {
            val result = linkedMapOf<String, Long>()
            db.openHelper.readableDatabase.query("SELECT name,seq FROM main.sqlite_sequence ORDER BY name").use { c ->
                while (c.moveToNext()) {
                    gate(result.size < 5 && c.getType(0) == android.database.Cursor.FIELD_TYPE_STRING &&
                        c.getType(1) == android.database.Cursor.FIELD_TYPE_INTEGER, "SEQUENCE_TYPED_BOUND")
                    gate(result.put(c.getString(0), c.getLong(1)) == null, "SEQUENCE_UNIQUE")
                }
            }
            result
        }
    }
    private fun verifyExactStartupSeed(before: RecoverySnapshotV1, after: RecoverySnapshotV1, from: Long, until: Long) {
        gate(categories.size == 80 && categories.map { it.path }.toSet().size == 80 &&
            rules.size == 83 && rules.map { it.token }.toSet().size == 83, "EXPECTED_SEED_FIXTURE")
        gate(before.categories.isEmpty() && before.rules.isEmpty() && before.barcodes.isEmpty() &&
            before.memos == listOf(RecoveryFormMemoRow(Constants.MEMO_LAST_UNIT, "件", at)) &&
            before.sequences == RecoverySequences(0L, 1L, 1L, 0L, 0L) &&
            before.items == listOf(RecoveryItemRow(1L, name, spec, "克", null, null, 500.0, 0.0,
                null, null, true, at, 3650, at, at, null)) &&
            before.records == listOf(RecoveryStockRecordRow(1L, 1L, RecType.IN, 500.0, 0.0, 500.0,
                null, null, null, null, at)), "EXACT_PRELAUNCH_SYNTHETIC")
        gate(after.categories.size == 80 && after.rules.size == 83, "ACTUAL_SEED_COUNTS")
        val seedMemo = after.memos.singleOrNull { it.key == "seed_version" }
        gate(seedMemo != null && seedMemo.value == "2" && seedMemo.updatedAt in from..until, "SEED_VERSION_AND_TIME")
        val exactSeedMemo = requireNotNull(seedMemo)
        val seededAt = exactSeedMemo.updatedAt
        val byPath = mutableMapOf<String, Long>()
        categories.forEachIndexed { index, expected ->
            val id = index + 1L
            val row = after.categories.singleOrNull { it.id == id }
            val parentPath = expected.path.substringBeforeLast("/", "")
            val parentId = if (parentPath.isEmpty()) null else requireNotNull(byPath[parentPath])
            gate(row == RecoveryCategoryRow(id, expected.path.substringAfterLast("/"), parentId,
                expected.depth, "system", null, expected.sort, seededAt), "EXACT_SEED_CATEGORY")
            gate(byPath.put(expected.path, id) == null, "SEED_CATEGORY_PATH_UNIQUE")
        }
        rules.forEachIndexed { index, expected ->
            val id = index + 1L
            val row = after.rules.singleOrNull { it.id == id }
            gate(row == RecoveryCategoryRuleRow(id, expected.token, requireNotNull(byPath[expected.path]),
                expected.weight, "system", 1, seededAt), "EXACT_SEED_RULE")
        }
        gate(after == before.copy(
            categories = after.categories, rules = after.rules,
            memos = (before.memos + exactSeedMemo).sortedBy { it.key },
            sequences = before.sequences.copy(category = 80L, categoryRule = 83L)
        ), "ONLY_EXACT_STARTUP_SEED_DELTA")
    }

}
