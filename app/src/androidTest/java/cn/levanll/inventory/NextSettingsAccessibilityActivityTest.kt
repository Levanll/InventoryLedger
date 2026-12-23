package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.DownloadUiState
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

/** Actual Next settings UI through MainActivity; only a fresh disposable debug app. */
class NextSettingsAccessibilityActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun role(value: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, value)

    @Test
    fun unavailableUpdateControlsAndSettingsEntryAreBilingualAndReadOnly() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            !context.getDatabasePath("inventory.db").exists()) {
            "Use only the approved fresh disposable Next debug Android 14 emulator"
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(15_000) {
                vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable &&
                    vm.settings.value.updateCheckEnabled == false && I18n.lang == Lang.ZH
            }
            val db = AppDatabase.get(context)
            fun counts(): Pair<Long, Long> = runBlocking {
                db.withTransaction {
                    fun count(sql: String): Long = db.query(SimpleSQLiteQuery(sql)).use { cursor ->
                        check(cursor.moveToFirst())
                        val value = cursor.getLong(0)
                        check(!cursor.moveToNext())
                        value
                    }
                    count("SELECT COUNT(*) FROM item") to count("SELECT COUNT(*) FROM stock_record")
                }
            }
            check(counts() == (0L to 0L))

            val stats = hasText("统计") and role(Role.Tab)
            compose.onAllNodes(stats).assertCountEquals(1)
            compose.onNode(stats).performClick().assertIsSelected()
            val settingsEntry = hasContentDescription("设置") and role(Role.Button)
            compose.waitUntil(10_000) { compose.onAllNodes(settingsEntry).fetchSemanticsNodes().size == 1 }
            compose.onNode(settingsEntry).assertHasClickAction().performClick()

            fun assertPage(english: Boolean) {
                val label = if (english) "Check for updates" else "检查更新"
                val state = if (english) "Update channel unavailable" else "更新渠道未配置"
                val body = if (english)
                    "The Next update channel is not configured yet; no update requests are sent."
                else "Next 更新渠道尚未配置；不会发送更新请求。"
                val versionLabel = if (english) "Next version" else "Next 版本"
                val noMigration = if (english)
                    "It does not overwrite the old edition, read its data, or migrate it."
                else "旧版不会被覆盖，Next 不会读取或迁移旧版数据。"
                val noBackup = if (english) "Backup, export and restore are not supported currently."
                else "当前不支持备份、导出或恢复。"
                compose.onNodeWithTag("settings.update.switch")
                    .performScrollTo().assertIsDisplayed().assertIsOff().assertIsNotEnabled()
                    .assertContentDescriptionEquals(label).assert(role(Role.Switch))
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state))
                compose.onNodeWithText(body).performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("settings.version")
                    .performScrollTo().assertIsDisplayed()
                    .assert(hasText(versionLabel) and hasText("v1.4.0"))
                    .assert(!hasClickAction())
                compose.onAllNodes(hasText("点按检查更新") or hasText("Tap to check for updates"))
                    .assertCountEquals(0)
                compose.onNodeWithText(noMigration, substring = true)
                    .performScrollTo().assertIsDisplayed().assert(hasText(noBackup, substring = true))
            }

            fun directUnavailableCheck(english: Boolean) {
                scenario.onActivity {
                    vm.setUpdateCheckEnabled(true)
                    vm.checkForUpdateManually()
                    vm.startUpdateDownload()
                    vm.retryInstallAfterPermission()
                    check(!vm.settings.value.updateChannelAvailable &&
                        vm.settings.value.updateCheckEnabled == false &&
                        !vm.settings.value.checking && vm.settings.value.newVersion == null &&
                        vm.download.value == DownloadUiState.Idle)
                }
                val message = if (english) "The Next update channel is not configured yet."
                else "Next 更新渠道尚未配置。"
                compose.onNodeWithText(message).performScrollTo().assertIsDisplayed()
            }

            assertPage(english = false)
            directUnavailableCheck(english = false)
            compose.onNodeWithText("中文").performScrollTo().performClick()
            compose.waitUntil(10_000) { I18n.lang == Lang.EN }
            assertPage(english = true)
            directUnavailableCheck(english = true)
            compose.onNodeWithContentDescription("Back").performClick()
            val enEntry = hasContentDescription("Settings") and role(Role.Button)
            compose.waitUntil(10_000) { compose.onAllNodes(enEntry).fetchSemanticsNodes().size == 1 }
            compose.onNode(enEntry).assertHasClickAction().performClick()
            compose.onNodeWithText("English").performScrollTo().performClick()
            compose.waitUntil(10_000) { I18n.lang == Lang.ZH }
            assertPage(english = false)
            directUnavailableCheck(english = false)
            compose.onNodeWithContentDescription("返回").performClick()
            compose.onNode(settingsEntry).assertHasClickAction()
            check(counts() == (0L to 0L))
        }
    }
}
