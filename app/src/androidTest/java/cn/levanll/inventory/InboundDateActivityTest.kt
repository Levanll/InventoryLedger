package cn.levanll.inventory

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

class InboundDateActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    // On a fresh, disposable API 34 emulator only, with en-US device locale:
    // gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.disposableEmulator=true
    @Test
    fun productionDateSurvivesSelectionReopeningAndCancel() {
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.VERSION.SDK_INT == 34) {
            "Run only on a fresh disposable API 34 Google Android emulator"
        }

        val zone = ZoneId.of("America/Los_Angeles")
        val previous = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone.id))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    check(it.resources.configuration.locales[0].toLanguageTag() == "en-US") {
                        "Use en-US device locale for stable calendar-day labels"
                    }
                }
                val decline = hasText("Don't allow") or hasText("不允许")
                compose.waitUntil(15_000) {
                    compose.onAllNodes(decline).fetchSemanticsNodes().size == 1
                }
                compose.onNode(decline).performClick()

                compose.onNode(hasContentDescription("Add Stock") or hasContentDescription("入库"))
                    .performClick()
                val switch = compose.onNodeWithTag("inbound.expiry.switch")
                switch.performScrollTo().assertIsOff().performClick()

                val yearMonth = LocalDate.now(zone).withDayOfMonth(1)
                val expected = yearMonth.withDayOfMonth(8).toString()
                val dateRow = compose.onNodeWithTag("inbound.production-date")
                val dateValue = compose.onNodeWithTag("inbound.production-date.value", useUnmergedTree = true)
                val pickerDay = hasAnyAncestor(hasTestTag("inbound.material-date-picker"))
                val eighth = pickerDay and hasText("8")
                val ninth = pickerDay and hasText("9")
                val ok = hasText("OK") or hasText("确定")
                val cancel = hasText("Cancel") or hasText("取消")

                dateRow.performScrollTo().performClick()
                compose.onNode(eighth).performClick()
                compose.onNode(ok).performClick()
                dateValue.assertTextEquals(expected)

                dateRow.performClick()
                compose.onNode(eighth and isSelected()).assertExists()
                compose.onNode(ninth).performClick()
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
