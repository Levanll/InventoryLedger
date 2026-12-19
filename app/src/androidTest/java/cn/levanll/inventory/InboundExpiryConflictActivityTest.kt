package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.text.format.DateFormat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

class InboundExpiryConflictActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    // Run this test alone on a fresh disposable emulator with a freshly installed debug APK.
    // The single seed lot and the saved manual lot are both synthetic; discard the whole AVD.
    @Test
    fun conflictingAppendKeepsFormAndManualSeparateLotDoesNotChangeOriginal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }

        val zone = ZoneId.of("America/Los_Angeles")
        val oldZone = TimeZone.getDefault()
        val month = LocalDate.now(zone).withDayOfMonth(1)
        val originalDate = month.withDayOfMonth(12)
        val newDate = month.withDayOfMonth(8)
        val name = "QA lot " + UUID.randomUUID().toString().take(10)
        val oldSpec = "Original lot"
        val newSpec = "Separate lot"
        val barcode = "9901234567890"
        val originalBarcode = hasText("Barcode $barcode") or hasText("条码 $barcode")
        val inFormScroll = hasAnyAncestor(hasScrollAction() and !hasScrollToIndexAction())
        val inInventoryList = hasAnyAncestor(hasScrollToIndexAction())
        val formDate = compose.onNodeWithTag("inbound.production-date.value", useUnmergedTree = true)
        val openDate = compose.onNodeWithTag("inbound.production-date")
        val expiry = compose.onNodeWithTag("inbound.expiry.switch")
        val save = hasClickAction() and (hasText("Save") or hasText("保存"))
        val addStock = hasContentDescription("Add Stock") or hasContentDescription("入库")
        val decline = hasText("Don't allow") or hasText("不允许")
        val chineseConflict = hasText("不能合并保质期不同的批次")
        val englishConflict = hasText("Expiry details do not match")

        fun waitForOne(matcher: SemanticsMatcher, unmerged: Boolean = false) {
            compose.waitUntil(15_000) {
                compose.onAllNodes(matcher, unmerged).fetchSemanticsNodes().size == 1
            }
        }

        fun stockCard(spec: String) =
            hasClickAction() and inInventoryList and hasText(name) and hasText(spec)

        fun editableValue(value: String) = inFormScroll and hasSetTextAction() and hasText(value)

        fun inputWithPlaceholder(placeholder: SemanticsMatcher) =
            inFormScroll and hasSetTextAction() and (placeholder or hasAnyDescendant(placeholder))

        fun assertAmountThree() {
            val amount = inFormScroll and hasText("3")
            compose.onNode(amount, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }

        fun setAmountThree() {
            val plus = inFormScroll and hasClickAction() and hasText("＋")
            repeat(2) { compose.onNode(plus).performScrollTo().assertIsEnabled().performClick() }
            assertAmountThree()
        }

        fun selectDate(date: LocalDate) {
            val formatter = DateTimeFormatter.ofPattern(
                DateFormat.getBestDateTimePattern(Locale.US, "yMMMMEEEEd"), Locale.US
            )
            val fullDate = date.format(formatter)
            val day = hasAnyAncestor(hasTestTag("inbound.material-date-picker")) and hasClickAction() and
                (hasText(fullDate) or hasText("Today, $fullDate"))
            openDate.performScrollTo().performClick()
            compose.onNode(day).assertIsDisplayed().performClick()
            compose.onNode(hasText("OK") or hasText("确定")).performClick()
            formDate.assertTextEquals(date.toString())
        }

        TimeZone.setDefault(TimeZone.getTimeZone(zone.id))
        try {
            val db = AppDatabase.get(context)
            val id = runBlocking {
                check(db.itemDao().countInStock() == 0 && db.itemDao().findByBarcode(barcode) == null) {
                    "Expected a freshly installed disposable app with no stock"
                }
                InventoryService(db).inbound(
                    InboundInput(
                        name = name, spec = oldSpec, unit = "件", qty = 7.0, barcode = barcode,
                        categoryId = null,
                        expiryEnabled = true,
                        productionDate = originalDate.atStartOfDay(zone).toInstant().toEpochMilli(),
                        shelfLifeDays = 90
                    )
                ).itemId
            }

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    check(it.resources.configuration.locales[0].toLanguageTag() == "en-US") {
                        "Use en-US device locale for stable calendar-day labels"
                    }
                    I18n.set(Lang.ZH)
                }
                waitForOne(decline)
                compose.onNode(decline).performClick()
                waitForOne(stockCard(oldSpec))
                compose.onNode(stockCard(newSpec)).assertDoesNotExist()
                val (before, recordsBefore) = runBlocking {
                    requireNotNull(db.itemDao().getById(id)) to db.recordDao().listByItem(id, 10)
                }

                compose.onNode(stockCard(oldSpec)).assertIsDisplayed().performClick()
                waitForOne(editableValue(oldSpec), unmerged = true)
                compose.onNode(editableValue(oldSpec), useUnmergedTree = true).assertIsNotEnabled()
                compose.onNode(originalBarcode, useUnmergedTree = true).assertExists()
                expiry.assertIsOn()
                formDate.assertTextEquals(originalDate.toString())
                selectDate(newDate)
                setAmountThree()
                compose.onNode(save).assertIsEnabled().performClick()

                waitForOne(chineseConflict)
                compose.onNode(chineseConflict).assertIsDisplayed()
                compose.onNode(hasText("本次未保存，已有库存未变", substring = true)).assertIsDisplayed()
                // Change only the language of this disposable app; the active conflict stays open.
                scenario.onActivity { I18n.set(Lang.EN) }
                waitForOne(englishConflict)
                compose.onNode(englishConflict).assertIsDisplayed()
                compose.onNode(hasText("Nothing was saved or changed", substring = true)).assertIsDisplayed()
                compose.onNode(hasClickAction() and hasText("Back to this form")).performClick()
                compose.onNode(englishConflict).assertDoesNotExist()
                compose.onNode(editableValue(oldSpec), useUnmergedTree = true).assertExists()
                compose.onNode(originalBarcode, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                assertAmountThree()
                openDate.performScrollTo()
                expiry.assertIsOn()
                formDate.assertTextEquals(newDate.toString())
                runBlocking {
                    assertEquals(before, db.itemDao().getById(id))
                    assertEquals(recordsBefore, db.recordDao().listByItem(id, 10))
                    assertNull(db.itemDao().findByNameSpec(name, newSpec))
                }

                compose.onNode(hasContentDescription("Back") or hasContentDescription("返回")).performClick()
                formDate.assertDoesNotExist()
                waitForOne(stockCard(oldSpec))
                compose.onNode(addStock).performClick()
                expiry.performScrollTo().assertIsOff().performClick()
                selectDate(newDate)
                setAmountThree()
                val nameField = inputWithPlaceholder(hasText("e.g. Milk") or hasText("例如：牛奶"))
                val specField = inputWithPlaceholder(hasText("e.g. Whole 250ml") or hasText("例如：全脂 250ml"))
                waitForOne(nameField, unmerged = true)
                compose.onNode(nameField, useUnmergedTree = true).performScrollTo().performTextInput(name)
                waitForOne(specField, unmerged = true)
                compose.onNode(specField, useUnmergedTree = true).performScrollTo().performTextInput(newSpec)
                compose.onNode(editableValue(name), useUnmergedTree = true).assertExists()
                compose.onNode(editableValue(newSpec), useUnmergedTree = true).assertExists()
                compose.onNode(originalBarcode, useUnmergedTree = true).assertDoesNotExist()
                formDate.assertTextEquals(newDate.toString())
                compose.onNode(save).assertIsEnabled().performClick()

                waitForOne(stockCard(newSpec))
                formDate.assertDoesNotExist()
                compose.onNode(stockCard(newSpec)).assertIsDisplayed()
                compose.onNode(stockCard(oldSpec)).assertExists()
                runBlocking {
                    assertEquals(before, db.itemDao().getById(id))
                    assertEquals(recordsBefore, db.recordDao().listByItem(id, 10))
                    assertEquals(id, db.itemDao().findByBarcode(barcode)?.id)
                    val newLot = requireNotNull(db.itemDao().findByNameSpec(name, newSpec))
                    assertNotEquals(id, newLot.id)
                    assertEquals(3.0, newLot.quantity, 0.0)
                    assertTrue(newLot.expiryEnabled)
                    assertEquals(newDate.atStartOfDay(zone).toInstant().toEpochMilli(), newLot.productionDate)
                    assertNull(newLot.barcode)
                    val newRecord = db.recordDao().listByItem(newLot.id, 10).single()
                    assertEquals(3.0, newRecord.afterQty, 0.0)
                }
            }
        } finally {
            TimeZone.setDefault(oldZone)
        }
    }
}
