package cn.levanll.inventory

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CameraDeniedManualEntryTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun permissionDenialAllowsManualReturnWithoutLosingDraft() {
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
        fun cameraDenied() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_DENIED
        assertTrue(cameraDenied())
        val db = AppDatabase.get(context)
        fun checkEmpty() = runBlocking {
            assertEquals(0, db.itemDao().countInStock())
            assertEquals(0, db.recordDao().listAllForExport().size)
        }
        checkEmpty()
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply {
            putString("inventoryQaEvidence", value)
        })
        val controllerPackages = setOf("com.google.android.permissioncontroller", "com.android.permissioncontroller")
        fun denyIfPromptWords(words: List<String>): AccessibilityNodeInfo? {
            val root = inst.uiAutomation.rootInActiveWindow ?: return null
            val pkg = root.packageName?.toString() ?: return null
            if (pkg !in controllerPackages) return null
            if (words.none { root.findAccessibilityNodeInfosByText(it).isNotEmpty() }) return null
            return root.findAccessibilityNodeInfosByViewId("$pkg:id/permission_deny_button").singleOrNull()
        }
        val add = hasClickAction() and hasTestTag("qa-denial-open-inbound")
        val scan = hasClickAction() and hasTestTag("qa-denial-open-scanner")
        val name = "QA draft before camera denial"
        fun draftField() = compose.onNode(
            hasSetTextAction() and (hasTestTag("qa-denial-draft-name") or
                hasAnyAncestor(hasTestTag("qa-denial-draft-name"))), useUnmergedTree = true,
        )
        val exactDraft = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(name))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val notifications = listOf("send you notifications", "notifications")
            compose.waitUntil(15_000) { denyIfPromptWords(notifications) != null ||
                compose.onAllNodes(add, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            denyIfPromptWords(notifications)?.let { assertTrue(it.performAction(AccessibilityNodeInfo.ACTION_CLICK)) }
            compose.onNode(add, useUnmergedTree = true).assertIsDisplayed().performClick()

            draftField().performScrollTo().performTextReplacement(name)
            draftField().assert(exactDraft)
            compose.onNode(scan, useUnmergedTree = true).performScrollTo().assertIsDisplayed().performClick()
            val camera = listOf("take pictures", "record video", "camera")
            compose.waitUntil(15_000) { denyIfPromptWords(camera) != null }
            val deny = requireNotNull(denyIfPromptWords(camera))
            assertTrue(deny.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            assertTrue(cameraDenied())
            evidence("CAMERA_PERMISSION_ACTUALLY_DENIED")
            compose.onNodeWithText("Scanning needs camera permission. You can still add items manually.").assertIsDisplayed()
            compose.onNodeWithText("Grant again").assertIsDisplayed()
            compose.onNodeWithText("Continue without scanning").assertIsDisplayed().performClick()
            compose.onNodeWithText("Continue without scanning").assertDoesNotExist()
            draftField().performScrollTo().assert(exactDraft)
            evidence("CAMERA_MANUAL_ENTRY_RETAINS_DRAFT")
            assertTrue(cameraDenied())
        }
        checkEmpty()
        evidence("CAMERA_MANUAL_ENTRY_NO_DATA_WRITE")
    }
}
