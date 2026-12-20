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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.domain.QaSettingsUpdateHint
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.DownloadUiState
import cn.levanll.inventory.ui.MainViewModel
import java.io.File
import cn.levanll.inventory.data.db.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsUpdateHintActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun onlyShowsManualHintWhenEnabledWithoutNetworking() {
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
        val db = AppDatabase.get(context)
        fun checkStockEmpty() = runBlocking {
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
                check(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            assertEquals(0, db.recordDao().listAllForExport().size)
        }
        checkStockEmpty()
        val orig = I18n.lang
        val gate = QaSettingsUpdateHint.Gate()
        QaSettingsUpdateHint.auto.set(0)
        QaSettingsUpdateHint.manual.set(0)
        QaSettingsUpdateHint.gate = gate
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var vm: MainViewModel
                scenario.onActivity {
                    I18n.set(Lang.EN)
                    vm = ViewModelProvider(it)[MainViewModel::class.java]
                }
                waitFor(inDialog("Allow update checks?"))
                compose.onNode(inDialog("Don't allow") and hasClickAction()).performClick()
                waitForNoDialog()
                val categories = runBlocking { db.categoryDao().listAll() }
                waitFor(clickable("Stats"))
                compose.onNode(clickable("Stats")).performClick()
                waitFor(clickable("⋯"))
                compose.onNode(clickable("⋯")).performClick()
                waitFor(text("Settings"))
                val row = compose.onNodeWithTag("qa_settings_version_row")
                row.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
                val visibleVersion = "v${versionBefore.first}"
                compose.onNode(text(visibleVersion), useUnmergedTree = true).assertIsDisplayed()
                compose.onNode(text("Tap to check for updates"), useUnmergedTree = true).assertDoesNotExist()
                compose.onNode(text("Checking for updates…"), useUnmergedTree = true).assertDoesNotExist()
                assertEquals(0, QaSettingsUpdateHint.auto.get())
                assertEquals(0, QaSettingsUpdateHint.manual.get())
                evidence("SETTINGS_MANUAL_UPDATE_HINT_ABSENT_WITHOUT_CONSENT")

                val switch = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
                waitFor(switch)
                compose.onNode(switch).performScrollTo().performClick()
                compose.waitUntil(10_000) { vm.settings.value.updateCheckEnabled == true && QaSettingsUpdateHint.auto.get() == 1 }
                row.performScrollTo().assertIsDisplayed().assertIsEnabled()
                compose.onNode(text("Tap to check for updates"), useUnmergedTree = true).assertIsDisplayed()
                compose.onNode(text(visibleVersion), useUnmergedTree = true).assertIsDisplayed()
                row.performClick()
                compose.waitUntil(10_000) { gate.entered.isCompleted && vm.settings.value.checking }
                compose.onNode(text("Checking for updates…"), useUnmergedTree = true).assertIsDisplayed()
                compose.onNode(text("Tap to check for updates"), useUnmergedTree = true).assertDoesNotExist()
                gate.release.complete(Unit)
                compose.waitUntil(10_000) { !vm.settings.value.checking }
                compose.onNode(text("Tap to check for updates"), useUnmergedTree = true).assertIsDisplayed()
                assertEquals(1, QaSettingsUpdateHint.auto.get())
                assertEquals(1, QaSettingsUpdateHint.manual.get())
                scenario.onActivity { I18n.set(Lang.ZH) }
                compose.waitUntil(10_000) {
                    compose.onAllNodes(text("点按检查更新"), useUnmergedTree = true).fetchSemanticsNodes().size == 1
                }
                row.performScrollTo().assertIsDisplayed()
                compose.onNode(text("点按检查更新"), useUnmergedTree = true).assertIsDisplayed()
                compose.onNode(text(visibleVersion), useUnmergedTree = true).assertIsDisplayed()
                assertNull(vm.settings.value.newVersion)
                assertEquals(DownloadUiState.Idle, vm.download.value)
                assertEquals(categories, runBlocking { db.categoryDao().listAll() })
                evidence("SETTINGS_MANUAL_UPDATE_HINT_ENABLED_AND_PROGRESS")
            }
        } finally {
            gate.release.complete(Unit)
            QaSettingsUpdateHint.gate = null
            inst.runOnMainSync { I18n.set(orig) }
        }
        checkStockEmpty()
        assertEquals(versionBefore, version())
        assertTrue(updateCache.listFiles().orEmpty().isEmpty())
        evidence("SETTINGS_MANUAL_UPDATE_HINT_NO_DOWNLOAD_OR_DATA_WRITE")
    }
}
