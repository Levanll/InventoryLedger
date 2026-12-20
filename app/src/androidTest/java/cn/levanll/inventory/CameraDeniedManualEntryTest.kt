package cn.levanll.inventory

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import java.util.Locale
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
        val automation = inst.uiAutomation
        val originalFlags = automation.serviceInfo.flags
        val controllerPackages = setOf("com.google.android.permissioncontroller", "com.android.permissioncontroller")
        val cameraWords = listOf("take pictures", "record video", "camera")
        fun controllerRoots(): List<AccessibilityNodeInfo> =
            (automation.windows.mapNotNull { it.root } + listOfNotNull(automation.rootInActiveWindow))
                .filter { it.packageName?.toString() in controllerPackages }.distinctBy { it.windowId }
        fun hasCameraText(root: AccessibilityNodeInfo): Boolean =
            cameraWords.any { root.findAccessibilityNodeInfosByText(it).isNotEmpty() }
        fun denyNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
            controllerPackages.flatMap { owner ->
                root.findAccessibilityNodeInfosByViewId("$owner:id/permission_deny_button")
            }.filter {
                it.packageName?.toString() == root.packageName?.toString() &&
                    it.isVisibleToUser && it.isEnabled && it.isClickable &&
                    it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_CLICK }
            }.distinct()
        fun nativeCameraDeny(): AccessibilityNodeInfo? =
            controllerRoots().filter(::hasCameraText).flatMap(::denyNodes).singleOrNull()
        fun cameraWindowDiagnostic(): String {
            val activePackage = automation.rootInActiveWindow?.packageName
            val entries = controllerRoots().take(4).joinToString(",") {
                "${it.packageName}/${it.windowId}/camera=${hasCameraText(it)}/deny=${denyNodes(it).size}"
            }
            return "locale=${Locale.getDefault().toLanguageTag()}, active=$activePackage, controllers=[$entries]"
        }
        fun awaitCameraDeny(): AccessibilityNodeInfo {
            var captured: AccessibilityNodeInfo? = null
            try {
                compose.waitUntil(15_000) {
                    captured = nativeCameraDeny()
                    captured != null
                }
            } catch (error: ComposeTimeoutException) {
                throw AssertionError("Native camera deny not found after advancing Compose; ${cameraWindowDiagnostic()}", error)
            }
            return requireNotNull(captured).also { check(it.isVisibleToUser && it.isEnabled && it.isClickable) }
        }
        fun awaitCameraPromptDismissed() {
            val deadline = SystemClock.uptimeMillis() + 8_000L
            while (SystemClock.uptimeMillis() < deadline) {
                if (controllerRoots().none(::hasCameraText)) return
                SystemClock.sleep(100L)
            }
            error("Native camera prompt remained after deny; ${cameraWindowDiagnostic()}")
        }
        val add = hasClickAction() and hasTestTag("qa-denial-open-inbound")
        val scan = hasClickAction() and hasTestTag("qa-denial-open-scanner")
        val name = "QA draft before camera denial"
        fun draftField() = compose.onNode(
            hasSetTextAction() and (hasTestTag("qa-denial-draft-name") or
                hasAnyAncestor(hasTestTag("qa-denial-draft-name"))), useUnmergedTree = true,
        )
        val exactDraft = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(name))
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { I18n.set(Lang.EN) }
            val dialog = isDialog()
            val consentTitle = hasText("Allow update checks?", substring = false) and hasAnyAncestor(dialog)
            compose.waitUntil(15_000) { compose.onAllNodes(consentTitle).fetchSemanticsNodes().size == 1 }
            compose.onNode(consentTitle).assertIsDisplayed()
            val decline = hasText("Don't allow", substring = false) and hasClickAction() and hasAnyAncestor(dialog)
            compose.onNode(decline).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            compose.onNode(dialog).assertDoesNotExist()
            scenario.onActivity { activity ->
                val settings = ViewModelProvider(activity)[MainViewModel::class.java].settings.value
                assertEquals(true, settings.consentLoaded)
                assertEquals(false, settings.updateCheckEnabled)
            }
                compose.waitUntil(15_000) {
                    compose.onAllNodes(add, useUnmergedTree = true).fetchSemanticsNodes().size == 1
                }
                compose.onNode(add, useUnmergedTree = true).assertIsDisplayed().performClick()
                draftField().performScrollTo().performTextReplacement(name)
                draftField().assert(exactDraft)
                scenario.onActivity { activity ->
                    WindowInsetsControllerCompat(activity.window, activity.window.decorView)
                        .hide(WindowInsetsCompat.Type.ime())
                }
                compose.waitUntil(5_000) {
                    var hidden = false
                    scenario.onActivity { activity ->
                        hidden = ViewCompat.getRootWindowInsets(activity.window.decorView)
                            ?.isVisible(WindowInsetsCompat.Type.ime()) == false
                    }
                    hidden
                }
                compose.onNode(scan, useUnmergedTree = true).performScrollTo().assertIsDisplayed().performClick()
                android.util.Log.i("InventoryCameraQa", "scan_test_click_returned")
                compose.mainClock.autoAdvance = true
                compose.mainClock.advanceTimeByFrame()
                val deny = awaitCameraDeny()
                android.util.Log.i("InventoryCameraQa", "native_camera_deny_node_found")
                assertTrue(deny.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitCameraPromptDismissed()
                android.util.Log.i("InventoryCameraQa", "native_camera_dialog_dismissed")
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
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
        checkEmpty()
        evidence("CAMERA_MANUAL_ENTRY_NO_DATA_WRITE")
    }
}
