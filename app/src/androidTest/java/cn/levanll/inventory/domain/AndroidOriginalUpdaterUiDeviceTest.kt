package cn.levanll.inventory.domain

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.RemovedSettingsPage
import cn.levanll.inventory.ui.RemovedSettingsRoutes
import cn.levanll.inventory.ui.UpdateSettingsRouteGate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Actual original debug UI, route refusal and official recipient read-only; no install or live updater. */
class AndroidOriginalUpdaterUiDeviceTest {
    @get:Rule val compose=createEmptyComposeRule()
    private fun marker(value:String){
        val b=Bundle();b.putString("original_install_fence",value)
        InstrumentationRegistry.getInstrumentation().sendStatus(2,b)
    }
    private fun fixture():Context {
        val i=InstrumentationRegistry.getInstrumentation();val app=i.targetContext.applicationContext
        assertEquals("synthetic-original-updater-ui",InstrumentationRegistry.getArguments().getString("qaFixture"))
        assertEquals("cn.levanll.inventory",app.packageName)
        assertEquals("cn.levanll.inventory.test",i.context.packageName)
        assertEquals(Process.myUid(),app.applicationInfo.uid)
        assertTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
        assertEquals(24,app.applicationInfo.minSdkVersion);assertEquals(34,app.applicationInfo.targetSdkVersion)
        val info=app.packageManager.getPackageInfo(app.packageName,0)
        assertEquals("1.4.4",info.versionName);assertEquals(10L,info.longVersionCode)
        assertEquals(34,Build.VERSION.SDK_INT);assertEquals("ranchu",Build.HARDWARE)
        assertEquals("sdk_gphone64_x86_64",Build.MODEL)
        assertEquals("google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys",Build.FINGERPRINT)
        assertTrue(app.databaseList().isEmpty())
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
        marker("IDENTITY_NO_DB_NO_SESSION")
        return app
    }

    @Suppress("DEPRECATION")
    @Test fun actualOfficialAppPermissionRecipientReadOnlyNeverLaunched(){
        val app=fixture();val pm=app.packageManager
        val before=pm.canRequestPackageInstalls()
        val prefs=app.getSharedPreferences(OriginalUpdateCheckPolicy.PREF,Context.MODE_PRIVATE)
        assertTrue(prefs.all.isEmpty())
        val action=Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
        val flags=PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER
        fun read(intent:Intent,packageData:Boolean):Pair<android.content.ComponentName,Int>{
            val found=pm.queryIntentActivities(intent,flags);assertEquals(1,found.size)
            val info=found.single().activityInfo
            assertTrue(AndroidOriginalPermissionSettings.acceptsFilter(found.single().filter,intent.action!!,packageData))
            val a=info.applicationInfo
            assertTrue(info.exported&&info.enabled&&a.enabled)
            assertTrue(a.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0)
            assertNotEquals(Process.myUid(),a.uid);assertEquals(Process.myUserHandle(),UserHandle.getUserHandleForUid(a.uid))
            if(info.permission!=null)assertEquals(PackageManager.PERMISSION_GRANTED,pm.checkPermission(info.permission,app.packageName))
            val component=android.content.ComponentName(info.packageName,info.name)
            val fresh=pm.getActivityInfo(component,0);val actual=pm.getApplicationInfo(component.packageName,0)
            assertEquals(info.name,fresh.name);assertEquals(a.uid,fresh.applicationInfo.uid);assertEquals(a.uid,actual.uid)
            return component to a.uid
        }
        val exact=read(Intent(action,Uri.fromParts("package",app.packageName,null)),true)
        marker("ACTUAL_EXACT_PACKAGE_SETTINGS_MATCH")
        val ordinary=read(Intent(Settings.ACTION_SETTINGS),false)
        assertEquals(exact.first.packageName,ordinary.first.packageName);assertEquals(exact.second,ordinary.second)
        marker("ACTUAL_ORDINARY_SETTINGS_SAME_SYSTEM_UID")
        val actual=AndroidOriginalPermissionSettings.resolve(app)?:error("Official recipient unavailable")
        assertEquals(exact.first,actual.component);assertEquals(exact.second,actual.uid)
        marker("ACTUAL_PRODUCT_RECIPIENT_EXACT_NO_LAUNCH")
        assertEquals(before,pm.canRequestPackageInstalls());assertTrue(prefs.all.isEmpty())
        assertTrue(app.databaseList().isEmpty());assertTrue(pm.packageInstaller.mySessions.isEmpty())
        marker("TERMINAL_PERMISSION_PREFS_DB_SESSION_UNCHANGED")
    }

    private fun role(value:Role)=SemanticsMatcher.expectValue(SemanticsProperties.Role,value)

    @Test fun actualSettingsRouteAndUpdaterUnavailableBilingualReadOnly(){
        val app=fixture()
        // Synthetic typed historical true consent, timestamp and unrelated key.
        // Debug identity must not issue any updater request or normalize them.
        val prefs=app.getSharedPreferences(OriginalUpdateCheckPolicy.PREF,Context.MODE_PRIVATE)
        assertTrue(prefs.all.isEmpty())
        assertTrue(prefs.edit().putBoolean(OriginalUpdateCheckPolicy.ENABLED,true)
            .putLong(OriginalUpdateCheckPolicy.LAST_CHECK,100L).putString("qa_unrelated","sentinel").commit())
        val expected=prefs.all.toMap()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm:MainViewModel
            scenario.onActivity{vm=ViewModelProvider(it)[MainViewModel::class.java]}
            compose.waitUntil(15000){vm.originalUpdater.state.value.loaded&&vm.settings.value.consentLoaded&&I18n.lang==Lang.ZH}
            val update=vm.originalUpdater.state.value
            assertEquals(OriginalUpdateCheckPolicy.Consent.ALLOWED,update.consent)
            assertFalse(update.channelReady);assertFalse(update.canEnable);assertFalse(update.canDisable);assertFalse(update.canManual)
            val db=AppDatabase.get(app)
            fun counts():Pair<Long,Long> = runBlocking {db.withTransaction{
                fun count(sql:String):Long=db.query(SimpleSQLiteQuery(sql)).use{c->
                    assertTrue(c.moveToFirst());val n=c.getLong(0);assertFalse(c.moveToNext());n}
                count("SELECT COUNT(*) FROM item") to count("SELECT COUNT(*) FROM stock_record")
            }}
            assertEquals(0L to 0L,counts())
            marker("ACTUAL_DEBUG_UPDATER_REFUSED_TYPED_PREFS_RETAINED")

            // Actual resumed Activity and concrete synthetic root; queued
            // command tests the same final native lease predicate, no launch.
            val queuedDone=CountDownLatch(1);val launches=AtomicInteger()
            scenario.onActivity{activity->
                val parent=Any();val routes=RemovedSettingsRoutes()
                val root=routes.page.value as RemovedSettingsPage.Root
                activity.attachUpdateSettingsParent(parent)
                val lease=activity.attachUpdateSettingsRoot(parent,routes,root)!!
                assertTrue(activity.ownsUpdateSettingsLease(lease))
                Handler(Looper.getMainLooper()).post{
                    try{if(activity.ownsUpdateSettingsLease(lease))launches.incrementAndGet()}
                    finally{queuedDone.countDown()}
                }
                assertNotNull(routes.openRecovery(root){true})
                assertNotNull(activity.currentUpdateForegroundLease())
                assertFalse(activity.ownsUpdateSettingsLease(lease))
                activity.detachUpdateSettingsParent(parent)
            }
            assertTrue(queuedDone.await(5,TimeUnit.SECONDS));assertEquals(0,launches.get())
            marker("ACTUAL_SAME_RESUMED_ACTIVITY_CHILD_ROUTE_STALE_NO_LAUNCH")

            val stats=hasText("统计") and role(Role.Tab)
            compose.onNode(stats).performClick().assertIsSelected()
            lateinit var oldLease:UpdateSettingsRouteGate.Lease
            scenario.onActivity{activity->
                val parent=Any();val routes=RemovedSettingsRoutes()
                activity.attachUpdateSettingsParent(parent)
                oldLease=activity.attachUpdateSettingsRoot(parent,routes,routes.page.value as RemovedSettingsPage.Root)!!
                assertTrue(activity.ownsUpdateSettingsLease(oldLease))
            }
            val entry=hasContentDescription("设置") and role(Role.Button)
            compose.waitUntil(10000){compose.onAllNodes(entry).fetchSemanticsNodes().size==1}
            compose.onNode(entry).performClick()
            scenario.onActivity{activity->
                assertNotNull(activity.currentUpdateForegroundLease())
                assertFalse(activity.ownsUpdateSettingsLease(oldLease))
            }
            marker("ACTUAL_STATS_SETTINGS_PARENT_REPLACED_STALE_LEASE")
            fun page(en:Boolean){
                val label=if(en)"Check for updates" else "检查更新"
                val description=if(en)"Update channel unavailable" else "更新渠道未配置"
                compose.onNodeWithTag("settings.update.switch").performScrollTo()
                    .assertIsDisplayed().assertIsOff().assertIsNotEnabled().assertContentDescriptionEquals(label)
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,description))
                compose.onNodeWithText(if(en)"The update channel is unavailable; no new checks will start."
                    else "当前更新渠道不可用，不会开始新的更新检查。").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("settings.version").performScrollTo().assertIsDisplayed()
                    .assert(hasText(if(en)"App version" else "当前版本") and hasText("v1.4.4")).assert(!hasClickAction())
                for(tag in listOf("settings.update.allow","settings.update.download","settings.update.prepare",
                    "settings.update.confirm","settings.update.continue","settings.update.permission"))
                    compose.onAllNodesWithTag(tag).assertCountEquals(0)
            }
            page(false)
            scenario.onActivity{
                val current=vm.originalUpdater.state.value
                vm.originalUpdater.setConsent(current,true);vm.originalUpdater.setConsent(current,false)
                vm.originalUpdater.manual(current);vm.originalUpdater.download(current)
            }
            assertEquals(expected,prefs.all.toMap())
            marker("ACTUAL_ZH_UNAVAILABLE_NO_ACTION_PREFS_EXACT")
            compose.onNodeWithText("中文").performScrollTo().performClick()
            compose.waitUntil(10000){I18n.lang==Lang.EN}
            page(true)
            marker("ACTUAL_EN_UNAVAILABLE_NO_ACTION")
            compose.onNodeWithText("English").performScrollTo().performClick()
            compose.waitUntil(10000){I18n.lang==Lang.ZH}
            compose.onNodeWithContentDescription("返回").performClick()
            compose.onNode(entry).assertHasClickAction()
            assertEquals(0L to 0L,counts());assertEquals(expected,prefs.all.toMap())
            assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
            marker("TERMINAL_SETTINGS_CLOSE_ITEM_RECORD_PREFS_EXACT_NO_SESSION")
        }
    }
}
