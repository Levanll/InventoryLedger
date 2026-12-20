package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RecentInventoryRowActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun scrollsLongRecentNamesInOrderAndOpensLatestWithoutSaving() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val names = listOf(
            "QA Latest very long inventory product name one",
            "QA Middle very long inventory product name two",
            "QA Oldest very long inventory product name three",
        )
        val now = System.currentTimeMillis()
        val seeded = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            val products = names.mapIndexed { idx, name ->
                val used = now - idx * 60_000L
                val id = db.itemDao().insert(ItemEntity(
                    name = name, spec = "QA ${idx + 1}", quantity = 1.0, createdAt = used, updatedAt = used,
                ))
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = RecType.IN, delta = 1.0, beforeQty = 0.0, afterQty = 1.0, createdAt = used,
                ))
                requireNotNull(db.itemDao().getById(id))
            }
            assertEquals(names, db.itemDao().listRecentUsed(now, 3).map { it.name })
            products to db.recordDao().listAllForExport()
        }
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        val recent = hasTestTag("qa-inventory-recent-row")
        val row = compose.onNode(recent)
        val canScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
            SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy)
        fun chip(name: String) = compose.onNode(hasClickAction() and hasText(name, substring = false) and hasAnyAncestor(recent))
        fun x(name: String) = chip(name).fetchSemanticsNode().positionInRoot.x
        fun offset() = row.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value()
        val fieldTag = hasTestTag("qa-inventory-draft-name")
        val target = hasSetTextAction() and (fieldTag or hasAnyAncestor(fieldTag))
        val targetText = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(names[0]))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val dialog = isDialog()
            val consentTitle = hasText("Allow update checks?", substring = false) and hasAnyAncestor(dialog)
            compose.waitUntil(15_000) { compose.onAllNodes(consentTitle).fetchSemanticsNodes().size == 1 }
            compose.onNode(consentTitle).assertIsDisplayed()
            val decline = hasText("Don't allow", substring = false) and hasClickAction() and hasAnyAncestor(dialog)
            compose.onNode(decline).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            scenario.onActivity { activity ->
                val settings = ViewModelProvider(activity)[MainViewModel::class.java].settings.value
                assertEquals(true, settings.consentLoaded)
                assertEquals(false, settings.updateCheckEnabled)
            }
            compose.waitUntil(15_000) { compose.onAllNodes(recent).fetchSemanticsNodes().size == 1 }
            row.assertIsDisplayed().assert(canScroll)
            chip(names[0]).assertIsDisplayed()
            check(x(names[0]) < x(names[1]) && x(names[1]) < x(names[2]))
            check(offset() == 0f)
            row.performSemanticsAction(SemanticsActions.ScrollBy) { it(1600f, 0f) }
            compose.waitUntil(5_000) { offset() > 0f && chip(names[2]).isDisplayed() }
            chip(names[2]).assertIsDisplayed().assertHasClickAction()
            evidence("RECENT_LONG_NAMES_ORDER_AND_SCROLL")
            row.performSemanticsAction(SemanticsActions.ScrollBy) { it(-1600f, 0f) }
            compose.waitUntil(5_000) { offset() == 0f && chip(names[0]).isDisplayed() }
            chip(names[0]).assertIsDisplayed().performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodes(target and targetText, useUnmergedTree = true).fetchSemanticsNodes().size == 1
            }
            compose.onNode(target, useUnmergedTree = true).assert(targetText)
            evidence("RECENT_LATEST_TARGET_WITHOUT_SAVING")
        }
        runBlocking {
            assertEquals(seeded.first.size, db.itemDao().countInStock())
            assertEquals(seeded.first, seeded.first.map { db.itemDao().getById(it.id) })
            assertEquals(seeded.second, db.recordDao().listAllForExport())
        }
        evidence("RECENT_NO_STOCK_OR_RECORD_WRITE")
    }
}
