package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.domain.QaUpdateCheck
import cn.levanll.inventory.domain.UpdateInfo
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.DownloadUiState
import cn.levanll.inventory.ui.MainViewModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ManualUpdateUnconfirmedActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun reportsUnknownHonestlyAndStillOffersAnAvailableUpdate() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        fun version() = context.packageManager.getPackageInfo(context.packageName, 0).let {
            it.versionName to it.longVersionCode
        }
        val versionBefore = version()
        val updateCache = File(context.cacheDir, "updates")
        assertTrue(updateCache.listFiles().orEmpty().isEmpty())
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        fun text(value: String) = hasText(value, substring = false)
        fun clickable(value: String) = text(value) and hasClickAction()
        fun inDialog(value: String) = text(value) and hasAnyAncestor(isDialog())
        fun waitForNoDialog() = compose.waitUntil(10_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        QaUpdateCheck.manualCalls.set(0)
        QaUpdateCheck.manualResult = null
        QaUpdateCheck.active = true
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var vm: MainViewModel
                scenario.onActivity {
                    I18n.set(Lang.EN)
                    vm = ViewModelProvider(it)[MainViewModel::class.java]
                }
                waitFor(inDialog("Allow update checks?"))
                compose.onNode(inDialog("Allow") and hasClickAction()).performClick()
                waitForNoDialog()
                waitFor(clickable("Stats"))
                compose.onNode(clickable("Stats")).performClick()
                waitFor(clickable("⋯"))
                compose.onNode(clickable("⋯")).performClick()
                waitFor(text("Settings"))
                waitFor(clickable("Version"))
                compose.onNode(clickable("Version")).performScrollTo().performClick()
                waitFor(text("No update was confirmed."))
                compose.onNode(text("No update was confirmed.")).assertIsDisplayed()
                compose.onNode(text("Already up to date")).assertDoesNotExist()
                waitForNoDialog()
                assertEquals(1, QaUpdateCheck.manualCalls.get())
                assertNull(vm.settings.value.newVersion)
                assertEquals(DownloadUiState.Idle, vm.download.value)
                evidence("UPDATE_CHECK_NULL_IS_UNCONFIRMED")

                QaUpdateCheck.manualResult = UpdateInfo(
                    "99.0.0", "https://example.invalid/qa-never-download.apk", 123L, "QA synthetic update"
                )
                compose.onNode(clickable("Version")).performScrollTo().performClick()
                waitFor(inDialog("Version 99.0.0 available"))
                compose.onNode(inDialog("Version 99.0.0 available")).assertIsDisplayed()
                compose.onNode(inDialog("Update now") and hasClickAction()).assertIsDisplayed()
                compose.onNode(inDialog("Later") and hasClickAction()).performClick()
                waitForNoDialog()
                assertEquals(2, QaUpdateCheck.manualCalls.get())
                assertNull(vm.settings.value.newVersion)
                assertEquals(DownloadUiState.Idle, vm.download.value)
                evidence("UPDATE_CHECK_POSITIVE_STILL_OFFERS_UPDATE")
            }
        } finally {
            QaUpdateCheck.active = false
            QaUpdateCheck.manualResult = null
        }
        assertEquals(versionBefore, version())
        assertTrue(updateCache.listFiles().orEmpty().isEmpty())
        evidence("UPDATE_CHECK_NO_DOWNLOAD_OR_INSTALL")
    }
}
