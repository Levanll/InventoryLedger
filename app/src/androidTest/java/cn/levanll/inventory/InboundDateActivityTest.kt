package cn.levanll.inventory

import android.os.Build
import android.content.pm.ApplicationInfo
import android.text.format.DateFormat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.ViewModelProvider
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.DownloadUiState
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone

class InboundDateActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    // On a fresh, disposable API 34 emulator only, with en-US device locale:
    // gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.disposableEmulator=true
    @Test
    fun productionDateSurvivesSelectionReopeningAndCancel() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.VERSION.SDK_INT == 34 &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            !context.getDatabasePath("inventory.db").exists()) {
            "Run only on a fresh disposable API 34 Google Android emulator"
        }

        val zone = ZoneId.of("America/Los_Angeles")
        val previous = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone.id))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var vm: MainViewModel
                scenario.onActivity {
                    check(it.resources.configuration.locales[0].toLanguageTag() == "en-US") {
                        "Use en-US device locale for stable calendar-day labels"
                    }
                    vm = ViewModelProvider(it)[MainViewModel::class.java]
                }
                compose.waitUntil(15_000) {
                    vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable &&
                        vm.settings.value.updateCheckEnabled == false
                }
                compose.onAllNodes(hasText("Don't allow") or hasText("不允许")).assertCountEquals(0)
                // Even direct stale UI callbacks must not enable, check, download or
                // open installer permission while the Next channel is unconfigured.
                scenario.onActivity {
                    vm.setUpdateCheckEnabled(true)
                    vm.checkForUpdateManually()
                    vm.startUpdateDownload()
                    vm.retryInstallAfterPermission()
                    check(!vm.settings.value.updateChannelAvailable &&
                        vm.settings.value.updateCheckEnabled == false &&
                        !vm.settings.value.checking && vm.settings.value.newVersion == null &&
                        vm.settings.value.lastCheckMessage != null &&
                        vm.download.value == DownloadUiState.Idle)
                }
                compose.waitUntil(15_000) {
                    compose.onAllNodes(hasContentDescription("Add Stock") or hasContentDescription("入库"))
                        .fetchSemanticsNodes().size == 1
                }

                compose.onNode(hasContentDescription("Add Stock") or hasContentDescription("入库"))
                    .performClick()
                val switch = compose.onNodeWithTag("inbound.expiry.switch")
                switch.performScrollTo().assertIsOff().performClick()

                val yearMonth = LocalDate.now(zone).withDayOfMonth(1)
                val expected = yearMonth.withDayOfMonth(8).toString()
                val dateRow = compose.onNodeWithTag("inbound.production-date")
                val dateValue = compose.onNodeWithTag("inbound.production-date.value", useUnmergedTree = true)
                val pickerDay = hasAnyAncestor(hasTestTag("inbound.material-date-picker"))
                // Material3 exposes the actionable day's full date, not the numeral it draws.
                val dayFormatter = DateTimeFormatter.ofPattern(
                    DateFormat.getBestDateTimePattern(Locale.US, "yMMMMEEEEd"), Locale.US
                )
                fun calendarDay(day: Int): SemanticsMatcher {
                    val fullDate = yearMonth.withDayOfMonth(day).format(dayFormatter)
                    return pickerDay and hasClickAction() and
                        (hasText(fullDate) or hasText("Today, $fullDate"))
                }
                val eighth = calendarDay(8)
                val ninth = calendarDay(9)
                val ok = hasText("OK") or hasText("确定")
                val cancel = hasText("Cancel") or hasText("取消")

                dateRow.performScrollTo().performClick()
                compose.onNode(eighth).assertIsDisplayed().performClick()
                compose.onNode(ok).performClick()
                dateValue.assertTextEquals(expected)

                dateRow.performClick()
                compose.onNode(eighth and isSelected()).assertExists()
                compose.onNode(ninth).assertIsDisplayed().performClick()
                compose.onNode(ninth and isSelected()).assertExists()
                compose.onNode(cancel).performClick()
                dateValue.assertTextEquals(expected)
                dateRow.performClick()
                compose.onNode(eighth and isSelected()).assertExists()
                compose.onNode(cancel).performClick()
            }
        } finally {
            TimeZone.setDefault(previous)
        }
    }
}
