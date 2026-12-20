package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecentItemSpecActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun disambiguatesTwoRecentSpecificationsAndOpensTheChosenExistingItem() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(context)
        val now = System.currentTimeMillis()
        val name = "QA Tea"
        fun itemCount() = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM item").use {
            check(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(0, itemCount())
        val ids = runBlocking {
            assertEquals(0, db.recordDao().listAllForExport().size)
            listOf("250 g", "500 g").mapIndexed { index, spec ->
                val created = now - (2L - index) * 1000
                val id = db.itemDao().insert(ItemEntity(
                    name = name, spec = spec, quantity = 2.0, createdAt = created, updatedAt = created
                ))
                db.recordDao().insert(StockRecordEntity(
                    itemId = id, type = "IN", delta = 2.0, beforeQty = 0.0, afterQty = 2.0, createdAt = created
                ))
                id
            }.also { seeded ->
                assertEquals(seeded.reversed(), db.itemDao().listRecentUsed(now, 8).map { it.id })
            }
        }
        val originalItems = runBlocking { ids.map { db.itemDao().getById(it) } }
        val originalRecords = runBlocking { db.recordDao().listAllForExport() }
        assertEquals(2, originalRecords.size)
        fun evidence(value: String) = inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        fun clickable(value: String) = hasText(value, substring = false) and hasClickAction()
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(m).fetchSemanticsNodes().size == 1 }
        val first = clickable("QA Tea (250 g)")
        val second = clickable("QA Tea (500 g)")
        val field = hasTestTag("qa_recent_append_spec")

        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            lateinit var vm: MainViewModel
            scene.onActivity {
                I18n.set(Lang.EN)
                vm = ViewModelProvider(it)[MainViewModel::class.java]
            }
            val dialog = isDialog()
            val allowTitle = hasText("Allow update checks?", substring = false) and hasAnyAncestor(dialog)
            waitFor(allowTitle)
            compose.onNode(clickable("Don't allow") and hasAnyAncestor(dialog)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(dialog).fetchSemanticsNodes().isEmpty() }
            waitFor(first)
            waitFor(second)
            compose.onNode(first).assertIsDisplayed()
            compose.onNode(second).assertIsDisplayed()
            evidence("RECENT_SHORTCUTS_SHOW_DISTINCT_SPECS")

            compose.onNode(second).performClick()
            waitFor(field)
            compose.waitUntil(10_000) { vm.inbound.value.existingItemId == ids[1] && vm.inbound.value.spec == "500 g" }
            compose.onNode(field).performScrollTo().assertIsDisplayed().assertIsNotEnabled().assert(
                SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("500 g"))
            )
            assertEquals(ids[1], vm.inbound.value.existingItemId)
            compose.onNode(hasText("Appending to an existing item; renaming asks for confirmation", substring = false))
                .assertExists()
            evidence("RECENT_SHORTCUT_OPENS_EXACT_APPEND_TARGET")

            val goBack = hasContentDescription("Back", substring = false) and hasClickAction()
            compose.onNode(goBack).performClick()
            compose.waitUntil(8_000) { compose.onAllNodes(field).fetchSemanticsNodes().isEmpty() }
            waitFor(second)
        }

        assertEquals(2, itemCount())
        runBlocking {
            assertEquals(originalItems, ids.map { db.itemDao().getById(it) })
            assertEquals(originalRecords, db.recordDao().listAllForExport())
        }
        evidence("RECENT_SHORTCUT_NO_INVENTORY_WRITE")
    }
}
