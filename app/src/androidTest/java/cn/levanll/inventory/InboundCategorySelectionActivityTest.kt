package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.ui.InboundCategoryQa
import cn.levanll.inventory.ui.InboundUiState
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class InboundCategorySelectionActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun tappedCategoryAppliesBeforeMemoAndStaleRowCannotApply() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val ctx = ins.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && ctx.packageName == "cn.levanll.inventory" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(ctx)
        val rootName = "QA Root"
        val midName = "QA Middle"
        val leafName = "QA Leaf"
        val leaf = runBlocking {
            val cats = CategoryService(db)
            val root = cats.create(null, rootName)
            val mid = cats.create(root, midName)
            cats.create(mid, leafName)
        }
        val fab = hasContentDescription("入库") and hasClickAction()
        val back = hasContentDescription("返回") and hasClickAction()
        val picker = hasText("修改 ›", substring = false) and hasClickAction()
        val leafRow = hasText(leafName, substring = false) and hasClickAction()
        val rootRow = hasText(rootName, substring = false) and hasClickAction()
        val deny = hasText("Don't allow") or hasText("不允许")
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        fun marker(s: String) { Log.i("InvCatPickQa", s) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun state(): InboundUiState {
                var s: InboundUiState? = null
                scenario.onActivity { s = ViewModelProvider(it)[MainViewModel::class.java].inbound.value }
                return requireNotNull(s)
            }
            fun open() {
                waitFor(fab)
                compose.onNode(fab).performClick()
                waitFor(picker)
            }
            fun showPicker() { compose.onNode(picker).performScrollTo().performClick() }
            compose.waitUntil(15_000) {
                compose.onAllNodes(deny).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(fab).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(deny).fetchSemanticsNodes().size == 1) compose.onNode(deny).performClick()
            open()
            compose.onNode(hasSetTextAction() and hasText("例如：牛奶")).performTextReplacement("QA Draft")
            showPicker()
            waitFor(leafRow)
            compose.onNode(leafRow).performScrollTo().performTouchInput { click() }
            assertEquals(leaf, runBlocking { withTimeout(8_000) { InboundCategoryQa.first.await() } })
            assertEquals(leaf, state().categoryId)
            assertEquals("$rootName / $midName / $leafName", state().categoryPath)
            compose.onNodeWithText("保存", substring = false).assertIsEnabled()
            marker("CAT_PICK_APPLIED_BEFORE_MEMO")
            compose.onNode(back).performClick()
            open()
            val afterReopen = state()
            InboundCategoryQa.release.complete(Unit)
            runBlocking { withTimeout(8_000) { InboundCategoryQa.finished.await() } }
            assertEquals(afterReopen, state())
            marker("CAT_PICK_OLD_MEMO_CANNOT_CHANGE_NEW_FORM")

            showPicker()
            waitFor(leafRow)
            scenario.onActivity {
                InboundCategoryQa.hide = leaf
                ViewModelProvider(it)[MainViewModel::class.java].refreshInboundCategories()
            }
            compose.waitUntil(15_000) { state().allCats.none { it.id == leaf } }
            compose.onNode(leafRow).assertDoesNotExist()
            val prior = state()
            scenario.onActivity {
                val vm = ViewModelProvider(it)[MainViewModel::class.java]
                check(vm.inbound.value.allCats.none { category -> category.id == leaf })
                vm.inboundPickCategory(leaf)
            }
            assertEquals(prior, state())
            assertEquals(listOf(leaf), InboundCategoryQa.calls.toList())
            marker("CAT_PICK_SYNTHETIC_REMOVED_ID_IGNORED")
            waitFor(rootRow)
            compose.onNode(rootRow).performScrollTo().performTouchInput { click() }
            assertEquals(rootName, state().categoryPath)
            marker("CAT_PICK_LIVE_ROOT_PATH")
        }
        runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
        }
        marker("CAT_PICK_NO_STOCK_OR_RECORD_WRITES")
    }
}
