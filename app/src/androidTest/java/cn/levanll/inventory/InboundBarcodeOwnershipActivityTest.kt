package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.BarcodeLookupService.ProductInfo
import cn.levanll.inventory.domain.BarcodeLookupService.Source
import cn.levanll.inventory.ui.InboundBarcodeOwnershipQa
import cn.levanll.inventory.ui.InboundBarcodeOwnershipQa.Script
import cn.levanll.inventory.ui.InboundUiState
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class InboundBarcodeOwnershipActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun syntheticBarcodeCompletionsBelongOnlyToCurrentFormAndRequest() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            target.packageName == "cn.levanll.inventory" &&
            (target.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(target)
        fun snapshot() = runBlocking(Dispatchers.IO) {
            val sql = db.openHelper.readableDatabase
            listOf("item", "stock_record", "barcode_memo").associateWith { table ->
                sql.query("SELECT * FROM $table ORDER BY 1").use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add((0 until cursor.columnCount).map {
                            if (cursor.isNull(it)) null else cursor.getString(it)
                        })
                    }
                }
            }
        }
        val before = snapshot()
        check(before.values.all { it.isEmpty() })
        val fab = hasContentDescription("入库") and hasClickAction()
        val back = hasContentDescription("返回") and hasClickAction()
        fun marker(value: String) { Log.i("InvBarcodeOwnQa", value) }
        fun info(code: String, name: String, source: Source, categoryId: Long? = null) =
            ProductInfo(code, name, brand = null, spec = "QA spec", categoryHint = null,
                categoryId = categoryId, source = source)
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        val now = System.currentTimeMillis()
        val localId = 43001L
        val categoryId = 43002L
        val localCode = "QA-SYNTH-LOCAL"
        val local = info(localCode, "QA Local Record", Source.ITEM, categoryId)
        val row = ItemEntity(id = localId, name = "QA Local Record", spec = "QA local spec",
            unit = "克", barcode = localCode, categoryId = categoryId, quantity = 4.0,
            expiryEnabled = true, productionDate = now, shelfLifeDays = 34, createdAt = now, updatedAt = now)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val decline = hasText("Don't allow") or hasText("不允许")
            compose.waitUntil(15_000) {
                compose.onAllNodes(decline).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(fab).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) compose.onNode(decline).performClick()
            fun state(): InboundUiState {
                var result: InboundUiState? = null
                scenario.onActivity { result = ViewModelProvider(it)[MainViewModel::class.java].inbound.value }
                return requireNotNull(result)
            }
            fun open() {
                waitFor(fab)
                compose.onNode(fab).assertIsDisplayed().performClick()
                compose.waitUntil(15_000) { !state().initializing && state().openError == null }
                assertEquals("", state().name)
                assertNull(state().barcode)
            }
            fun leave() { compose.onNode(back).assertIsDisplayed().performClick() }
            fun readDraft() {
                val draft = state()
                assertEquals("", draft.name)
                assertEquals("", draft.spec)
                assertNull(draft.barcode)
                assertNull(draft.existingItemId)
                assertNull(draft.scanSuggestion)
                check(!draft.lookingUp && !draft.showScanner)
            }
            fun start(script: Script, phase: String) {
                InboundBarcodeOwnershipQa.enqueue(script)
                // Directly deliver invented data to the already-accepted callback. No scanner,
                // camera, credential, network, real barcode cache, or real stock lookup is used.
                scenario.onActivity {
                    val vm = ViewModelProvider(it)[MainViewModel::class.java]
                    check(!vm.inbound.value.showScanner)
                    vm.onBarcodeScanned(script.code)
                }
                assertEquals(phase, runBlocking { withTimeout(8_000) { script.entered.await() } })
                val current = state()
                assertEquals(script.code, current.barcode)
                check(current.lookingUp && !current.showScanner)
            }
            fun finish(script: Script, expected: String) {
                check(script.release.complete(Unit))
                assertEquals(expected, runBlocking { withTimeout(8_000) { script.finished.await() } })
            }

            open()
            val expiredMiss = Script("QA-SYNTH-STALE-MISS", null, heldStage = "provider")
            start(expiredMiss, "provider")
            leave()
            open()
            finish(expiredMiss, "stale-provider")
            readDraft()
            compose.onNodeWithText("未查到该条码的商品信息，请手动填写").assertDoesNotExist()
            marker("BARCODE_OWNERSHIP_OLD_MISS_LEAVES_REOPENED_FORM")

            val sameCode = "QA-SYNTH-SAME"
            val oldNet = Script(sameCode, info(sameCode, "QA Older Result", Source.NET_OFF), heldStage = "provider")
            val newestNet = Script(sameCode, info(sameCode, "QA Newer Result", Source.NET_GOUPC), heldStage = "provider")
            start(oldNet, "provider")
            start(newestNet, "provider")
            finish(oldNet, "stale-provider")
            assertEquals(sameCode, state().barcode)
            check(state().lookingUp)
            assertNull(state().scanSuggestion)
            compose.onNodeWithText("QA Older Result", substring = false).assertDoesNotExist()
            finish(newestNet, "current-network")
            check(!state().lookingUp)
            assertEquals("QA Newer Result", state().scanSuggestion?.name)
            assertNull(state().existingItemId)
            compose.onNodeWithText("QA Newer Result", substring = false).assertIsDisplayed()
            marker("BARCODE_OWNERSHIP_SAME_CODE_OLDER_NETWORK_REJECTED_LATEST_RETAINED")
            leave()

            open()
            val expiredCategory = Script(localCode, local, "QA Local Category", row, "category")
            start(expiredCategory, "category")
            leave()
            open()
            finish(expiredCategory, "stale-category")
            assertEquals(1, expiredCategory.categoryCalls.get())
            assertEquals(0, expiredCategory.itemCalls.get())
            readDraft()
            marker("BARCODE_OWNERSHIP_AFTER_LOCAL_CATEGORY_STOPS_OBSOLETE_ITEM_READ")

            val expiredItem = Script(localCode, local, "QA Local Category", row, "item")
            start(expiredItem, "item")
            leave()
            open()
            finish(expiredItem, "stale-item")
            assertEquals(1, expiredItem.categoryCalls.get())
            assertEquals(1, expiredItem.itemCalls.get())
            readDraft()
            marker("BARCODE_OWNERSHIP_LATE_LOCAL_ITEM_CANNOT_BIND_REOPENED_FORM")

            val currentMiss = Script("QA-SYNTH-CURRENT-MISS", null, heldStage = "provider")
            start(currentMiss, "provider")
            finish(currentMiss, "current-no-hit")
            check(!state().lookingUp)
            assertEquals(currentMiss.code, state().barcode)
            assertNull(state().existingItemId)
            waitFor(hasText("未查到该条码的商品信息，请手动填写", substring = false))
            marker("BARCODE_OWNERSHIP_CURRENT_NO_HIT_RETAINS_MANUAL_FORM_NOTICE")

            val currentLocal = Script(localCode, local, "QA Local Category", row, "item")
            start(currentLocal, "item")
            finish(currentLocal, "current-local")
            val bound = state()
            assertEquals(localId, bound.existingItemId)
            assertEquals("QA Local Record", bound.name)
            assertEquals("QA local spec", bound.spec)
            assertEquals("克", bound.unit)
            assertEquals(categoryId, bound.categoryId)
            assertEquals("QA Local Category", bound.categoryPath)
            assertEquals(1.0, bound.qty, 0.0)
            check(bound.expiryEnabled && !bound.lookingUp)
            assertEquals(now, bound.productionDate)
            assertEquals(34, bound.shelfLifeDays)
            marker("BARCODE_OWNERSHIP_CURRENT_LOCAL_BINDS_EXACT_SYNTHETIC_ITEM")
            leave()
        }
        InboundBarcodeOwnershipQa.assertDrained()
        assertEquals(7, InboundBarcodeOwnershipQa.accepted.get())
        assertEquals(before, snapshot())
        marker("BARCODE_OWNERSHIP_NO_CAMERA_CACHE_PROVIDER_OR_BUSINESS_WRITES")
    }
}
