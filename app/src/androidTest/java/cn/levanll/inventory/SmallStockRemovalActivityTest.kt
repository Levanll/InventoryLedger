package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SmallStockRemovalActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun removesOnlyExactRemainderAndKeepsTheRecord() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val name = "QA flour"
        val spec = "fine"
        val neighbor = "QA plain"
        val (id, other) = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
                check(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            assertTrue(db.recordDao().listAllForExport().isEmpty())
            val now = System.currentTimeMillis()
            val item = db.itemDao().insert(ItemEntity(
                name = name, spec = spec, quantity = 1.0, unit = "克",
                createdAt = now, updatedAt = now,
            ))
            val unchanged = db.itemDao().insert(ItemEntity(
                name = neighbor, quantity = 20.0, unit = "克",
                createdAt = now - 1000L, updatedAt = now - 1000L,
            ))
            item to unchanged
        }
        val original = runBlocking { requireNotNull(db.itemDao().getById(id)) }
        val neighborOriginal = runBlocking { requireNotNull(db.itemDao().getById(other)) }
        fun ledger() = runBlocking {
            val rows = db.recordDao().listAllForExport()
            assertEquals(1, rows.size)
            val row = rows.single()
            assertEquals(id, row.itemId)
            assertEquals(RecType.OUT, row.type)
            assertEquals(-1.0, row.delta, 0.0)
            assertEquals(1.0, row.beforeQty, 0.0)
            assertEquals(0.0, row.afterQty, 0.0)
            val item = requireNotNull(db.itemDao().getById(id))
            assertEquals(original.copy(quantity = 0.0), item.copy(updatedAt = original.updatedAt))
            assertEquals(neighborOriginal, db.itemDao().getById(other))
        }
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
            inst.uiAutomation.executeShellCommand(command)
        ).use { it.readBytes().decodeToString() }
        val dialog = isDialog()
        fun txt(text: String) = hasText(text, substring = false)
        fun inDialog(text: String) = txt(text) and hasAnyAncestor(dialog)
        fun button(text: String) = inDialog(text) and hasClickAction()
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }
        fun waitDialogGone() = compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
        fun action(label: String) = hasContentDescription(label, substring = false) and hasClickAction()
        assertFalse(shell("wm size").contains("Override size"))
        assertFalse(shell("wm density").contains("Override density"))
        try {
            shell("wm density 320")
            shell("wm size 640x1600")
            assertTrue(shell("wm size").contains("Override size: 640x1600"))
            assertTrue(shell("wm density").contains("Override density: 320"))
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                scene.onActivity { I18n.set(Lang.EN) }
                waitFor(inDialog("Allow update checks?"))
                compose.onNode(button("Don't allow")).assertIsDisplayed().performClick()
                waitDialogGone()
                val ordinary = action("Remove stock: $neighbor")
                waitFor(ordinary)
                compose.onNode(ordinary).assertIsDisplayed().assertIsEnabled()
                val position = action("Remove 1 g: $name ($spec)")
                waitFor(position)
                compose.onNode(position).assertIsDisplayed().assertIsEnabled()
                compose.onNode(hasTestTag("qa_partial_amount") and txt("−1"), useUnmergedTree = true)
                    .assertIsDisplayed()
                runBlocking { assertTrue(db.recordDao().listAllForExport().isEmpty()) }
                evidence("SMALL_STOCK_EXACT_VISIBLE_AND_ACCESSIBLE")
                compose.onNode(position).performClick()
                val title = inDialog("Delete $name ($spec)?")
                waitFor(title)
                compose.onNode(title).assertIsDisplayed()
                ledger()
                evidence("SMALL_STOCK_SINGLE_OUT_AND_CONFIRMATION")
                compose.onNode(button("Keep record")).assertIsDisplayed().performClick()
                waitDialogGone()
                val expand = action("Expand used-up")
                waitFor(expand)
                compose.onNode(expand).performClick()
                val usedUp = action("Delete used-up item: $name ($spec)")
                waitFor(usedUp)
                compose.onNode(usedUp).assertIsDisplayed()
                ledger()
                evidence("SMALL_STOCK_ITEM_RETAINED_ONLY_ONE_OUT")
            }
        } finally {
            shell("wm size reset")
            shell("wm density reset")
        }
    }
}
