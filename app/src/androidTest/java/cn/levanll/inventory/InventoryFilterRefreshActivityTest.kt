package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class InventoryFilterRefreshActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun rapidFilterChangesSettleBothSectionsToTheCurrentPair() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }
        val db = AppDatabase.get(context)
        val cats = CategoryService(db)
        val inventory = InventoryService(db)
        val categoryNames = listOf("QA Alpha", "QA Beta")
        data class Seed(val root: Long, val live: Long, val used: Long, val liveName: String, val usedName: String)
        val seeds = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            categoryNames.flatMap { category ->
                val root = cats.create(null, category)
                listOf("amber", "teal").map { token ->
                    val liveName = "$category $token live"
                    val usedName = "$category $token used"
                    val live = inventory.inbound(InboundInput(name = liveName, spec = "QA",
                        unit = "件", qty = 1.0, categoryId = root)).itemId
                    val used = inventory.inbound(InboundInput(name = usedName, spec = "QA",
                        unit = "件", qty = 1.0, categoryId = root)).itemId
                    assertEquals(0.0, inventory.adjustQuantity(used, -1.0), 0.0)
                    Seed(root, live, used, liveName, usedName)
                }
            }
        }
        val ids = seeds.flatMap { listOf(it.live, it.used) }
        assertEquals(8, ids.toSet().size)
        val before = runBlocking {
            ids.map { requireNotNull(db.itemDao().getById(it)) } to db.recordDao().listAllForExport()
        }
        val role = androidx.compose.ui.semantics.SemanticsProperties.Role
        val group = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange
        ) and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.SelectableGroup)
        val vertical = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
        fun chip(name: String) = hasText(name) and SemanticsMatcher.expectValue(
            role, androidx.compose.ui.semantics.Role.RadioButton)
        fun stock(name: String) = SemanticsMatcher.expectValue(role, androidx.compose.ui.semantics.Role.Button) and
            hasContentDescription("Add stock: $name (QA)")
        val search = hasSetTextAction()
        val expected = seeds[2]
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodes(group).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) {
                compose.onNode(decline).performClick()
            }
            compose.waitUntil(15_000) { compose.onAllNodes(group).fetchSemanticsNodes().size == 1 }
            fun select(name: String) {
                val matcher = chip(name)
                compose.onNode(group).performScrollToNode(matcher)
                compose.onNode(matcher).assertIsDisplayed().performClick()
            }
            fun scrollTo(matcher: SemanticsMatcher): SemanticsNodeInteraction {
                compose.onNode(vertical).performScrollToNode(matcher)
                return compose.onNode(matcher).assertIsDisplayed()
            }
            val expand = hasClickAction() and hasContentDescription("Expand used-up")
            compose.waitUntil(15_000) {
                var ready = false
                scenario.onActivity { activity ->
                    val state = ViewModelProvider(activity)[MainViewModel::class.java].inventory.value
                    ready = state.items.size == 4 && state.usedUp.size == 4
                }
                ready
            }
            scrollTo(expand).performClick()
            for ((category, token) in listOf("QA Alpha" to "amber", "QA Beta" to "teal",
                "QA Alpha" to "teal", "QA Beta" to "amber")) {
                select(category)
                compose.onNode(search).performTextReplacement(token)
            }
            compose.onNode(chip("QA Beta")).assertIsSelected()
            compose.onNode(search).assertTextContains("amber")
            compose.waitUntil(15_000) {
                var ready = false
                scenario.onActivity { activity ->
                    val state = ViewModelProvider(activity)[MainViewModel::class.java].inventory.value
                    ready = state.keyword == "amber" && state.selectedCat == expected.root &&
                        state.items.map { it.id } == listOf(expected.live) &&
                        state.usedUp.map { it.id } == listOf(expected.used)
                }
                ready
            }
            scrollTo(stock(expected.liveName))
            scrollTo(hasText("Used up · 1") and hasContentDescription("Collapse used-up"))
            scrollTo(hasText(expected.usedName, substring = false))
            scrollTo(stock(expected.liveName))
        }
        val after = runBlocking {
            ids.map { requireNotNull(db.itemDao().getById(it)) } to db.recordDao().listAllForExport()
        }
        assertEquals(before, after)
    }
}
