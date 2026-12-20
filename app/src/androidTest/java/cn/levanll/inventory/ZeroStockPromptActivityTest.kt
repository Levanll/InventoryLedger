package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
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
import org.junit.Rule
import org.junit.Test

class ZeroStockPromptActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun identifiesBothSpecsAndKeepsRecordsOnKeepOrBack() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val name = "QA tea"
        val specs = listOf("250 g", "500 g")
        val ids = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use { c ->
                check(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
            assertEquals(0, db.recordDao().listAllForExport().size)
            val now = System.currentTimeMillis()
            specs.mapIndexed { i, spec -> db.itemDao().insert(ItemEntity(
                name = name, spec = spec, quantity = 1.0, unit = "件",
                createdAt = now - i * 60_000L, updatedAt = now - i * 60_000L,
            )) }
        }
        val originals = runBlocking { ids.map { requireNotNull(db.itemDao().getById(it)) } }
        fun assertLedger(withdrawn: Set<Long>) = runBlocking {
            val rows = db.recordDao().listAllForExport()
            assertEquals(withdrawn.size, rows.size)
            assertEquals(withdrawn, rows.map { it.itemId }.toSet())
            rows.forEach {
                assertEquals(RecType.OUT, it.type)
                assertEquals(-1.0, it.delta, 0.0)
                assertEquals(1.0, it.beforeQty, 0.0)
                assertEquals(0.0, it.afterQty, 0.0)
            }
            originals.forEach { original ->
                val row = requireNotNull(db.itemDao().getById(original.id))
                val normalized = if (original.id in withdrawn) row.copy(updatedAt = original.updatedAt) else row
                assertEquals(original.copy(quantity = if (original.id in withdrawn) 0.0 else 1.0), normalized)
            }
        }
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        val dialog = isDialog()
        fun inDialog(text: String) = hasText(text, substring = false) and hasAnyAncestor(dialog)
        fun button(text: String) = inDialog(text) and hasClickAction()
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }
        fun waitDialogGone() = compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
        fun remove(spec: String) = hasContentDescription("Remove stock: $name ($spec)", substring = false) and hasClickAction()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            waitFor(inDialog("Allow update checks?"))
            compose.onNode(button("Don't allow")).assertIsDisplayed().performClick()
            waitDialogGone()
            for ((index, spec) in specs.withIndex()) {
                val position = remove(spec)
                waitFor(position)
                compose.onNode(position).assertIsDisplayed().performClick()
                val title = inDialog("Delete $name ($spec)?")
                waitFor(title)
                compose.onNode(title).assertIsDisplayed()
                compose.onNode(inDialog("Delete $name (${specs[1 - index]})?")).assertDoesNotExist()
                compose.onNode(
                    hasText("If kept, this item goes to Used up.", substring = true) and hasAnyAncestor(dialog),
                ).assertIsDisplayed()
                val withdrawn = ids.take(index + 1).toSet()
                assertLedger(withdrawn)
                if (index == 0) {
                    compose.onNode(button("Keep record")).assertIsDisplayed().performClick()
                } else {
                    inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                }
                waitDialogGone()
                assertLedger(withdrawn)
                evidence(if (index == 0) "ZERO_STOCK_EXACT_SPEC_AND_KEEP" else "ZERO_STOCK_OTHER_SPEC_AND_BACK")
            }
            val expand = hasContentDescription("Expand used-up", substring = false) and hasClickAction()
            waitFor(expand)
            compose.onNode(expand).performClick()
            for (spec in specs) {
                val usedUp = hasContentDescription("Delete used-up item: $name ($spec)", substring = false) and hasClickAction()
                waitFor(usedUp)
                compose.onNode(usedUp).assertIsDisplayed()
            }
        }
        assertLedger(ids.toSet())
        evidence("ZERO_STOCK_BOTH_RETAINED_ONLY_TWO_WITHDRAWALS")
    }
}
