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
import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class InboundUnitLabelsActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun englishUnitPickerShowsEveryOptionAndKeepsCanonicalSelectionWithoutSaving() {
        val args = InstrumentationRegistry.getArguments()
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }
        fun evidence(marker: String) = inst.sendStatus(2, Bundle().apply {
            putString("inventoryQaEvidence", marker)
        })
        val db = AppDatabase.get(context)
        fun assertNoStockOrRecords() = runBlocking {
            assertEquals(0, db.itemDao().countInStock())
            assertEquals(0, db.recordDao().listAllForExport().size)
        }
        fun memo() = runBlocking { db.categoryDao().getMemo(Constants.MEMO_LAST_UNIT) }
        assertNoStockOrRecords()
        assertNull(memo())
        val add = hasContentDescription("Add Stock") and hasClickAction()
        val title = hasText("Select unit", substring = false)
        fun option(label: String) = hasText(label, substring = false) and hasClickAction() and hasAnyAncestor(isDialog())
        fun unitField(label: String) = hasText(label, substring = false) and hasClickAction() and !hasAnyAncestor(isDialog())
        fun waitOne(matcher: SemanticsMatcher) {
            compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            waitOne(add)
            compose.onNode(add).assertIsDisplayed().performClick()
            waitOne(unitField("pcs"))
            compose.onNode(unitField("pcs")).performScrollTo().assertIsDisplayed().performClick()
            waitOne(title)
            for (label in listOf("pcs", "pc", "bottle", "pack", "box", "bag", "tube", "g", "ml")) {
                compose.onNode(option(label)).assertIsDisplayed().assertHasClickAction()
            }
            evidence("INBOUND_UNIT_NINE_LABELS_VISIBLE")
            compose.onNode(option("ml")).performClick()
            compose.onNode(title).assertDoesNotExist()
            waitOne(unitField("ml"))
            compose.onNode(unitField("ml")).assertIsDisplayed()
            scenario.onActivity { activity ->
                val vm = ViewModelProvider(activity)[MainViewModel::class.java]
                assertEquals("毫升", vm.inbound.value.unit)
            }
            compose.waitUntil(15_000) { memo() == "毫升" }
            evidence("INBOUND_UNIT_CANONICAL_MEMO_VERIFIED")
        }
        assertEquals("毫升", memo())
        assertNoStockOrRecords()
        evidence("INBOUND_UNIT_NO_INVENTORY_WRITE")
    }
}
