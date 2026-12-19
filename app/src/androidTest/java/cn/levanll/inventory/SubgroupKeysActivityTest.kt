package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SubgroupKeysActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun similarPathsCollapseIndependentlyWithoutChangingStock() {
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
        val (firstId, secondId) = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            fun input(name: String, category: Long) = InboundInput(
                name = name, spec = "QA", unit = "件", qty = 1.0, categoryId = category
            )
            val left = cats.create(null, "A")
            val right = cats.create(null, "A_B")
            val first = cats.create(cats.create(left, "B_C"), "QA leaf left")
            val second = cats.create(cats.create(right, "C"), "QA leaf right")
            val firstItem = inventory.inbound(input("Synthetic left stock", first)).itemId
            val secondItem = inventory.inbound(input("Synthetic right stock", second)).itemId
            val rows = inventory.search("", null)
            check(rows.size == 2) { "Expected only the two seeded stock rows" }
            val byId = rows.associateBy { it.id }
            val leftRow = requireNotNull(byId[firstItem])
            val rightRow = requireNotNull(byId[secondItem])
            assertEquals(listOf("A", "B_C", "QA leaf left"), listOf(leftRow.catL1, leftRow.catL2, leftRow.catL3))
            assertEquals(listOf("A_B", "C", "QA leaf right"), listOf(rightRow.catL1, rightRow.catL2, rightRow.catL3))
            firstItem to secondItem
        }

        fun waitOne(m: SemanticsMatcher) {
            compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }
        }
        fun header(category: String, collapsed: Boolean): SemanticsMatcher {
            val title = hasText("$category · 1", substring = false) or
                hasText("$category · 1 种", substring = false)
            val arrow = if (collapsed) {
                hasContentDescription("Expand $category") or hasContentDescription("展开 $category")
            } else {
                hasContentDescription("Collapse $category") or hasContentDescription("折叠 $category")
            }
            return hasClickAction() and title and arrow
        }
        fun collapse(category: String) = header(category, collapsed = false)
        fun expand(category: String) = header(category, collapsed = true)
        val button = SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.Role,
            androidx.compose.ui.semantics.Role.Button,
        )
        fun stock(name: String) = button and
            (hasContentDescription("Add stock: $name (QA)") or hasContentDescription("增加库存：$name（QA）"))
        val first = stock("Synthetic left stock")
        val second = stock("Synthetic right stock")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val list = hasScrollToIndexAction() and
                SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodes(list).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) {
                compose.onNode(decline).performClick()
            }
            waitOne(list)
            fun seek(m: SemanticsMatcher) {
                compose.onNode(list).performScrollToNode(m)
                compose.onNode(m).assertIsDisplayed()
            }
            seek(collapse("B_C"))
            seek(first)
            seek(collapse("C"))
            seek(second)
            seek(collapse("B_C"))
            compose.onNode(collapse("B_C")).performClick()
            seek(expand("B_C"))
            compose.onNode(first).assertDoesNotExist()
            seek(collapse("C"))
            seek(second)
            seek(collapse("C"))
            compose.onNode(collapse("C")).performClick()
            seek(expand("C"))
            compose.onNode(second).assertDoesNotExist()
            seek(expand("B_C"))
            compose.onNode(expand("B_C")).performClick()
            seek(first)
            seek(expand("C"))
            compose.onNode(expand("C")).performClick()
            seek(second)
        }
        runBlocking {
            for (id in listOf(firstId, secondId)) {
                assertEquals(1.0, requireNotNull(db.itemDao().getById(id)).quantity, 0.0)
                assertEquals(1, db.recordDao().listByItem(id, 10).size)
            }
        }
    }
}
