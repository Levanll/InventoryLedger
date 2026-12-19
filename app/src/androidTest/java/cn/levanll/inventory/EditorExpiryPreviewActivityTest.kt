package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class EditorExpiryPreviewActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun sameDayExpiryShowsRecentlyExpiredWithoutSaving() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }
        val originalZone = TimeZone.getDefault()
        val now = System.currentTimeMillis()
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = now }
        val zone = if (utc.get(Calendar.HOUR_OF_DAY) in 6..17) "UTC" else "GMT+12:00"
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        try {
            val day = 86_400_000L
            val expiry = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            check(now - expiry in (6 * 3_600_000L) until (18 * 3_600_000L))
            val db = AppDatabase.get(context)
            val itemName = "QA preview milk"
            val spec = "QA expiry lot"
            val (item, records) = runBlocking {
                check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
                val id = InventoryService(db).inbound(InboundInput(
                    name = itemName, spec = spec, unit = "件", qty = 1.0, categoryId = null,
                    expiryEnabled = true, productionDate = expiry - 7 * day, shelfLifeDays = 7,
                )).itemId
                requireNotNull(db.itemDao().getById(id)) to db.recordDao().listAllForExport()
            }
            assertEquals(1, records.size)
            val date = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(expiry))
            val dismiss = hasText("Got it") or hasText("知道了")
            val decline = hasText("Don't allow") or hasText("不允许")
            val row = hasClickAction() and hasText(itemName, substring = false) and hasText(spec, substring = false)
            val list = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
                androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange
            )
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { I18n.set(Lang.EN) }
                compose.waitUntil(15_000) {
                    compose.onAllNodes(dismiss).fetchSemanticsNodes().size == 1 ||
                        compose.onAllNodes(decline).fetchSemanticsNodes().size == 1
                }
                if (compose.onAllNodes(decline).fetchSemanticsNodes().size == 1) {
                    compose.onNode(decline).performClick()
                }
                compose.waitUntil(15_000) { compose.onAllNodes(dismiss).fetchSemanticsNodes().size == 1 }
                compose.onNode(dismiss).performClick()
                compose.waitUntil(15_000) { compose.onAllNodes(list).fetchSemanticsNodes().size == 1 }
                compose.onNode(list).performScrollToNode(row)
                compose.onNode(row).assertIsDisplayed().performClick()
                compose.onNodeWithTag("inbound.expiry.switch").assertIsOn()
                compose.onNodeWithText("Expires $date (expired less than 1 day)")
                    .performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("0 days left", substring = true).assertDoesNotExist()
            }
            runBlocking {
                assertEquals(item, db.itemDao().getById(item.id))
                assertEquals(records, db.recordDao().listAllForExport())
            }
        } finally {
            TimeZone.setDefault(originalZone)
        }
    }
}
