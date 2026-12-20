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
import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class InboundQuantitySemanticsActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun namesControlsAndTracksDraftQuantityWithoutSaving() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        fun verifyEmpty() = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            assertEquals(0, db.recordDao().listAllForExport().size)
            assertNull(db.categoryDao().getMemo(Constants.MEMO_LAST_UNIT))
        }
        verifyEmpty()
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        fun action(name: String) = compose.onNode(hasContentDescription(name, substring = false) and button and hasClickAction())
        val minus = action("Decrease inbound quantity")
        val plus = action("Increase inbound quantity")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val dialog = isDialog()
            val consentTitle = hasText("Allow update checks?", substring = false) and hasAnyAncestor(dialog)
            compose.waitUntil(15_000) { compose.onAllNodes(consentTitle).fetchSemanticsNodes().size == 1 }
            compose.onNode(consentTitle).assertIsDisplayed()
            val decline = hasText("Don't allow", substring = false) and hasClickAction() and hasAnyAncestor(dialog)
            compose.onNode(decline).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            scenario.onActivity { activity ->
                val settings = ViewModelProvider(activity)[MainViewModel::class.java].settings.value
                assertEquals(true, settings.consentLoaded)
                assertEquals(false, settings.updateCheckEnabled)
            }
            fun expectQty(expected: Double) = scenario.onActivity { activity ->
                val state = ViewModelProvider(activity)[MainViewModel::class.java].inbound.value
                assertEquals("件", state.unit)
                assertEquals(expected, state.qty, 0.0)
            }
            val add = hasTestTag("qa-inbound-qty-open") and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(add).fetchSemanticsNodes().size == 1 }
            compose.onNode(add).assertIsDisplayed().performClick()
            minus.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            plus.assertIsDisplayed().assertIsEnabled()
            expectQty(1.0)
            plus.performClick()
            minus.assertIsEnabled()
            expectQty(2.0)
            minus.performClick()
            minus.assertIsNotEnabled()
            expectQty(1.0)
            evidence("INBOUND_QUANTITY_SEMANTICS_AND_DRAFT_VERIFIED")
        }
        verifyEmpty()
        evidence("INBOUND_QUANTITY_NO_STOCK_WRITES")
    }
}
