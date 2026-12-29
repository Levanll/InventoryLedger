package cn.levanll.inventory

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Exact original debug synthetic preview/cancel route only; does not open a chooser or send. */
class RestockSharePreviewActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun syntheticNativeChooserIntentShapeOnlyNoLaunch() {
        val text="QA synthetic local preview"
        val outer=createRestockShareChooser(text,Lang.EN)
        assertEquals(Intent.ACTION_CHOOSER,outer.action)
        @Suppress("DEPRECATION")
        val send=outer.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND,send.action)
        assertEquals("text/plain",send.type)
        assertEquals(setOf(Intent.EXTRA_TEXT),send.extras!!.keySet())
        assertEquals(text,send.getStringExtra(Intent.EXTRA_TEXT))
        assertNull(send.component);assertNull(send.`package`)
        assertNull(send.data);assertNull(send.clipData);assertEquals(0,send.flags)
        assertFalse(outer.hasExtra(Intent.EXTRA_INITIAL_INTENTS))
        assertNull(outer.clipData)
    }

    @Test fun realPreviewCancelRefreshAndCloseDoNotChangeSyntheticInventory() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val context=inst.targetContext
        val args=InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator")=="true" &&
            args.getString("restockSharePreviewOnly")=="true" &&
            Build.VERSION.SDK_INT==34 && Build.HARDWARE=="ranchu" &&
            Build.MODEL=="sdk_gphone64_x86_64" &&
            Build.FINGERPRINT=="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName=="cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0 &&
            !context.getDatabasePath("inventory.db").exists()) {
            "Only the approved fresh disposable original debug emulator"
        }
        val db=AppDatabase.get(context)
        val name="QA synthetic restock review"
        val id=runBlocking(Dispatchers.IO) {
            InventoryService(db).inbound(InboundInput(name=name,spec="fixture",unit="件",
                qty=1.0,categoryId=null)).itemId
        }
        // Fixed synthetic fixture in the just-created owned QA DB only.
        runBlocking(Dispatchers.IO) {
            db.openHelper.writableDatabase.execSQL("UPDATE item SET low_threshold=2 WHERE id=?", arrayOf(id))
        }
        val at=System.currentTimeMillis()
        fun snapshot()=runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-restock-preview",at) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm:MainViewModel
            scenario.onActivity { vm=ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(15_000) {
                vm.inventory.value.allowsRestockAfterExpiry && vm.inventory.value.ownsVisibleRows &&
                    !vm.inventory.value.loading && vm.inventory.value.items.any{it.id==id} &&
                    I18n.lang==Lang.ZH
            }
            val before=snapshot()
            fun tag(value:String)=compose.onNodeWithTag(value)
            fun waitTag(value:String) {
                compose.waitUntil(15_000){compose.onAllNodesWithTag(value).fetchSemanticsNodes().size==1}
            }
            fun lazyTag(value:String):SemanticsNodeInteraction {
                // Lazy children may not exist until the parent scrolls to them.
                tag("restock.list").performScrollToNode(hasTestTag(value))
                return tag(value).assertExists()
            }
            fun waitTerminal() {
                // Refresh footer is outside LazyColumn and exists only for a terminal.
                waitTag("restock.refresh")
                tag("restock.list").performScrollToIndex(0)
                lazyTag("restock.ready").assertExists()
            }
            tag("restock.open").assertIsDisplayed().performClick()
            waitTerminal()
            lazyTag("restock.share.prepare").performClick()
            lazyTag("restock.share.disclosure").assertTextContains("不会发送",substring=true)
            lazyTag("restock.share.payload")
                .assertTextContains(name,substring=true)
                .assertTextContains("账面库存：1",substring=true)
                .assertTextContains("差额：1",substring=true)
            lazyTag("restock.share.cancel").performClick()
            lazyTag("restock.share.prepare")
            tag("restock.share.payload").assertDoesNotExist()
            assertArrayEquals(before,snapshot())
            lazyTag("restock.share.prepare").performClick()
            lazyTag("restock.share.payload")
            tag("restock.refresh").performClick()
            waitTerminal()
            lazyTag("restock.share.prepare")
            tag("restock.share.payload").assertDoesNotExist()
            tag("restock.close").performClick()
            tag("restock.dialog").assertDoesNotExist()
            assertArrayEquals(before,snapshot())
        }
    }
}
