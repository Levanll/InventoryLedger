package cn.levanll.inventory

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.DocumentsContract
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.core.app.ActivityOptionsCompat
import androidx.room.withTransaction
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import cn.levanll.inventory.ui.MainScreen
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.theme.InventoryTheme
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.recovery.*
import cn.levanll.inventory.domain.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.Collections


// Status code 9001/9002 are QA-only structured progress, not JUnit results.
private fun qaStatus(code: Int, key: String, message: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(code, Bundle().apply {
        putString(key, message)
    })
}

private fun <T> qaPhase(name: String, body: () -> T): T {
    val start = SystemClock.elapsedRealtime()
    qaStatus(9001, "qa_phase", "$name BEGIN $start")
    val result = body()
    val end = SystemClock.elapsedRealtime()
    check(end - start in 0..55_000L) { "phase budget exceeded" }
    qaStatus(9001, "qa_phase", "$name END $end")
    return result
}

private fun requireDisposableInventory() {
    val inst = InstrumentationRegistry.getInstrumentation()
    check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
        Build.FINGERPRINT.contains("sdk_gphone") && Build.VERSION.SDK_INT == 34)
    check(inst.targetContext.packageName == "cn.levanll.inventory")
}

/** Only on a fresh disposable API34 Google emulator and freshly installed debug package. */
class RecoveryExportActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val providerPackages = setOf("com.android.documentsui", "com.google.android.documentsui")

    private fun guard() {
        requireDisposableInventory()
        val info = requireNotNull(inst.uiAutomation.serviceInfo)
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        inst.uiAutomation.serviceInfo = info
    }

    private class RecordingRegistry : ActivityResultRegistry() {
        val codes = mutableListOf<Int>()
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                     input: I, options: ActivityOptionsCompat?) {
            codes.add(requestCode)
        }
    }

    @Test fun registryKeyRestorationAndDelayedCallbackOwnership() {
        qaPhase("registry_guard") { requireDisposableInventory() }
        qaPhase("registry_ownership") { inst.runOnMainSync {
            val session = RecoveryExportSession()
            var saved: String? = null
            fun draft(value: Byte): ExportPickerTicket {
                val owner = requireNotNull(session.start())
                session.prepared(owner, byteArrayOf(value))
                assertEquals(owner, session.beginPicker())
                return ExportPickerTicket(owner, issued = true).also { saved = it.save() }
            }
            fun callback(ticket: ExportPickerTicket, accepted: MutableList<ByteArray>): (Uri?) -> Unit =
                { uri ->
                    saved = ExportPickerTicket.complete(saved, ticket.owner)
                    session.destination(ticket.owner, uri != null)?.let { accepted.add(it) }
                }
            val accepted = mutableListOf<ByteArray>()
            val first = RecordingRegistry()
            val a = draft(1)
            val callbackA = callback(a, accepted)
            val la = first.register(a.registryKey, ActivityResultContracts.CreateDocument("application/json"), ActivityResultCallback { callbackA(it) })
            la.launch("synthetic-a.json")
            val codeA = first.codes.single()
            // Only parsed synthetic results: no provider is accessed in this test.
            assertTrue(first.dispatchResult(codeA, Uri.parse("content://synthetic.invalid/a")))
            assertArrayEquals(byteArrayOf(1), accepted.single())
            session.finished(a.owner, ExportWriteResult.VERIFIED)
            val b = draft(2)
            val lb = first.register(b.registryKey, ActivityResultContracts.CreateDocument("application/json"), ActivityResultCallback { callback(b, accepted)(it) })
            lb.launch("synthetic-b.json")
            val codeB = first.codes.last()
            assertNotEquals(codeA, codeB)
            // Simulate late duplicate callback closure A while B awaits result.
            callbackA(Uri.parse("content://synthetic.invalid/late-a"))
            assertEquals(1, accepted.size)
            assertEquals(b, ExportPickerTicket.restore(saved))
            val state = Bundle()
            first.onSaveInstanceState(state)
            lb.unregister()
            la.unregister()
            val recreated = RecordingRegistry()
            recreated.onRestoreInstanceState(state)
            val restored = requireNotNull(ExportPickerTicket.restore(saved))
            val newLauncher = recreated.register(restored.registryKey,
                ActivityResultContracts.CreateDocument("application/json"), ActivityResultCallback { callback(restored, accepted)(it) })
            // No relaunch. Exact requestCode B restored by real registry.
            assertTrue(recreated.codes.isEmpty())
            // Delayed parsed result routed to restored retired A key, not B callback.
            recreated.dispatchResult(codeA, Uri.parse("content://synthetic.invalid/recreated-late-a"))
            assertEquals(1, accepted.size)
            assertEquals(restored, ExportPickerTicket.restore(saved))
            assertTrue(recreated.dispatchResult(codeB, Uri.parse("content://synthetic.invalid/b")))
            assertEquals(2, accepted.size)
            assertArrayEquals(byteArrayOf(2), accepted.last())
            assertNull(saved)
            newLauncher.unregister()
            session.clear()
            assertNull(RecoveryExportSession().destination(restored.owner, true))
        } }
    }

    private fun unique(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onAllNodes(matcher).assertCountEquals(1)
        return compose.onNode(matcher)
    }

    private fun prepare(vm: MainViewModel) {
        unique(hasTestTag("recovery.export.prepare")).performScrollTo().performClick()
        compose.waitUntil(20_000) { vm.exportSnapshotState.value.phase == ExportPhase.READY }
        unique(hasTestTag("recovery.export.choose")).performScrollTo().assertIsEnabled()
    }

    private fun assertStatus(text: String) {
        val matcher = hasTestTag("recovery.export.status") and hasText(text, substring = true)
        unique(matcher).performScrollTo().assertIsDisplayed()
    }

    private fun waitForAppWindow() {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val root = inst.uiAutomation.rootInActiveWindow
            if (root?.packageName?.toString() == inst.targetContext.packageName) return
            Thread.sleep(100)
        }
        error("Expected foreground inventory app")
    }

    private fun pickerRoot(deadline: Long = SystemClock.uptimeMillis() + 15_000L): AccessibilityNodeInfo {
        while (SystemClock.uptimeMillis() < deadline) {
            val root = inst.uiAutomation.rootInActiveWindow
            if (root != null && root.packageName?.toString()?.let { it in providerPackages } == true) return root
            Thread.sleep(100)
        }
        error("Expected official DocumentsUI picker")
    }

    private fun nodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            check(depth <= 32 && result.size < 1024) { "picker tree bound" }
            result.add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        return result
    }

    private fun toolbarDownloads(all: List<AccessibilityNodeInfo>): Boolean {
        return all.any { node ->
            if (node.text?.toString() != "Downloads") return@any false
            var parent = node.parent
            repeat(32) {
                val p = parent ?: return@any false
                if (p.viewIdResourceName?.endsWith(":id/toolbar") == true) return@any true
                parent = p.parent
            }
            check(parent == null) { "picker parent bound" }
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun requireLocalSystemDocumentProviders() {
        val pm = inst.targetContext.packageManager
        val known = mapOf(
            "com.android.providers.downloads.documents" to setOf("com.android.providers.downloads"),
            "com.android.externalstorage.documents" to setOf("com.android.externalstorage"),
            "com.android.providers.media.documents" to setOf("com.android.providers.media",
                "com.android.providers.media.module", "com.google.android.providers.media.module")
        )
        val providers = pm.queryIntentContentProviders(Intent(DocumentsContract.PROVIDER_INTERFACE), PackageManager.MATCH_ALL)
        check(providers.size in 1..32) { "Document provider inventory unavailable" }
        val observed = mutableSetOf<String>()
        for (result in providers) {
            val p = requireNotNull(result.providerInfo)
            val app = requireNotNull(p.applicationInfo)
            check((app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0)
            val authorities = requireNotNull(p.authority).split(';')
            check(authorities.size in 1..4)
            for (authority in authorities) {
                check(requireNotNull(p.packageName) in known[authority].orEmpty()) { "Unknown/nonlocal document provider" }
                val resolved = requireNotNull(pm.resolveContentProvider(authority, 0))
                check(resolved.packageName == p.packageName && requireNotNull(resolved.authority).split(';').contains(authority))
                check(observed.add(authority))
            }
        }
        check("com.android.providers.downloads.documents" in observed) { "Local Downloads provider unavailable" }
    }

    private fun selectLocalDownloads(deadline: Long) {
        requireLocalSystemDocumentProviders()
        val initialNodes = nodes(pickerRoot(deadline)).filter { it.isVisibleToUser }
        // Open the official roots drawer and explicitly choose its unique Downloads
        // root. Never select a product/cloud provider or a similarly named folder.
        val show = initialNodes.filter { it.contentDescription?.toString() == "Show roots" && it.isClickable }
        check(SystemClock.uptimeMillis() < deadline)
        check(show.size == 1 && show.single().performAction(AccessibilityNodeInfo.ACTION_CLICK))
        while (SystemClock.uptimeMillis() < deadline) {
            val visible = nodes(pickerRoot(deadline)).filter { it.isVisibleToUser }
            if (visible.any { it.contentDescription?.toString() == "Hide roots" }) {
                val downloads = visible.filter { it.text?.toString() == "Downloads" &&
                    it.viewIdResourceName == "android:id/title" }
                if (downloads.size == 1) {
                    var row: AccessibilityNodeInfo? = downloads.single()
                    repeat(32) { if (row != null && row?.isClickable != true) row = row?.parent }
                    val target = requireNotNull(row)
                    check(target.isClickable && SystemClock.uptimeMillis() < deadline)
                    check(target.packageName?.toString()?.let { it in providerPackages } == true)
                    check(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    return
                }
            }
            Thread.sleep(100)
        }
        error("Expected unique official Downloads root in drawer")
    }

    private fun chooseLocalDownloadName(filename: String) {
        val deadline = SystemClock.uptimeMillis() + 20_000L
        selectLocalDownloads(deadline)
        var set = false
        while (SystemClock.uptimeMillis() < deadline) {
            val current = nodes(pickerRoot(deadline)).filter { it.isVisibleToUser }
            // Require actual Downloads toolbar and closed drawer before any save.
            if (toolbarDownloads(current) && current.any { it.contentDescription?.toString() == "Show roots" }) {
                val names = current.filter { it.viewIdResourceName == "android:id/title" &&
                    it.className?.toString() == "android.widget.EditText" }
                if (names.size == 1) {
                    if (!set) {
                        check(names.single().performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, filename)
                        }))
                        set = true
                    } else {
                        val buttons = current.filter { it.viewIdResourceName == "android:id/button1" &&
                            it.isEnabled && it.isClickable && it.text?.toString()?.equals("Save", true) == true }
                        if (names.single().text?.toString() == filename && buttons.size == 1) {
                            requireLocalSystemDocumentProviders()
                            val fresh = nodes(pickerRoot(deadline)).filter { it.isVisibleToUser }
                            check(toolbarDownloads(fresh) && fresh.any { it.contentDescription?.toString() == "Show roots" })
                            val freshNames = fresh.filter { it.viewIdResourceName == "android:id/title" &&
                                it.className?.toString() == "android.widget.EditText" }
                            val freshButtons = fresh.filter { it.viewIdResourceName == "android:id/button1" &&
                                it.isEnabled && it.isClickable && it.text?.toString()?.equals("Save", true) == true }
                            check(freshNames.size == 1 && freshNames.single().text?.toString() == filename &&
                                freshButtons.size == 1 && SystemClock.uptimeMillis() < deadline)
                            check(freshButtons.single().performAction(AccessibilityNodeInfo.ACTION_CLICK))
                            return
                        }
                    }
                }
            }
            Thread.sleep(100)
        }
        error("Expected unique enabled local Downloads Save action")
    }

    @Test fun actualSettingsPickerCancelRecreateAndVerifiedLocalExport() {
        qaPhase("saf_guard") { guard() }
        val filename = requireNotNull(InstrumentationRegistry.getArguments().getString("qaFilename"))
        check(filename.matches(Regex("inventory-recovery-qa-[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}\\.json")))
        // Host independently verified the exact path is absent. No shell pipe in instrumentation.
        val updateChecker = UpdateChecker(inst.targetContext)
        check(updateChecker.consentState() != true)
        val scenario = qaPhase("saf_launch") { ActivityScenario.launch(MainActivity::class.java) }
        try {
            lateinit var vm: MainViewModel
            qaPhase("saf_consent") {
                scenario.onActivity {
                    check(it.resources.configuration.locales[0].toLanguageTag() == "en-US")
                    vm = ViewModelProvider(it).get(MainViewModel::class.java)
                }
                compose.waitUntil(20_000) { vm.settings.value.consentLoaded }
                if (vm.settings.value.updateCheckEnabled == null) {
                    val decline = hasText("不允许") or hasText("Don't allow")
                    unique(decline).performClick()
                }
                compose.waitUntil(15_000) {
                    vm.settings.value.consentLoaded && vm.settings.value.updateCheckEnabled == false
                }
                assertEquals(false, updateChecker.consentState())
            }

            qaPhase("saf_seed") {
                val db = AppDatabase.get(inst.targetContext)
                runBlocking(Dispatchers.IO) { withTimeout(20_000) {
                    db.withTransaction {
                        val sql = db.openHelper.writableDatabase
                        fun count(table: String): Long = sql.query("SELECT COUNT(*) FROM $table").use {
                            check(it.moveToFirst()); it.getLong(0)
                        }
                        check(count("item") == 0L && count("stock_record") == 0L)
                        sql.execSQL("INSERT INTO item (id,name,spec,unit,barcode,category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at) " +
                            "VALUES (101,'Synthetic SAF QA item','QA','件','QA-SAF-0001',NULL,2.0,0.0,NULL,'Synthetic note',0,NULL,NULL,1760000000000,1760000000000,NULL)")
                        sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) " +
                            "VALUES (102,101,'IN',2.0,0.0,2.0,NULL,NULL,'Synthetic record',NULL,1760000000000)")
                    }
                } }
            }

            qaPhase("saf_zh_settings") {
                unique(hasText("统计") and hasClickAction()).performClick()
                unique(hasText("统计") and isSelected()).assertIsSelected()
                unique(hasText("⋯") and hasClickAction()).performClick()
                unique(hasText("设置")).assertIsDisplayed()
                unique(hasText("未加密 JSON", substring = true)).performScrollTo().assertIsDisplayed()
            }
            qaPhase("saf_prepare_cancel") { prepare(vm) }
            qaPhase("saf_ready_recreate") {
                scenario.recreate()
                scenario.onActivity {
                    assertSame(vm, ViewModelProvider(it).get(MainViewModel::class.java))
                }
                unique(hasText("设置")).assertIsDisplayed()
                unique(hasTestTag("recovery.export.choose")).performScrollTo().assertIsEnabled()
            }
            qaPhase("saf_open_cancel") {
                unique(hasTestTag("recovery.export.choose")).performClick()
                pickerRoot()
            }
            qaPhase("saf_cancel") {
                check(inst.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                waitForAppWindow()
                compose.waitUntil(20_000) { vm.exportSnapshotState.value.phase == ExportPhase.CANCELLED }
                assertStatus("本次已取消，应用未写入快照")
            }
            qaPhase("saf_en_settings") {
                unique(hasText("中文") and hasClickAction()).performScrollTo().performClick()
                unique(hasText("Settings")).assertIsDisplayed()
                unique(hasText("unencrypted JSON", substring = true)).performScrollTo().assertIsDisplayed()
            }
            qaPhase("saf_prepare_save") {
                val before = System.currentTimeMillis()
                prepare(vm)
                val after = System.currentTimeMillis()
                check(after >= before && after - before <= 55_000)
                qaStatus(9002, "qa_value", "created_window $before $after")
            }
            qaPhase("saf_open_save") {
                unique(hasTestTag("recovery.export.choose")).performClick()
                pickerRoot()
            }
            qaPhase("saf_local_save") { chooseLocalDownloadName(filename) }
            qaPhase("saf_verified") {
                waitForAppWindow()
                compose.waitUntil(20_000) { vm.exportSnapshotState.value.phase == ExportPhase.VERIFIED }
                assertStatus("Snapshot exported; readback matched.")
            }
            // Host reads only this exact fixture filename after clean test completion.
        } finally {
            qaPhase("saf_close") { scenario.close() }
        }
    }

}

/**
 * Actual MainScreen composition + AndroidX ActivityResultRegistry with controlled
 * launch recording. Compose saved-state recreation occurs while a result is
 * outstanding (no real provider). This is not a process-death or stopped Activity
 * recreate simulation: ActivityScenario.recreate forces RESUMED and can disturb
 * the external chooser. Separate real picker test above exercises actual SAF.
 */
@OptIn(ExperimentalTestApi::class)
class RecoveryExportPickerRestorationTest {
    @get:Rule val compose = createComposeRule()

    private class IssuedRegistry : ActivityResultRegistry() {
        val codes = Collections.synchronizedList(mutableListOf<Int>())
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                     input: I, options: ActivityOptionsCompat?) {
            codes.add(requestCode)
        }
    }

    private fun unique(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onAllNodes(matcher).assertCountEquals(1)
        return compose.onNode(matcher)
    }

    @Test fun issuedPickerRestorationDoesNotRelaunchAndRejectsRetiredResult() {
        qaPhase("controlled_guard") { requireDisposableInventory() }
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext.applicationContext as Application
        val updateChecker = UpdateChecker(app)
        check(updateChecker.consentState() != true)
        val store = ViewModelStore()
        lateinit var vm: MainViewModel
        qaPhase("controlled_vm") { inst.runOnMainSync {
            vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))
                .get(MainViewModel::class.java)
        } }
        try {
            val registry = IssuedRegistry()
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = registry
            }
            val restoration = StateRestorationTester(compose)
            qaPhase("controlled_content") { restoration.setContent {
                InventoryTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        MainScreen(vm)
                    }
                }
            }
            } }
            qaPhase("controlled_consent") {
            compose.waitUntil(20_000) { vm.settings.value.consentLoaded }
            if (vm.settings.value.updateCheckEnabled == null) {
                val decline = hasText("不允许") or hasText("Don't allow")
                unique(decline).performClick()
            }
            compose.waitUntil(15_000) {
                vm.settings.value.consentLoaded && vm.settings.value.updateCheckEnabled == false
            }
            assertEquals(false, updateChecker.consentState())
            }
            qaPhase("controlled_settings") {
            unique((hasText("统计") or hasText("Stats")) and hasClickAction()).performClick()
            unique((hasText("统计") or hasText("Stats")) and isSelected()).assertIsSelected()
            unique(hasText("⋯") and hasClickAction()).performClick()
            unique(hasText("设置") or hasText("Settings")).assertIsDisplayed()
            }
            fun prepareAndChoose(expectedLaunches: Int) {
                unique(hasTestTag("recovery.export.prepare")).performScrollTo().performClick()
                compose.waitUntil(20_000) { vm.exportSnapshotState.value.phase == ExportPhase.READY }
                unique(hasTestTag("recovery.export.choose")).performScrollTo().performClick()
                compose.waitUntil(15_000) { registry.codes.size == expectedLaunches }
                assertEquals(ExportPhase.PICKER, vm.exportSnapshotState.value.phase)
            }
            qaPhase("controlled_launch_a") { prepareAndChoose(1) }
            val codeA = registry.codes.single()
            // Restore actual MainScreen rememberSaveable state with the picker already issued.
            qaPhase("controlled_restore") {
            restoration.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
            unique(hasText("设置") or hasText("Settings")).assertIsDisplayed()
            assertEquals(1, registry.codes.size)
            assertEquals(ExportPhase.PICKER, vm.exportSnapshotState.value.phase)
            }
            qaPhase("controlled_cancel_a") {
            compose.runOnIdle { assertTrue(registry.dispatchResult(codeA, null as Uri?)) }
            compose.waitUntil(15_000) { vm.exportSnapshotState.value.phase == ExportPhase.CANCELLED }
            }
            qaPhase("controlled_launch_b") { prepareAndChoose(2) }
            val codeB = registry.codes.last()
            assertNotEquals(codeA, codeB)
            qaPhase("controlled_cancel_b") {
            compose.runOnIdle {
                // Retired code is deliberately sent while the new callback is pending.
                // Registry should ignore/unroute it; no real DocumentsProvider invoked.
                registry.dispatchResult(codeA, Uri.parse("content://synthetic.invalid/retired-a"))
                assertEquals(ExportPhase.PICKER, vm.exportSnapshotState.value.phase)
                assertTrue(registry.dispatchResult(codeB, null as Uri?))
            }
            compose.waitUntil(15_000) { vm.exportSnapshotState.value.phase == ExportPhase.CANCELLED }
            assertEquals(2, registry.codes.size)
            }
        } finally {
            qaPhase("controlled_close") { inst.runOnMainSync { store.clear() } }
        }
    }
}

// Independent read-only recapture in a separate instrumentation invocation.
// The host supplies only the observed, validated top-level created_at value.
class RecoveryExportCaptureDigestTest {
    @Test fun recaptureExactSyntheticSnapshotDigest() {
        qaPhase("digest_guard") { requireDisposableInventory() }
        val inst = InstrumentationRegistry.getInstrumentation()
        val raw = requireNotNull(InstrumentationRegistry.getArguments().getString("qaCreatedAt"))
        val timestamp = requireNotNull(raw.toLongOrNull())
        check(timestamp > 0L && timestamp.toString() == raw)
        val context = inst.targetContext
        check(UpdateChecker(context).consentState() == false)
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        check(version == "1.4.0")
        qaPhase("digest_capture") {
            val db = AppDatabase.get(context)
            val bytes = runBlocking(Dispatchers.IO) { withTimeout(20_000) {
                // Confirm the exact synthetic item/record still exist and no other rows in these tables.
                val sql = db.openHelper.readableDatabase
                sql.query("SELECT id,name,note FROM item").use {
                    check(it.moveToFirst() && it.getLong(0) == 101L &&
                        it.getString(1) == "Synthetic SAF QA item" && it.getString(2) == "Synthetic note" &&
                        !it.moveToNext())
                }
                sql.query("SELECT id,item_id,note FROM stock_record").use {
                    check(it.moveToFirst() && it.getLong(0) == 102L && it.getLong(1) == 101L &&
                        it.getString(2) == "Synthetic record" && !it.moveToNext())
                }
                RecoveryCapture(db).capture(requireNotNull(version), timestamp)
            } }
            qaStatus(9002, "qa_value", "expected_digest ${bytes.size} ${RecoveryWire.sha256(bytes)}")
        }
    }
}
