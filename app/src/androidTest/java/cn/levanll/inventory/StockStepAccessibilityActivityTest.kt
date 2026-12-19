package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StockStepAccessibilityActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    // Run alone on a fresh debug install in a disposable API 34 AVD; discard the AVD afterward.
    @Test
    fun namesDisambiguateLotsAndDisabledRemoveRemainsDisabled() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }

        val db = AppDatabase.get(context)
        val service = InventoryService(db)
        val (smallId, largeId) = runBlocking {
            check(db.itemDao().countInStock() == 0) { "Expected a fresh debug install with no stock" }
            fun input(spec: String, quantity: Double) = InboundInput(
                name = "QA Milk", spec = spec, unit = "件", qty = quantity, categoryId = null
            )
            service.inbound(input("Small lot", 0.5)).itemId to
                service.inbound(input("Large lot", 3.0)).itemId
        }
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

        fun stockButton(label: String) = compose.onNode(hasContentDescription(label) and button)
        fun waitForOne(matcher: SemanticsMatcher) {
            compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.ZH) }
            val decline = hasText("不允许") or hasText("Don't allow")
            waitForOne(decline)
            compose.onNode(decline).performClick()
            waitForOne(hasContentDescription("增加库存：QA Milk（Small lot）") and button)
            stockButton("增加库存：QA Milk（Small lot）").assertHasClickAction().assertIsEnabled()
            stockButton("减少库存：QA Milk（Small lot）").assertHasClickAction().assertIsNotEnabled()
            stockButton("增加库存：QA Milk（Large lot）").assertHasClickAction().assertIsEnabled()
            stockButton("减少库存：QA Milk（Large lot）").assertHasClickAction().assertIsEnabled()

            scenario.onActivity { I18n.set(Lang.EN) }
            stockButton("Add stock: QA Milk (Small lot)").assertHasClickAction().assertIsEnabled()
            stockButton("Remove stock: QA Milk (Small lot)").assertHasClickAction().assertIsNotEnabled()
            stockButton("Add stock: QA Milk (Large lot)").assertHasClickAction().assertIsEnabled()
            stockButton("Remove stock: QA Milk (Large lot)").assertHasClickAction().assertIsEnabled()

            // Exercise each real action on a different synthetic lot.
            stockButton("Remove stock: QA Milk (Large lot)").performClick()
            compose.waitUntil(15_000) { runBlocking { db.itemDao().getById(largeId)?.quantity == 2.0 } }
            runBlocking { assertEquals(0.5, requireNotNull(db.itemDao().getById(smallId)).quantity, 0.0) }
            stockButton("Add stock: QA Milk (Small lot)").performClick()
            compose.waitUntil(15_000) { runBlocking { db.itemDao().getById(smallId)?.quantity == 1.5 } }
            compose.waitUntil(15_000) {
                val enabledRemove = hasContentDescription("Remove stock: QA Milk (Small lot)") and button and isEnabled()
                compose.onAllNodes(enabledRemove).fetchSemanticsNodes().size == 1
            }
            stockButton("Remove stock: QA Milk (Small lot)").assertIsEnabled()
            runBlocking {
                assertEquals(2.0, requireNotNull(db.itemDao().getById(largeId)).quantity, 0.0)
                val smallRecords = db.recordDao().listByItem(smallId, 10)
                val largeRecords = db.recordDao().listByItem(largeId, 10)
                assertEquals(2, smallRecords.size)
                assertEquals(2, largeRecords.size)
                assertEquals(RecType.IN, smallRecords.first().type)
                assertEquals(RecType.OUT, largeRecords.first().type)
            }
        }
    }
}
