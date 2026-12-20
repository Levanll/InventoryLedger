package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.ui.InboundSelectionSaveQa
import cn.levanll.inventory.ui.InboundUiState
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class InboundSelectionSaveActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun onlyExplicitPendingSelectionDisablesSaveUntilExactTargetIsBound() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val alpha = "QA Alpha"
        val beta = "QA Beta"
        val categoryNames = listOf("QA Alpha Category", "QA Beta Category")
        val (cats, ids) = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            val categories = CategoryService(db)
            val stock = InventoryService(db)
            val categoriesIds = categoryNames.map { categories.create(null, it) }
            val items = listOf(
                stock.inbound(InboundInput(name = alpha, spec = "A1",
                    unit = "克", qty = 4.0, categoryId = categoriesIds[0])).itemId,
                stock.inbound(InboundInput(name = beta, spec = "B1",
                    unit = "毫升", qty = 5.0, categoryId = categoriesIds[1])).itemId
            )
            categoriesIds to items
        }
        fun snapshot() = runBlocking(Dispatchers.IO) {
            val sql = db.openHelper.readableDatabase
            listOf("item", "stock_record").associateWith { table ->
                sql.query("SELECT * FROM $table ORDER BY id").use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add((0 until cursor.columnCount).map {
                            if (cursor.isNull(it)) null else cursor.getString(it)
                        })
                    }
                }
            }
        }
        val before = snapshot()
        fun marker(value: String) { Log.i("InvSelectionSaveQa", value) }
        val fab = hasContentDescription("入库") and hasClickAction()
        val back = hasContentDescription("返回") and hasClickAction()
        val nameTag = "qa.selection-save.name"
        val name = compose.onNodeWithTag(nameTag)
        val saveControl = compose.onNodeWithTag("qa.selection-save.header")
        fun row(index: Int) = compose.onNodeWithTag("qa.selection-save.${ids[index]}")
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        fun awaitRow(index: Int) {
            waitFor(hasTestTag("qa.selection-save.${ids[index]}"))
            row(index).performScrollTo().assertIsDisplayed()
        }
        fun typed() = name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        fun <T> armed(gate: InboundSelectionSaveQa.Gate, action: () -> T): T {
            val key = gate.stage to gate.key
            check(InboundSelectionSaveQa.gates.putIfAbsent(key, gate) == null)
            try {
                return action()
            } finally {
                gate.release.complete(Unit)
                InboundSelectionSaveQa.gates.remove(key, gate)
            }
        }
        fun arrive(gate: InboundSelectionSaveQa.Gate) =
            runBlocking { withTimeout(8_000) { gate.entered.await() } }
        fun finish(gate: InboundSelectionSaveQa.Gate, published: Boolean) {
            check(gate.release.complete(Unit))
            assertEquals(published, runBlocking { withTimeout(8_000) { gate.finished.await() } })
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(fab).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) compose.onNode(decline).performClick()
            fun open() {
                waitFor(fab)
                compose.onNode(fab).assertIsDisplayed().performClick()
                waitFor(hasTestTag(nameTag))
            }
            fun leave() { compose.onNode(back).assertIsDisplayed().performClick() }
            fun state(): InboundUiState {
                var captured: InboundUiState? = null
                scenario.onActivity { captured = ViewModelProvider(it)[MainViewModel::class.java].inbound.value }
                return requireNotNull(captured)
            }
            fun type(value: String) {
                name.performScrollTo().performTextReplacement(value)
                assertEquals(value, typed())
            }
            fun readyToSave() {
                check(!state().selectingSuggestion && !state().saving)
                saveControl.assertIsDisplayed().assertIsEnabled().assertTextContains("保存", substring = false)
            }
            fun mustWait() {
                check(state().selectingSuggestion && !state().saving)
                saveControl.assertIsDisplayed().assertIsNotEnabled().assertTextContains("正在选择…", substring = false)
                assertNull(state().existingItemId)
            }

            open()
            type(alpha)
            awaitRow(0)
            readyToSave()
            val oldAlpha = InboundSelectionSaveQa.Gate("choice", ids[0].toString())
            armed(oldAlpha) {
                row(0).performTouchInput { click() }
                val a = arrive(oldAlpha)
                assertEquals(listOf(ids[0]), a.ids)
                assertEquals(categoryNames[0], a.category)
                mustWait()
                assertEquals(alpha, typed())
                assertEquals("", state().spec)
                marker("SELECTION_SAVE_EXPLICIT_REAL_PATH_BLOCKS_SAVE")

                val autoBeta = InboundSelectionSaveQa.Gate("lookup", beta)
                armed(autoBeta) {
                    type(beta)
                    assertEquals(listOf(ids[1]), arrive(autoBeta).ids)
                    row(1).assertDoesNotExist()
                    readyToSave()
                    assertNull(state().existingItemId)
                    marker("SELECTION_SAVE_AUTOMATIC_LOOKUP_STILL_ALLOWS_SAVE")
                    finish(autoBeta, true)
                    awaitRow(1)
                }
                val newBeta = InboundSelectionSaveQa.Gate("choice", ids[1].toString())
                armed(newBeta) {
                    row(1).performTouchInput { click() }
                    val b = arrive(newBeta)
                    assertEquals(listOf(ids[1]), b.ids)
                    assertEquals(categoryNames[1], b.category)
                    mustWait()
                    finish(oldAlpha, false)
                    mustWait()
                    assertEquals(beta, typed())
                    marker("SELECTION_SAVE_STALE_FINALLY_CANNOT_UNLOCK_NEW_SELECTION")
                    finish(newBeta, true)
                    readyToSave()
                    val target = state()
                    assertEquals(ids[1], target.existingItemId)
                    assertEquals(beta, typed())
                    assertEquals("B1", target.spec)
                    assertEquals("毫升", target.unit)
                    assertEquals(cats[1], target.categoryId)
                    assertEquals(categoryNames[1], target.categoryPath)
                    assertEquals(1.0, target.qty, 0.0)
                    marker("SELECTION_SAVE_EXACT_BETA_BOUND_BEFORE_REENABLE")
                }
            }
            leave()
            open()
            type(alpha)
            awaitRow(0)
            val closing = InboundSelectionSaveQa.Gate("choice", ids[0].toString())
            armed(closing) {
                row(0).performTouchInput { click() }
                assertEquals(listOf(ids[0]), arrive(closing).ids)
                mustWait()
                leave()
                open()
                type(beta)
                awaitRow(1)
                readyToSave()
                finish(closing, false)
                readyToSave()
                assertEquals(beta, typed())
                assertNull(state().existingItemId)
                marker("SELECTION_SAVE_BACK_REOPEN_CLEARS_OLD_WAIT")
            }
            leave()
        }
        assertEquals(before, snapshot())
        marker("SELECTION_SAVE_NO_SAVE_SCAN_OR_BUSINESS_WRITES")
    }
}
