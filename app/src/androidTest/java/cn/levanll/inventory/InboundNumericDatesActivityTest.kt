package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InboundNumericDatesActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun numericDatesKeepLocalCivilDayInBothAppLanguages() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            ctx.packageName == "cn.levanll.inventory" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(ctx)
        fun itemCount() = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(0, itemCount())

        val originalAppLang = I18n.lang
        val originalLocale = Locale.getDefault()
        val originalFormat = Locale.getDefault(Locale.Category.FORMAT)
        val originalDisplay = Locale.getDefault(Locale.Category.DISPLAY)
        val originalZone = TimeZone.getDefault()
        val arabic = Locale.forLanguageTag("ar-EG-u-nu-arab")
        val taipei = TimeZone.getTimeZone("Asia/Taipei")
        val prod = GregorianCalendar(taipei, Locale.ROOT).apply {
            clear()
            set(2026, Calendar.APRIL, 1)
        }.timeInMillis
        val expiry = GregorianCalendar(taipei, Locale.ROOT).apply {
            clear()
            set(2026, Calendar.APRIL, 8)
        }.timeInMillis
        val id = runBlocking {
            assertTrue(db.recordDao().listAllForExport().isEmpty())
            val now = System.currentTimeMillis()
            val id = db.itemDao().insert(ItemEntity(
                name = "QA Date Seed", spec = "250 g", quantity = 1.0,
                createdAt = now, updatedAt = now, expiryEnabled = true,
                productionDate = prod, shelfLifeDays = 7
            ))
            db.recordDao().insert(StockRecordEntity(
                itemId = id, type = "IN", delta = 1.0, beforeQty = 0.0, afterQty = 1.0, createdAt = now,
            ))
            id
        }
        val before = runBlocking { db.itemDao().getById(id) to db.recordDao().listAllForExport() }
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun text(v: String) = hasText(v, substring = false)
        fun click(v: String) = text(v) and hasClickAction()
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        val dialog = isDialog()
        val recent = click("QA Date Seed (250 g)")
        val production = hasTestTag("inbound.production-date.value")
        fun assertRealDeviceDefault() {
            assertEquals(arabic, Locale.getDefault())
            assertEquals(taipei.id, TimeZone.getDefault().id)
            for (value in listOf(prod, expiry)) {
                val old = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(value))
                assertTrue(old.any { it in '\u0660'..'\u0669' })
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                scene.onActivity { I18n.set(Lang.EN) }
                waitFor(text("Allow update checks?") and hasAnyAncestor(dialog))
                compose.onNode(click("Don't allow") and hasAnyAncestor(dialog)).performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodes(text("Allow update checks?") and hasAnyAncestor(dialog))
                        .fetchSemanticsNodes().isEmpty()
                }
                // The fixed April sample is already expired; dismiss this separate read-only startup reminder.
                assertTrue(System.currentTimeMillis() > expiry)
                waitFor(text("1 items expired") and hasAnyAncestor(dialog))
                compose.onNode(text("QA Date Seed") and hasAnyAncestor(dialog)).assertIsDisplayed()
                compose.onNode(click("Got it") and hasAnyAncestor(dialog)).performClick()
                compose.waitUntil(10_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
                for ((lang, prefix, back, marker) in listOf(
                    Quad(Lang.EN, "Expires 2026-04-08", "Back", "INBOUND_NUMERIC_DATE_EN_LOCAL_DAY"),
                    Quad(Lang.ZH, "预计 2026-04-08 到期", "返回", "INBOUND_NUMERIC_DATE_ZH_LOCAL_DAY")
                )) {
                    scene.onActivity {
                        I18n.set(lang)
                        // Activity start applies the emulator resources' locale. Set the fixture defaults after launch.
                        TimeZone.setDefault(taipei)
                        Locale.setDefault(arabic)
                        assertRealDeviceDefault()
                    }
                    waitFor(recent)
                    compose.onNode(recent).assertIsDisplayed().performClick()
                    // The clickable row merges descendants, including a value with its own tag.
                    compose.waitUntil(15_000) {
                        compose.onAllNodes(production, useUnmergedTree = true).fetchSemanticsNodes().size == 1
                    }
                    compose.onNodeWithTag("inbound.production-date").performScrollTo()
                    compose.onNode(production, useUnmergedTree = true)
                        .assertIsDisplayed().assertTextEquals("2026-04-01")
                    val preview = SemanticsMatcher("exact numeric date prefix") { node ->
                        node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)
                            ?.any { it.text.startsWith(prefix) } == true
                    }
                    waitFor(preview)
                    compose.onNode(preview).performScrollTo().assertIsDisplayed()
                    scene.onActivity { assertRealDeviceDefault() }
                    val goBack = hasContentDescription(back, substring = false) and hasClickAction()
                    compose.onNode(goBack).assertIsDisplayed().performClick()
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(production, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
                    }
                    evidence(marker)
                }
            }
        } finally {
            inst.runOnMainSync { I18n.set(originalAppLang) }
            Locale.setDefault(originalLocale)
            Locale.setDefault(Locale.Category.FORMAT, originalFormat)
            Locale.setDefault(Locale.Category.DISPLAY, originalDisplay)
            TimeZone.setDefault(originalZone)
        }
        assertEquals(1, itemCount())
        assertEquals(before, runBlocking { db.itemDao().getById(id) to db.recordDao().listAllForExport() })
        assertEquals(prod, before.first?.productionDate)
        evidence("INBOUND_NUMERIC_DATE_NO_INVENTORY_WRITE")
    }
    private data class Quad(val lang: Lang, val prefix: String, val back: String, val marker: String)
}
