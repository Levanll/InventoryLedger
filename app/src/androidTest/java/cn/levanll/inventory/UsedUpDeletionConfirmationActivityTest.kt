package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class UsedUpDeletionConfirmationActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun openingCancelAndStaleConfirmationKeepBothRecords() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val ids = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            assertEquals(0, db.recordDao().listAllForExport().size)
            val now = System.currentTimeMillis()
            listOf("small", "large").mapIndexed { idx, spec ->
                val time = now - idx * 60_000L
                val id = db.itemDao().insert(ItemEntity(
                    name = "QA identical name", spec = spec, quantity = 0.0,
                    createdAt = time, updatedAt = time,
                ))
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = RecType.OUT, delta = -1.0, beforeQty = 1.0,
                    afterQty = 0.0, createdAt = time,
                ))
                id
            }
        }
        fun snapshot() = runBlocking {
            Pair(ids.map { requireNotNull(db.itemDao().getById(it)) }, db.recordDao().listAllForExport())
        }
        val before = snapshot()
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        val expanded = hasContentDescription("Expand used-up", substring = false) and hasClickAction()
        fun deleteRow(spec: String) = hasContentDescription(
            "Delete used-up item: QA identical name ($spec)", substring = false,
        ) and hasClickAction()
        val dialog = isDialog()
        val target = hasText("Delete QA identical name (small)?", substring = false) and hasAnyAncestor(dialog)
        val wrong = hasText("Delete QA identical name (large)?", substring = false) and hasAnyAncestor(dialog)
        val ask = hasText("Delete this item from the Used up list? Existing stock records are kept.", substring = false) and hasAnyAncestor(dialog)
        val stale = hasText("This item changed or is no longer visible. Close this dialog and check the list again.", substring = false) and hasAnyAncestor(dialog)
        val confirm = hasText("Delete", substring = false) and hasClickAction() and hasAnyAncestor(dialog)
        val cancel = hasText("Cancel", substring = false) and hasClickAction() and hasAnyAncestor(dialog)
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }
        fun waitGone(m: SemanticsMatcher) = compose.waitUntil(5_000) { compose.onAllNodes(m).fetchSemanticsNodes().isEmpty() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { activity ->
                I18n.set(Lang.EN)
                vm = ViewModelProvider(activity)[MainViewModel::class.java]
            }
            val consentTitle = hasText("Allow update checks?", substring = false) and hasAnyAncestor(dialog)
            compose.waitUntil(15_000) { compose.onAllNodes(consentTitle).fetchSemanticsNodes().size == 1 }
            compose.onNode(consentTitle).assertIsDisplayed()
            val decline = hasText("Don't allow", substring = false) and hasClickAction() and hasAnyAncestor(dialog)
            compose.onNode(decline).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            waitFor(expanded)
            compose.onNode(expanded).performClick()
            waitFor(deleteRow("small"))
            compose.onNode(deleteRow("small")).assertIsDisplayed().performClick()
            waitFor(target)
            compose.onNode(target).assertIsDisplayed()
            compose.onNode(wrong).assertDoesNotExist()
            compose.onNode(ask).assertIsDisplayed()
            compose.onNode(confirm).assertIsEnabled()
            assertEquals(before, snapshot())
            evidence("USED_UP_DELETE_FIRST_TAP_ONLY_PROMPTS")
            compose.onNode(cancel).assertIsDisplayed().performClick()
            waitGone(dialog)
            compose.onNode(deleteRow("small")).assertIsDisplayed()
            assertEquals(before, snapshot())
            evidence("USED_UP_DELETE_CANCEL_KEEP_BOTH")
            compose.onNode(deleteRow("small")).performClick()
            waitFor(target)
            scenario.onActivity { vm.setKeyword("QA no matching item") }
            compose.waitUntil(15_000) {
                vm.inventory.value.let { it.keyword == "QA no matching item" && it.usedUp.isEmpty() }
            }
            waitFor(stale)
            compose.onNode(target).assertIsDisplayed()
            compose.onNode(stale).assertIsDisplayed()
            compose.onNode(confirm).assertIsNotEnabled()
            assertEquals(before, snapshot())
            compose.onNode(cancel).performClick()
            waitGone(dialog)
            scenario.onActivity { vm.setKeyword("") }
            waitFor(deleteRow("small"))
            compose.onNode(deleteRow("small")).assertIsDisplayed()
            evidence("USED_UP_DELETE_STALE_TARGET_DISABLED")
        }
        assertEquals(before, snapshot())
        evidence("USED_UP_DELETE_NO_DATA_WRITE")
    }
}
