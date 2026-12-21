package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.ui.InboundUiState
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.ScanAdoptionQa
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ScanAdoptionOwnershipActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun onlyCurrentAdoptionChangesDraftAndRemembersOnce() {
        val i = InstrumentationRegistry.getInstrumentation()
        val ctx = i.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && ctx.packageName == "cn.levanll.inventory" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val fab = hasContentDescription("入库") and hasClickAction()
        val back = hasContentDescription("返回") and hasClickAction()
        val use = hasText("采用", substring = false) and hasClickAction()
        val decline = hasText("Don't allow") or hasText("不允许")
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        fun marker(s: String) { Log.i("InvAdoptQa", s) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun state(): InboundUiState {
                var s: InboundUiState? = null
                scenario.onActivity { s = ViewModelProvider(it)[MainViewModel::class.java].inbound.value }
                return requireNotNull(s)
            }
            fun open() {
                waitFor(fab)
                compose.onNode(fab).performClick()
                compose.waitUntil(15_000) { !state().initializing && state().openError == null }
            }
            fun leave() { compose.onNode(back).performClick() }
            fun suggest() {
                scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].onBarcodeScanned(ScanAdoptionQa.code) }
                waitFor(use)
            }
            fun tap(): ScanAdoptionQa.Gate {
                val g = ScanAdoptionQa.Gate()
                ScanAdoptionQa.queue(g)
                compose.onNode(use).performScrollTo().performTouchInput { click() }
                runBlocking { withTimeout(8_000) { g.entered.await() } }
                return g
            }
            fun finish(g: ScanAdoptionQa.Gate, expected: Boolean) {
                check(g.release.complete(Unit))
                assertEquals(expected, runBlocking { withTimeout(8_000) { g.finished.await() } })
            }
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(fab).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) compose.onNode(decline).performClick()
            open()
            suggest()
            val old = tap()
            leave()
            open()
            finish(old, false)
            check(state().name.isEmpty() && state().barcode == null && ScanAdoptionQa.memos.isEmpty())
            marker("ADOPTION_REOPEN_DISCARDS_OLD_RESULT")
            suggest()
            val dismiss = tap()
            compose.onNode(hasText("手动填写", substring = false) and hasClickAction()).performClick()
            finish(dismiss, false)
            check(state().scanSuggestion == null && state().name.isEmpty() && ScanAdoptionQa.memos.isEmpty())
            marker("ADOPTION_DISMISS_DISCARDS_OLD_RESULT")
            suggest()
            val edit = tap()
            compose.onNode(hasSetTextAction() and hasText("例如：牛奶")).performScrollTo().performTextReplacement("QA manual")
            finish(edit, false)
            check(state().name == "QA manual" && ScanAdoptionQa.memos.isEmpty())
            marker("ADOPTION_MANUAL_EDIT_NEVER_REMEMBERS_STALE_RESULT")
            val older = tap()
            val latest = tap()
            finish(older, false)
            check(ScanAdoptionQa.memos.isEmpty())
            finish(latest, true)
            check(state().name == "QA Adopted" && state().categoryId == 301L &&
                state().categoryPath == "QA Classify path" && state().scanSuggestion == null)
            assertEquals(listOf(listOf(ScanAdoptionQa.code, "QA Adopted", null, "QA Spec", 301L, "net")),
                ScanAdoptionQa.memos.toList())
            marker("ADOPTION_DOUBLE_TAP_REMEMBERS_ONE_EXACT_TUPLE")
            leave()
        }
    }
}
