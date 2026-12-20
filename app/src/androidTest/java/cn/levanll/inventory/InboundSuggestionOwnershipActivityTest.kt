package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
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
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.InboundSuggestionQa
import cn.levanll.inventory.ui.InboundUiState
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class InboundSuggestionOwnershipActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun obsoleteSuggestionActionsAndRoomResultsNeverBindLaterDraft() {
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
        fun marker(value: String) { Log.i("InvSuggestQa", value) }
        val fab = hasContentDescription("Add Stock") and hasClickAction()
        val back = hasContentDescription("Back") and hasClickAction()
        val nameTag = "qa.inbound.suggestion.name"
        val name = compose.onNodeWithTag(nameTag)
        fun row(index: Int) = compose.onNodeWithTag("qa.inbound.suggestion.${ids[index]}")
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        fun awaitRow(index: Int) {
            waitFor(hasTestTag("qa.inbound.suggestion.${ids[index]}"))
            row(index).performScrollTo().assertIsDisplayed()
        }
        fun typed() = name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        fun <T> armed(gate: InboundSuggestionQa.Gate, action: () -> T): T {
            check(InboundSuggestionQa.pending == null)
            InboundSuggestionQa.pending = gate
            try {
                return action()
            } finally {
                gate.release.complete(Unit)
                InboundSuggestionQa.pending = null
            }
        }
        fun arrive(gate: InboundSuggestionQa.Gate) =
            runBlocking { withTimeout(8_000) { gate.entered.await() } }
        fun finish(gate: InboundSuggestionQa.Gate, published: Boolean) {
            check(gate.release.complete(Unit))
            assertEquals(published, runBlocking { withTimeout(8_000) { gate.finished.await() } })
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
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

            open()
            type(alpha)
            awaitRow(0)
            val obsolete = requireNotNull(row(0).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val heldBeta = InboundSuggestionQa.Gate("lookup", beta)
            armed(heldBeta) {
                type(beta)
                assertEquals(listOf(ids[1]), arrive(heldBeta).ids)
                row(0).assertDoesNotExist()
                assertEquals(emptyList<Long>(), state().suggests.map { it.id })
                val count = InboundSuggestionQa.acceptedClicks
                compose.runOnIdle { obsolete.invoke() }
                assertEquals(count, InboundSuggestionQa.acceptedClicks)
                assertNull(state().existingItemId)
                assertEquals(beta, typed())
                marker("INBOUND_SUGGESTION_OLD_RENDERED_CALLBACK_REJECTED")
                finish(heldBeta, true)
                awaitRow(1)
                assertEquals(listOf(ids[1]), state().suggests.map { it.id })
            }

            val oldAlpha = InboundSuggestionQa.Gate("lookup", alpha)
            armed(oldAlpha) {
                type(alpha)
                assertEquals(listOf(ids[0]), arrive(oldAlpha).ids)
                type(beta)
                awaitRow(1)
                type(alpha)
                awaitRow(0)
                assertEquals(listOf(ids[0]), state().suggests.map { it.id })
                finish(oldAlpha, false)
                awaitRow(0)
                assertNull(state().existingItemId)
                assertEquals(alpha, typed())
                marker("INBOUND_SUGGESTION_ABA_OLD_REAL_QUERY_DISCARDED")
            }

            val oldChoice = InboundSuggestionQa.Gate("choice", ids[0].toString())
            armed(oldChoice) {
                val previous = InboundSuggestionQa.acceptedClicks
                row(0).performTouchInput { click() }
                val arrival = arrive(oldChoice)
                assertEquals(previous + 1, InboundSuggestionQa.acceptedClicks)
                assertEquals(listOf(ids[0]), arrival.ids)
                assertEquals(categoryNames[0], arrival.category)
                row(0).assertDoesNotExist()
                type(beta)
                awaitRow(1)
                leave()
                open()
                type(alpha)
                awaitRow(0)
                finish(oldChoice, false)
                assertEquals(alpha, typed())
                assertNull(state().existingItemId)
                assertEquals(listOf(ids[0]), state().suggests.map { it.id })
                assertEquals("", state().spec)
                marker("INBOUND_SUGGESTION_OLD_REAL_PATH_CANNOT_BIND_REOPENED_FORM")
            }

            type(beta)
            awaitRow(1)
            val latest = InboundSuggestionQa.Gate("choice", ids[1].toString())
            armed(latest) {
                row(1).performTouchInput { click() }
                val arrival = arrive(latest)
                assertEquals(listOf(ids[1]), arrival.ids)
                assertEquals(categoryNames[1], arrival.category)
                finish(latest, true)
                val target = state()
                assertEquals(ids[1], target.existingItemId)
                assertEquals(beta, typed())
                assertEquals("B1", target.spec)
                assertEquals("毫升", target.unit)
                assertEquals(cats[1], target.categoryId)
                assertEquals(categoryNames[1], target.categoryPath)
                assertEquals(1.0, target.qty, 0.0)
                marker("INBOUND_SUGGESTION_LATEST_REAL_BETA_SELECTION_BINDS_EXACT_ITEM")
            }
            leave()
        }
        assertEquals(before, snapshot())
        marker("INBOUND_SUGGESTION_NO_SCAN_SAVE_OR_BUSINESS_WRITES")
    }
}
