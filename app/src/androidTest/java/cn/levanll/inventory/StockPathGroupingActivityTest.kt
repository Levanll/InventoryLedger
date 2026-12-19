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

class StockPathGroupingActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun shallowAndDeepAssignmentsUseRealGroupsWithoutChangingStock() {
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
        val fixture = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            val root = cats.create(null, "QA Root")
            val branch = cats.create(root, "QA Branch")
            val leaf = cats.create(branch, "QA Leaf")
            val names = listOf("QA root stock", "QA branch % stock", "QA leaf stock")
            val categoryIds = listOf(root, branch, leaf)
            val itemIds = names.zip(categoryIds).map { (name, category) ->
                inventory.inbound(InboundInput(name = name, spec = "QA", unit = "件",
                    qty = 1.0, categoryId = category)).itemId
            }
            val rows = inventory.search("", null).associateBy { it.id }
            val byDepth = itemIds.map { requireNotNull(rows[it]) }
            assertEquals(3, rows.size)
            assertEquals(listOf(
                listOf("QA Root", null, null),
                listOf("QA Root", "QA Branch", null),
                listOf("QA Root", "QA Branch", "QA Leaf"),
            ), byDepth.map { listOf(it.catL1, it.catL2, it.catL3) })
            assertEquals(listOf(listOf(root, null), listOf(root, branch), listOf(root, branch)),
                byDepth.map { listOf(it.catL1Id, it.catL2Id) })
            assertEquals(categoryIds, byDepth.map { it.categoryId })
            assertEquals(itemIds.toSet(), inventory.search("", root).map { it.id }.toSet())
            assertEquals(itemIds.drop(1).toSet(), inventory.search("", branch).map { it.id }.toSet())
            assertEquals(listOf(itemIds.last()), inventory.search("", leaf).map { it.id })
            assertEquals(listOf(itemIds[1]), inventory.search("%", null).map { it.id })
            val records = db.recordDao().listAllForExport()
            assertEquals(3, records.size)
            Triple(names, itemIds.zip(categoryIds), records)
        }
        fun header(name: String, count: Int, collapsed: Boolean): SemanticsMatcher {
            val title = hasText("$name · $count") or hasText("$name · $count 种")
            val arrow = if (collapsed) {
                hasContentDescription("Expand $name") or hasContentDescription("展开 $name")
            } else {
                hasContentDescription("Collapse $name") or hasContentDescription("折叠 $name")
            }
            return hasClickAction() and title and arrow
        }
        val button = SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.Role,
            androidx.compose.ui.semantics.Role.Button,
        )
        val stock = fixture.first.map { name ->
            button and (hasContentDescription("Add stock: $name (QA)") or hasContentDescription("增加库存：$name（QA）"))
        }
        val rootOpen = header("QA Root", 3, false)
        val rootClosed = header("QA Root", 3, true)
        val branchOpen = header("QA Branch", 2, false)
        val branchClosed = header("QA Branch", 2, true)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val list = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
                androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodes(list).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) {
                compose.onNode(decline).performClick()
            }
            compose.waitUntil(15_000) { compose.onAllNodes(list).fetchSemanticsNodes().size == 1 }

            fun seek(m: SemanticsMatcher) {
                compose.onNode(list).performScrollToNode(m)
                compose.onNode(m).assertIsDisplayed()
            }
            seek(rootOpen)
            seek(branchOpen)
            stock.forEach(::seek)
            seek(rootOpen)
            compose.onNode(rootOpen).performClick()
            seek(rootClosed)
            compose.onNode(branchOpen).assertDoesNotExist()
            stock.forEach { compose.onNode(it).assertDoesNotExist() }
            compose.onNode(rootClosed).performClick()
            stock.forEach(::seek)

            seek(branchOpen)
            compose.onNode(branchOpen).performClick()
            seek(branchClosed)
            stock.drop(1).forEach { compose.onNode(it).assertDoesNotExist() }
            seek(stock[0])
            seek(rootOpen)
            seek(branchClosed)
            compose.onNode(branchClosed).performClick()
            stock.forEach(::seek)
        }

        runBlocking {
            for ((id, categoryId) in fixture.second) {
                val item = requireNotNull(db.itemDao().getById(id))
                assertEquals(categoryId, item.categoryId)
                assertEquals(1.0, item.quantity, 0.0)
            }
            assertEquals(fixture.third, db.recordDao().listAllForExport())
        }
    }
}
