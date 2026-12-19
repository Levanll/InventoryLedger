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
            val first = cats.create(left, "B_C")
            val second = cats.create(right, "C")
            inventory.inbound(input("Synthetic left stock", first)).itemId to
                inventory.inbound(input("Synthetic right stock", second)).itemId
        }

        fun waitOne(m: SemanticsMatcher) {
            compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }
        }
        fun collapse(category: String) = hasContentDescription("Collapse $category") and hasClickAction()
        fun expand(category: String) = hasContentDescription("Expand $category") and hasClickAction()
        val first = hasText("Synthetic left stock", substring = false)
        val second = hasText("Synthetic right stock", substring = false)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodes(collapse("B_C")).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) {
                compose.onNode(decline).performClick()
            }
            waitOne(collapse("B_C"))
            val list = hasScrollToIndexAction() and
                SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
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
