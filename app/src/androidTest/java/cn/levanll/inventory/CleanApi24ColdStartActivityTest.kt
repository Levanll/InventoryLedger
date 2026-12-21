package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CleanApi24ColdStartActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun opensAndDiscardsAnUnsavedDraftOnAndroid24() {
        val i = InstrumentationRegistry.getInstrumentation()
        val ctx = i.targetContext
        val args = InstrumentationRegistry.getArguments()
        val phase = requireNotNull(args.getString("phase"))
        check(phase in listOf("first", "cold") && args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 24 && Build.FINGERPRINT.contains("sdk") &&
            Build.HARDWARE in listOf("ranchu", "goldfish") && ctx.packageName == "cn.levanll.inventory" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = AppDatabase.get(ctx)
        fun snapshot() = runBlocking(Dispatchers.IO) {
            listOf("item", "stock_record").associateWith { table ->
                db.openHelper.readableDatabase.query("SELECT * FROM $table ORDER BY id").use { c ->
                    buildList {
                        while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) })
                    }
                }
            }
        }
        val before = snapshot()
        check(before.values.all { it.isEmpty() })
        val fab = hasContentDescription("入库") and hasClickAction()
        val blankName = hasSetTextAction() and hasText("例如：牛奶")
        fun waitFor(m: SemanticsMatcher) = compose.waitUntil(15_000) {
            compose.onAllNodes(m).fetchSemanticsNodes().size == 1
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor(fab)
            compose.onNode(fab).assertIsDisplayed().performClick()
            waitFor(blankName)
            val name = compose.onNode(blankName)
            assertEquals("", name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            if (phase == "first") {
                name.performTextReplacement("QA API24 Unsaved")
                val editedName = hasSetTextAction() and hasText("QA API24 Unsaved", substring = false)
                assertEquals("QA API24 Unsaved",
                    compose.onNode(editedName).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            }
            compose.onNode(hasContentDescription("返回") and hasClickAction()).assertIsDisplayed().performClick()
            waitFor(fab)
            compose.onNode(fab).assertIsDisplayed()
        }
        assertEquals(before, snapshot())
        Log.i("InvApi24Qa", "API24_FIXTURE_PASS phase=$phase pid=${Process.myPid()}")
    }
}
