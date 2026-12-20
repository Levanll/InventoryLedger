package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UsedUpAddAmountActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun statedAmountAddsOneUnitToOnlyTheChosenUsedUpItem() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            ctx.packageName == "cn.levanll.inventory" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(ctx)
        fun itemCount() = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(0, itemCount())
        val (a, b) = runBlocking {
            assertTrue(db.recordDao().listAllForExport().isEmpty())
            val now = System.currentTimeMillis() - 180_000L
            listOf(Triple("QA flour", "fine", "克"), Triple("QA sugar", "raw", "qa-scoop")).map { (name, spec, unit) ->
                val id = db.itemDao().insert(ItemEntity(
                    name = name, spec = spec, unit = unit, quantity = 0.0, createdAt = now, updatedAt = now + 60_000L,
                ))
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = "IN", delta = 5.0, beforeQty = 0.0, afterQty = 5.0, createdAt = now,
                ))
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = "OUT", delta = -5.0, beforeQty = 5.0, afterQty = 0.0, createdAt = now + 60_000L,
                ))
                id
            }
        }
        val (oldA, oldB, before) = runBlocking {
            Triple(db.recordDao().listByItem(a, 10), db.recordDao().listByItem(b, 10),
                requireNotNull(db.itemDao().getById(b)))
        }
        assertEquals(2, oldA.size)
        assertEquals(2, oldB.size)
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun txt(label: String) = hasText(label, substring = false)
        fun desc(label: String) = hasContentDescription(label, substring = false) and hasClickAction()
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            lateinit var vm: MainViewModel
            sc.onActivity {
                I18n.set(Lang.EN)
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            val dialog = isDialog()
            waitFor(txt("Allow update checks?") and hasAnyAncestor(dialog))
            compose.onNode(txt("Don't allow") and hasClickAction() and hasAnyAncestor(dialog)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            val expand = desc("Expand used-up")
            waitFor(expand)
            compose.onNode(expand).assertIsDisplayed().performClick()
            val addA = desc("Add 1 g: QA flour (fine)") and txt("Add 1 g")
            val addB = desc("Add 1 qa-scoop: QA sugar (raw)") and txt("Add 1 qa-scoop")
            waitFor(addA)
            waitFor(addB)
            compose.onNode(addB).assertIsDisplayed()
            compose.onNode(addA).assertIsDisplayed().assertIsEnabled()
            assertEquals(4, runBlocking { db.recordDao().listAllForExport().size })
            evidence("USED_UP_ADD_DISCLOSES_EXACT_AMOUNT_AND_UNIT")
            compose.onNode(addA).performClick()
            compose.waitUntil(15_000) {
                vm.inventory.value.items.any { it.id == a && it.quantity == 1.0 } &&
                    vm.inventory.value.usedUp.none { it.id == a }
            }
            compose.onNode(addA).assertDoesNotExist()
            assertEquals(1.0, runBlocking { requireNotNull(db.itemDao().getById(a)).quantity }, 0.0)
            evidence("USED_UP_ADD_RESTOCKS_ONLY_CHOSEN_ITEM_BY_ONE")
        }
        assertEquals(2, itemCount())
        runBlocking {
            assertEquals(before, db.itemDao().getById(b))
            assertEquals(oldB, db.recordDao().listByItem(b, 10))
            val after = db.recordDao().listByItem(a, 10)
            assertEquals(3, after.size)
            assertEquals(oldA, after.drop(1))
            val added = after.first()
            assertEquals(a, added.itemId)
            assertEquals("IN", added.type)
            assertEquals(1.0, added.delta, 0.0)
            assertEquals(0.0, added.beforeQty, 0.0)
            assertEquals(1.0, added.afterQty, 0.0)
            assertEquals("Restored from used-up", added.note)
            assertEquals(5, db.recordDao().listAllForExport().size)
        }
        evidence("USED_UP_ADD_PRESERVES_PAST_RECORDS_AND_OTHER_ITEM")
    }
}
