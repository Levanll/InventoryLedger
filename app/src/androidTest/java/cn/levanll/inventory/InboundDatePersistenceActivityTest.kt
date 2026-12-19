package cn.levanll.inventory

import android.os.Build
import android.text.format.DateFormat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

class InboundDatePersistenceActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    // Run only this test on its own freshly installed app in a disposable API 34 emulator.
    // This inserts one synthetic item through the UI; the disposable AVD is the cleanup boundary.
    @Test
    fun confirmedProductionDateAndSyntheticStockPersistAfterActivityRelaunch() {
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.VERSION.SDK_INT == 34) {
            "Run only on a fresh disposable API 34 Google Android emulator"
        }

        val zone = ZoneId.of("America/Los_Angeles")
        val previous = TimeZone.getDefault()
        val itemName = "QA date " + UUID.randomUUID().toString().take(12)
        val itemInStockList = hasClickAction() and hasText(itemName)
        val namePlaceholder = hasText("e.g. Milk") or hasText("例如：牛奶")
        val nameInput = hasSetTextAction() and (namePlaceholder or hasAnyDescendant(namePlaceholder))
        val populatedName = hasSetTextAction() and hasText(itemName)
        val dateValue = compose.onNodeWithTag("inbound.production-date.value", useUnmergedTree = true)
        val expirySwitch = compose.onNodeWithTag("inbound.expiry.switch")
        val openDate = compose.onNodeWithTag("inbound.production-date")
        val noUpdate = hasText("Don't allow") or hasText("不允许")

        fun waitForOne(matcher: SemanticsMatcher, useUnmergedTree: Boolean = false) {
            compose.waitUntil(15_000) {
                compose.onAllNodes(matcher, useUnmergedTree).fetchSemanticsNodes().size == 1
            }
        }

        TimeZone.setDefault(TimeZone.getTimeZone(zone.id))
        try {
            val expected = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    check(it.resources.configuration.locales[0].toLanguageTag() == "en-US") {
                        "Use en-US device locale for stable calendar-day labels"
                    }
                }
                waitForOne(noUpdate)
                compose.onNode(noUpdate).performClick()
                compose.onNode(itemInStockList).assertDoesNotExist()

                compose.onNode(hasContentDescription("Add Stock") or hasContentDescription("入库"))
                    .performClick()
                expirySwitch.performScrollTo().assertIsOff().performClick()
                val chosen = LocalDate.now(zone).withDayOfMonth(8)
                val dayFormatter = DateTimeFormatter.ofPattern(
                    DateFormat.getBestDateTimePattern(Locale.US, "yMMMMEEEEd"), Locale.US
                )
                val formattedDay = chosen.format(dayFormatter)
                val day = hasAnyAncestor(hasTestTag("inbound.material-date-picker")) and hasClickAction() and
                    (hasText(formattedDay) or hasText("Today, $formattedDay"))
                openDate.performScrollTo().performClick()
                compose.onNode(day).assertIsDisplayed().performClick()
                compose.onNode(hasText("OK") or hasText("确定")).performClick()
                dateValue.assertTextEquals(chosen.toString())

                waitForOne(nameInput, useUnmergedTree = true)
                compose.onNode(nameInput, useUnmergedTree = true)
                    .performScrollTo()
                    .performTextInput(itemName)
                compose.onNode(populatedName, useUnmergedTree = true).assertExists()
                compose.onNode(hasClickAction() and (hasText("Save") or hasText("保存")))
                    .assertIsEnabled()
                    .performClick()

                waitForOne(itemInStockList)
                compose.onNode(itemInStockList).assertIsDisplayed()
                dateValue.assertDoesNotExist()
                chosen
            }

            // Closing and launching anew destroys the old Activity and creates a new ViewModel.
            // Reopening by the persisted row loads the record via the app's normal inventory flow.
            ActivityScenario.launch(MainActivity::class.java).use {
                waitForOne(itemInStockList)
                compose.onNode(itemInStockList).assertIsDisplayed().performClick()
                waitForOne(populatedName, useUnmergedTree = true)
                expirySwitch.performScrollTo().assertIsOn()
                dateValue.assertTextEquals(expected.toString())
            }
        } finally {
            TimeZone.setDefault(previous)
        }
    }
}
