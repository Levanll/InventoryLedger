package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.ErrCode
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.InboundSaveQaGate
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class InboundSaveOwnershipActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun detachedSuccessUndoAndDuplicateNeverReplaceNewForm() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            target.packageName == "cn.levanll.inventory" &&
            (target.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(target)
        val records = db.recordDao()
        val items = db.itemDao()
        val duplicate = "QA Existing"
        val committed = "QA Committed"
        val positive = "QA Current"
        val firstB = "QA First Draft"
        val nextB = "QA Next Draft"
        val messages = arrayOf(
            "Added QA Committed, now 1",
            "QA Existing was not added: an item with the same name and spec already exists."
        )
        val seed = runBlocking {
            check(items.countInStock() == 0 && records.listAllForExport().isEmpty())
            InventoryService(db).inbound(InboundInput(name = duplicate, spec = "QA",
                unit = "件", qty = 2.0, categoryId = null)).itemId
        }
        val fab = hasContentDescription("Add Stock") and hasClickAction()
        val save = hasText("Save") and hasClickAction()
        val back = hasContentDescription("Back") and hasClickAction()
        val dupeTitle = hasText("An item with the same spec exists")
        val name = compose.onNodeWithTag("qa.inbound.name")
        val spec = compose.onNodeWithTag("qa.inbound.spec")
        fun marker(value: String) { Log.i("InvInboundQa", value) }
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        fun waitGone(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().isEmpty()
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(fab).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) {
                compose.onNode(decline).performClick()
            }

            fun openForm(value: String, details: String) {
                waitFor(fab)
                compose.onNode(fab).assertIsDisplayed().performClick()
                waitFor(hasTestTag("qa.inbound.name"))
                name.performScrollTo().performTextReplacement(value)
                spec.performScrollTo().performTextReplacement(details)
            }
            fun submit() { compose.onNode(save).assertIsEnabled().performClick() }
            fun leave() { compose.onNode(back).assertIsDisplayed().performClick() }
            fun vmState() = run {
                var state: cn.levanll.inventory.ui.InboundUiState? = null
                scenario.onActivity { state = ViewModelProvider(it)[MainViewModel::class.java].inbound.value }
                requireNotNull(state)
            }
            fun checkDraft(value: String, details: String) {
                fun plain(node: SemanticsNodeInteraction) =
                    node.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
                assertEquals(value, plain(name))
                assertEquals(details, plain(spec))
                val state = vmState()
                assertEquals(value, state.name)
                assertEquals(details, state.spec)
                assertEquals(2.0, state.qty, 0.0)
                check(state.dupPayload == null && !state.expiryBatchConflict && !state.saving)
                compose.onNode(save).assertIsEnabled()
            }
            fun increment() {
                compose.onNodeWithContentDescription("Increase inbound quantity")
                    .performScrollTo().assertIsEnabled().performClick()
            }
            fun keyboardTop(): Int? {
                var top: Int? = null
                scenario.onActivity { activity ->
                    val decor = activity.window.decorView
                    val insets = ViewCompat.getRootWindowInsets(decor)
                    if (insets?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
                        val height = activity.windowManager.currentWindowMetrics.bounds.height()
                        val bottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                        if (bottom > 0) top = height - bottom
                    }
                }
                return top
            }
            fun focusDraftSpec() {
                spec.performScrollTo().performTouchInput { click() }.assertIsFocused()
                compose.waitUntil(12_000) { keyboardTop() != null }
            }
            fun assertAboveKeyboard(node: SemanticsNodeInteraction) {
                val top = requireNotNull(keyboardTop())
                val raw = node.assertIsDisplayed().fetchSemanticsNode()
                check(raw.boundsInWindow.width > 0f && raw.boundsInWindow.height > 0f &&
                    raw.positionInWindow.y + raw.size.height <= top + 2) {
                    "Feedback is clipped by IME: ${raw.positionInWindow} ${raw.size}, IME top=$top"
                }
            }

            fun withHold(hold: InboundSaveQaGate.Hold, run: (Long) -> Unit) {
                InboundSaveQaGate.hold = hold
                try {
                    submit()
                    val id = runBlocking { withTimeout(8_000) { hold.entered.await() } }
                    run(id)
                } finally {
                    hold.release.complete(Unit)
                    InboundSaveQaGate.hold = null
                }
            }

            openForm(committed, "QA")
            val successful = InboundSaveQaGate.Hold(committed)
            withHold(successful) { id ->
                val original = runBlocking {
                    val row = requireNotNull(items.findByNameSpec(committed, "QA"))
                    assertEquals(1.0, row.quantity, 0.0)
                    check(items.findByNameSpec(firstB, "Draft A") == null)
                    records.listByItem(row.id, 10).single()
                }
                check(original.id == id && original.type == "IN" && original.delta == 1.0)
                marker("INBOUND_A_SUCCESS_ENTERED_REAL_RESULT")
                leave()
                openForm(firstB, "Draft A")
                increment()
                focusDraftSpec()
                checkDraft(firstB, "Draft A")
                marker("INBOUND_B_DRAFT_IME_VISIBLE")
                successful.release.complete(Unit)
                runBlocking { withTimeout(8_000) { successful.complete.await() } }

                val banner = hasText(messages[0])
                val undo = hasText("Undo") and hasClickAction()
                waitFor(banner)
                val undoNode = compose.onNode(undo)
                assertAboveKeyboard(compose.onNode(banner))
                assertAboveKeyboard(undoNode)
                spec.assertIsFocused()
                checkDraft(firstB, "Draft A")
                marker("INBOUND_A_DETACHED_SUCCESS_UNDO_VISIBLE_ABOVE_IME")
                undoNode.performTouchInput { click() }
                compose.waitUntil(12_000) {
                    runBlocking {
                        val undoRows = records.listByItem(original.itemId, 10)
                        if (undoRows.size != 2) return@runBlocking false
                        val after = undoRows.single { it.id == original.id }
                        val compensation = undoRows.single { it.id != original.id }
                        check(after.revertedBy == compensation.id && compensation.reason == "REVERT" &&
                            compensation.note == "Revert #${original.id}" &&
                            compensation.type == "OUT" && compensation.delta == -1.0)
                        check(items.getById(original.itemId)?.quantity == 0.0)
                        check(items.findByNameSpec(firstB, "Draft A") == null)
                        true
                    }
                }
                checkDraft(firstB, "Draft A")
                marker("INBOUND_A_UNDO_EXACT_RECORD_B_UNCHANGED")
                leave()
            }

            val beforeDuplicate = runBlocking {
                Triple(items.getById(seed), items.countInStock(), records.listAllForExport())
            }
            openForm(duplicate, "QA")
            val failed = InboundSaveQaGate.Hold(duplicate, ErrCode.DUPLICATE_ITEM)
            withHold(failed) { id ->
                assertEquals(seed, id)
                marker("INBOUND_A_DUP_ENTERED_REAL_DB_ERROR")
                leave()
                openForm(nextB, "Draft B")
                increment()
                checkDraft(nextB, "Draft B")
                failed.release.complete(Unit)
                runBlocking { withTimeout(8_000) { failed.complete.await() } }
                waitFor(hasText(messages[1]))
                compose.onNodeWithText(messages[1]).assertIsDisplayed()
                checkDraft(nextB, "Draft B")
                for (action in listOf("Undo", "Add quantity", "Create separate spec")) {
                    compose.onNode(hasText(action) and hasClickAction()).assertDoesNotExist()
                }
                compose.onNode(dupeTitle).assertDoesNotExist()
                val after = runBlocking {
                    check(items.findByNameSpec(nextB, "Draft B") == null)
                    Triple(items.getById(seed), items.countInStock(), records.listAllForExport())
                }
                assertEquals(beforeDuplicate, after)
                marker("INBOUND_A_DETACHED_DUP_NAMED_NO_ACTION_B_UNCHANGED")
                leave()
            }
            waitGone(hasText(messages[1]))
            openForm(positive, "QA")
            submit()
            waitGone(hasTestTag("qa.inbound.name"))
            waitFor(hasText("Added, now 1"))
            marker("INBOUND_CURRENT_SUCCESS_CLOSES_FORM")

            openForm(duplicate, "QA")
            submit()
            waitFor(dupeTitle)
            compose.onNode(dupeTitle).assertIsDisplayed()
            compose.onNodeWithText("Add quantity").assertIsDisplayed()
            compose.onNodeWithText("Create separate spec").assertIsDisplayed()
            marker("INBOUND_CURRENT_DUP_DIALOG_STILL_WORKS")
        }
    }
}
