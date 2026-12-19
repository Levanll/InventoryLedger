package cn.levanll.inventory

import android.Manifest
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.ui.ScanScreen
import cn.levanll.inventory.ui.ScanSessionQaProbe
import cn.levanll.inventory.ui.theme.InventoryTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ScanSessionActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private data class Session(
        val providerAllowed: () -> Boolean,
        val decoded: (String) -> Unit,
    )

    @Test
    fun exitingAndReopeningIgnoresOldProviderAndOldDecode() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val disposable = InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true"
        check(disposable && Build.VERSION.SDK_INT == 34 && Build.FINGERPRINT.contains("sdk_gphone") &&
            target.packageName == "cn.levanll.inventory" &&
            (target.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        instrumentation.uiAutomation.grantRuntimePermission(target.packageName, Manifest.permission.CAMERA)
        val sessions = mutableListOf<Session>()
        val opened = mutableStateOf(false)
        val delivered = mutableStateListOf<String>()
        val deliveryCount = AtomicInteger()

        instrumentation.runOnMainSync {
            check(ScanSessionQaProbe.onSession == null)
            ScanSessionQaProbe.onSession = { provider, decoded -> sessions.add(Session(provider, decoded)) }
        }

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        InventoryTheme {
                            if (opened.value) {
                                ScanScreen(onScanned = { delivered.add(it); deliveryCount.incrementAndGet() }, onClose = { opened.value = false })
                            } else {
                                Column {
                                    Button(onClick = { opened.value = true }) { Text("Open test scanner") }
                                    Text("Delivered: " + delivered.joinToString())
                                }
                            }
                        }
                    }
                }

                val open = compose.onNodeWithText("Open test scanner")
                val back = compose.onNode(hasClickAction() and
                    (hasContentDescription("Back") or hasContentDescription("返回")))
                val title = compose.onNode(hasText("Scan barcode") or hasText("扫条码"))
                open.assertIsDisplayed().performClick()
                title.assertIsDisplayed()
                compose.runOnIdle {
                    assertEquals(1, sessions.size)
                    assertTrue(sessions.single().providerAllowed())
                }

                back.performClick()
                open.assertIsDisplayed()
                compose.runOnIdle { assertFalse(sessions.first().providerAllowed()) }
                open.performClick()
                title.assertIsDisplayed()
                compose.runOnIdle {
                    assertEquals(2, sessions.size)
                    assertFalse(sessions[0].providerAllowed())
                    assertTrue(sessions[1].providerAllowed())
                    sessions[0].decoded("synthetic-old")
                    sessions[1].decoded("synthetic-current")
                    sessions[1].decoded("synthetic-duplicate")
                }
                compose.waitUntil(5_000) { deliveryCount.get() > 0 }
                compose.runOnIdle { assertEquals(listOf("synthetic-current"), delivered.toList()) }
                back.performClick()
                compose.onNodeWithText("Delivered: synthetic-current").assertIsDisplayed()
            }
        } finally {
            instrumentation.runOnMainSync { ScanSessionQaProbe.onSession = null }
        }
    }
}
