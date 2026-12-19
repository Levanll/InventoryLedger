package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

class InboundLowThresholdActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun decimalDraftSurvivesSeparateEditsAndSavesSyntheticThreshold() {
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
        val db = AppDatabase.get(context)
        val name = "QA Decimal Threshold"
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply {
            putString("inventoryQaEvidence", value)
        })
        runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
        }
        val add = hasTestTag("qa-threshold-add") and hasClickAction()
        val deny = hasText("Don't allow") or hasText("不允许")
        fun edit(tag: String) = hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))
        fun exact(value: String) =
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(value))

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            compose.waitUntil(15_000) {
                compose.onAllNodes(deny).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(add, useUnmergedTree = true).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(deny).fetchSemanticsNodes().size == 1) compose.onNode(deny).performClick()
            compose.onNode(add, useUnmergedTree = true).assertIsDisplayed().performClick()

            val nameField = compose.onNode(edit("qa-threshold-name"), useUnmergedTree = true)
            nameField.performScrollTo().assertIsDisplayed()
            nameField.performTextReplacement(name)
            nameField.assert(exact(name))

            val threshold = compose.onNode(edit("qa-threshold-value"), useUnmergedTree = true)
            threshold.performScrollTo().assertIsDisplayed()
            threshold.performTextReplacement("")
            threshold.performTextInput("0")
            threshold.assert(exact("0"))
            threshold.performTextInput(".")
            threshold.assert(exact("0."))
            threshold.performTextInput("5")
            threshold.assert(exact("0.5"))
            evidence("INBOUND_THRESHOLD_FRACTION_EDITABLE")

            val save = compose.onNodeWithTag("qa-threshold-save", useUnmergedTree = true)
            threshold.performTextReplacement("1,2.3")
            threshold.assert(exact("1,2.3"))
            compose.onNodeWithText("Enter a valid non-negative number").assertExists()
            save.assertIsNotEnabled()
            runBlocking { assertTrueEmpty(db) }
            evidence("INBOUND_THRESHOLD_INVALID_PROTECTS_SAVE")

            threshold.performTextReplacement("0.5")
            threshold.assert(exact("0.5"))
            save.assertIsEnabled().performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodes(add, useUnmergedTree = true).fetchSemanticsNodes().size == 1
            }
        }
        runBlocking {
            val item = db.itemDao().findByNameSpec(name, "")
            assertNotNull(item)
            val saved = requireNotNull(item)
            assertEquals(0.5, saved.lowThreshold, 0.0)
            assertEquals(1.0, saved.quantity, 0.0)
            val rows = db.recordDao().listAllForExport()
            assertEquals(1, rows.size)
            assertEquals(saved.id, rows.single().itemId)
            assertEquals(RecType.IN, rows.single().type)
        }
        evidence("INBOUND_THRESHOLD_SYNTHETIC_ROW_VERIFIED")
    }

    private suspend fun assertTrueEmpty(db: AppDatabase) {
        assertEquals(0, db.itemDao().countInStock())
        assertEquals(0, db.recordDao().listAllForExport().size)
    }
}
