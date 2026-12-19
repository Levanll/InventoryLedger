package cn.levanll.inventory

import android.Manifest
import android.content.pm.ApplicationInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.camera.view.PreviewView
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.ui.ScanScreen
import cn.levanll.inventory.ui.theme.InventoryTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ScanCameraLifecycleActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun previewWithin(view: View): PreviewView? {
        if (view is PreviewView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            previewWithin(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    @Test
    fun realCameraXPreviewClosesAndReopensOnDisposableAvd() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            args.getString("emulatedBackCamera") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.FINGERPRINT.contains("sdk_gphone") &&
            app.packageName == "cn.levanll.inventory" &&
            (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.CAMERA)
        val cameras = app.getSystemService(CameraManager::class.java)
        val backIds = cameras.cameraIdList.filter { id ->
            cameras.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        }
        check(backIds.size == 1) { "Expected exactly one emulated back camera" }
        val backId = backIds.single()
        val available = AtomicReference<Boolean?>()
        val opened = mutableStateOf(false)
        val scans = AtomicInteger()
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) {
                if (cameraId == backId) available.set(true)
            }

            override fun onCameraUnavailable(cameraId: String) {
                if (cameraId == backId) available.set(false)
            }
        }

        cameras.registerAvailabilityCallback(callback, Handler(Looper.getMainLooper()))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val host = AtomicReference<MainActivity>()
                scenario.onActivity { activity ->
                    host.set(activity)
                    activity.setContent {
                        InventoryTheme {
                            if (opened.value) {
                                ScanScreen(onScanned = { scans.incrementAndGet() }, onClose = { opened.value = false })
                            } else {
                                Button(onClick = { opened.value = true }) { Text("Open lifecycle test scanner") }
                            }
                        }
                    }
                }

                val open = compose.onNodeWithText("Open lifecycle test scanner")
                val back = compose.onNode(hasClickAction() and
                    (hasContentDescription("Back") or hasContentDescription("返回")))

                fun preview(): PreviewView? {
                    val result = AtomicReference<PreviewView?>()
                    instrumentation.runOnMainSync {
                        result.set(previewWithin(host.get().window.decorView))
                    }
                    return result.get()
                }

                fun awaitStreaming(): PreviewView {
                    val result = AtomicReference<PreviewView?>()
                    compose.waitUntil(20_000) {
                        instrumentation.runOnMainSync {
                            val found = previewWithin(host.get().window.decorView)
                            if (found?.previewStreamState?.value == PreviewView.StreamState.STREAMING)
                                result.set(found)
                        }
                        result.get() != null && available.get() == false
                    }
                    return requireNotNull(result.get())
                }

                fun awaitReleased() {
                    compose.waitUntil(15_000) { available.get() == true && preview() == null }
                }

                awaitReleased()
                open.assertIsDisplayed().performClick()
                val first = awaitStreaming()
                back.performClick()
                open.assertIsDisplayed()
                awaitReleased()

                open.performClick()
                val second = awaitStreaming()
                assertNotSame(first, second)
                back.performClick()
                open.assertIsDisplayed()
                awaitReleased()
                assertEquals("No barcode was presented to the synthetic camera", 0, scans.get())
            }
        } finally {
            cameras.unregisterAvailabilityCallback(callback)
        }
    }
}
