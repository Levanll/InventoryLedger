package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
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
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.QaInventoryScopeHold
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class InventoryFilterScopeActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun filteredRowsNeverAppearForAnUnloadedScope() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val categories = CategoryService(db)
        val inventory = InventoryService(db)
        data class Seed(val label: String, val root: Long, val live: Long, val used: Long)
        val (alpha, beta) = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
                check(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            assertEquals(0, db.recordDao().listAllForExport().size)
            listOf("QA Alpha", "QA Beta").map { label ->
                val root = categories.create(null, label)
                val live = inventory.inbound(InboundInput(name = "$label live", spec = "QA",
                    unit = "件", qty = 1.0, categoryId = root)).itemId
                val used = inventory.inbound(InboundInput(name = "$label used", spec = "QA",
                    unit = "件", qty = 1.0, categoryId = root)).itemId
                assertEquals(0.0, inventory.adjustQuantity(used, -1.0), 0.0)
                Seed(label, root, live, used)
            }
        }
        val ids = listOf(alpha.live, alpha.used, beta.live, beta.used)
        fun snapshot() = runBlocking { ids.map { db.itemDao().getById(it) } to db.recordDao().listAllForExport() }
        val before = snapshot()
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        val group = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange
        ) and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.SelectableGroup)
        val vertical = hasTestTag("qa_inventory_scope_rows")
        val dialog = isDialog()
        fun txt(value: String) = hasText(value, substring = false)
        fun click(value: String) = txt(value) and hasClickAction()
        fun chip(seed: Seed) = txt(seed.label) and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.Role,
            androidx.compose.ui.semantics.Role.RadioButton
        )
        fun live(seed: Seed) = hasClickAction() and hasContentDescription("Remove stock: ${seed.label} live (QA)", substring = false)
        fun used(seed: Seed) = hasClickAction() and hasContentDescription("Delete used-up item: ${seed.label} used (QA)", substring = false)
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }
        fun choose(seed: Seed) {
            compose.onNode(group).performScrollToNode(chip(seed))
            compose.onNode(chip(seed)).assertIsDisplayed().performClick()
        }
        fun scrollTo(m: SemanticsMatcher) {
            compose.onNode(vertical).performScrollToNode(m)
            compose.onNode(m).assertIsDisplayed()
        }
        fun rowsAbsent() {
            compose.onNode(vertical).assertDoesNotExist()
            for (s in listOf(alpha, beta)) {
                compose.onNode(live(s)).assertDoesNotExist()
                compose.onNode(used(s)).assertDoesNotExist()
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            lateinit var vm: MainViewModel
            scene.onActivity {
                I18n.set(Lang.EN)
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            waitFor(txt("Allow update checks?") and hasAnyAncestor(dialog))
            compose.onNode(click("Don't allow") and hasAnyAncestor(dialog)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            waitFor(group)
            fun verify(seed: Seed) {
                compose.waitUntil(15_000) {
                    val s = vm.inventory.value
                    !s.loading && !s.filterLoadFailed && s.ownsVisibleRows && s.selectedCat == seed.root &&
                        s.items.map { it.id } == listOf(seed.live) && s.usedUp.map { it.id } == listOf(seed.used)
                }
                compose.onNode(chip(seed)).assertIsSelected()
                scrollTo(live(seed))
                scrollTo(used(seed))
                val other = if (seed == alpha) beta else alpha
                compose.onNode(live(other)).assertDoesNotExist()
                compose.onNode(used(other)).assertDoesNotExist()
            }
            choose(alpha)
            compose.waitUntil(15_000) { vm.inventory.value.ownsVisibleRows && vm.inventory.value.selectedCat == alpha.root }
            val expand = hasClickAction() and hasContentDescription("Expand used-up", substring = false)
            scrollTo(expand)
            compose.onNode(expand).performClick()
            verify(alpha)

            fun held(seed: Seed, fail: Boolean, advance: () -> Unit, checkHeld: () -> Unit) {
                val gate = QaInventoryScopeHold.Gate(seed.root, fail)
                check(QaInventoryScopeHold.pending.compareAndSet(null, gate))
                try {
                    advance()
                    compose.waitUntil(15_000) { gate.entered.isCompleted }
                    assertEquals(seed.root, runBlocking { gate.entered.await() })
                    checkHeld()
                    gate.release.complete(Unit)
                    compose.waitUntil(15_000) { gate.resumed.isCompleted && gate.finished.isCompleted }
                } finally {
                    gate.release.complete(Unit)
                    QaInventoryScopeHold.pending.compareAndSet(gate, null)
                }
            }
            held(beta, false, { choose(beta) }) {
                compose.onNode(chip(beta)).assertIsSelected()
                val s = vm.inventory.value
                check(s.loading && !s.ownsVisibleRows && !s.filterLoadFailed)
                rowsAbsent()
            }
            verify(beta)
            evidence("INVENTORY_SCOPE_HIDES_STALE_THEN_PUBLISHES")
            held(alpha, true, { choose(alpha) }) {
                check(vm.inventory.value.loading && !vm.inventory.value.ownsVisibleRows)
                rowsAbsent()
            }
            val failure = txt("Could not load inventory for the current filter.")
            waitFor(failure)
            compose.onNode(failure).assertIsDisplayed()
            rowsAbsent()
            compose.onNode(click("Retry")).assertIsDisplayed().performClick()
            verify(alpha)
            compose.onNode(failure).assertDoesNotExist()
            evidence("INVENTORY_SCOPE_FAILURE_RETRIES_EXACT_FILTER")
            held(beta, false, { choose(beta) }) {
                rowsAbsent()
                choose(alpha)
                verify(alpha)
            }
            verify(alpha)
            held(alpha, true, { scene.onActivity { vm.refreshInventory() } }) {
                verify(alpha)
                compose.onNode(failure).assertDoesNotExist()
            }
            verify(alpha)
            compose.onNode(failure).assertDoesNotExist()
        }
        assertEquals(before, snapshot())
        evidence("INVENTORY_SCOPE_STALE_AND_SAME_FILTER_NO_WRITES")
    }
}
