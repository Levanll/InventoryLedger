package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class UsedUpIdentityActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun sameNameUsedUpLotsShowDistinctSpecificationsAndActions() {
        val args = InstrumentationRegistry.getArguments()
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }
        val db = AppDatabase.get(context)
        val now = System.currentTimeMillis()
        val name = "QA Milk"
        val specs = listOf("Small lot", "Large lot")
        val rows = runBlocking {
            check(db.itemDao().countInStock() == 0 && db.recordDao().listAllForExport().isEmpty())
            val first = specs.map { spec -> db.itemDao().insert(ItemEntity(name = name, spec = spec,
                quantity = 0.0, createdAt = now, updatedAt = now)) }
            val visible = db.itemDao().insert(ItemEntity(name = "QA active control", spec = "Control",
                quantity = 1.0, createdAt = now, updatedAt = now))
            (first + visible).map { requireNotNull(db.itemDao().getById(it)) }
        }
        val deny = hasText("Don't allow") or hasText("不允许")
        val expand = hasClickAction() and hasContentDescription("Expand used-up", substring = false)
        fun evidence(value: String) {
            inst.sendStatus(2, Bundle().apply { putString("inventoryQaEvidence", value) })
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { I18n.set(Lang.EN) }
            val list = hasScrollToIndexAction()
            compose.waitUntil(15_000) {
                compose.onAllNodes(deny).fetchSemanticsNodes().size == 1 ||
                    compose.onAllNodes(list).fetchSemanticsNodes().size == 1
            }
            if (compose.onAllNodes(deny).fetchSemanticsNodes().size == 1) compose.onNode(deny).performClick()
            compose.waitUntil(15_000) { compose.onAllNodes(list).fetchSemanticsNodes().size == 1 }
            val viewport = compose.onNode(list)
            viewport.performScrollToNode(expand)
            compose.onNode(expand).assertIsDisplayed().performClick()
            for (lang in listOf(Lang.EN, Lang.ZH)) {
                scenario.onActivity { I18n.set(lang) }
                for (spec in specs) {
                    viewport.performScrollToNode(hasText(spec, substring = false))
                    compose.onNodeWithText(spec, substring = false).assertIsDisplayed()
                    val suffix = "$name ($spec)"
                    for (label in listOf(I18n.s("恢复库存：$suffix", "Restore stock: $suffix"),
                        I18n.s("删除已用完商品：$suffix", "Delete used-up item: $suffix"))) {
                        val action = hasClickAction() and hasContentDescription(label, substring = false)
                        viewport.performScrollToNode(action)
                        val node = compose.onNode(action).assertIsDisplayed().assertIsEnabled()
                        assertEquals(Role.Button, node.fetchSemanticsNode().config[SemanticsProperties.Role])
                    }
                }
            }
            evidence("USED_UP_SPECS_AND_FOUR_ACTIONS_BOTH_LOCALES")
        }
        runBlocking {
            assertEquals(rows, rows.map { db.itemDao().getById(it.id) })
            assertEquals(1, db.itemDao().countInStock())
            assertEquals(0, db.recordDao().listAllForExport().size)
        }
        evidence("USED_UP_NO_RESTORE_OR_DELETE")
    }
}
