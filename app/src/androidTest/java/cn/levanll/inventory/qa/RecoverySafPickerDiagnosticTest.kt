package cn.levanll.inventory.qa

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicReference
import org.junit.Test

/**
 * One owned synthetic ACTION_CREATE_DOCUMENT cancel diagnostic only.
 * No Room, document open/write, save click, grant fabrication, persistent grant,
 * production Settings/trust or alternate picker action.
 */
class RecoverySafPickerDiagnosticTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val pkgs = setOf("com.android.documentsui", "com.google.android.documentsui")
    private val controlUri = Uri.parse("content://" + SAF_CONTROL)

    private fun stage(name: String) =
        inst.sendStatus(2, Bundle().apply { putString("qa_recovery_picker_stage", name) })

    private enum class Failure { ASSERTION, SECURITY, ACTIVITY_NOT_FOUND, ARGUMENT, STATE, OTHER }
    private class MainFailure(val category: Failure) : RuntimeException("QA main failure")
    private fun category(t: Throwable) = when (t) {
        is MainFailure -> t.category
        is AssertionError -> Failure.ASSERTION
        is SecurityException -> Failure.SECURITY
        is ActivityNotFoundException -> Failure.ACTIVITY_NOT_FOUND
        is IllegalArgumentException -> Failure.ARGUMENT
        is IllegalStateException -> Failure.STATE
        else -> Failure.OTHER
    }

    // Do not throw a checked test failure out of the app main thread's
    // Runnable. Return only a finite category to the test thread and fail there.
    private fun onMain(action: () -> Unit) {
        val failure = AtomicReference<Failure?>(null)
        inst.runOnMainSync {
            try { action() }
            catch (e: Exception) { failure.set(category(e)) }
            catch (e: AssertionError) { failure.set(category(e)) }
        }
        failure.get()?.let { throw MainFailure(it) }
    }

    private fun checkAdmission() {
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true")
        check(Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys")
        check(ctx.packageName == "cn.levanll.inventory" &&
            inst.context.packageName == "cn.levanll.inventory.test" &&
            Process.myUid() == ctx.applicationInfo.uid &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        check(!ctx.getDatabasePath("inventory.db").exists() && ctx.contentResolver.persistedUriPermissions.isEmpty())
    }

    private fun control(method: String, arg: String?, providerUid: Int): Bundle {
        val b = checkNotNull(ctx.contentResolver.call(controlUri, method, arg, null))
        check(b.getInt("uid", -1) == providerUid && providerUid != Process.myUid())
        check(b.getInt("generation", -1) > 0)
        return b
    }

    private fun blank(b: Bundle) {
        check(b.getInt("writes", -1) == 0 && b.getInt("reads", -1) == 0 &&
            b.getLong("length", -2L) == -1L && b.getBoolean("drained") && !b.getBoolean("entered"))
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 25000
        do {
            if (predicate()) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("QA finite wait")
    }

    private fun hasTitle(root: AccessibilityNodeInfo, pkg: String): Boolean {
        val nodes = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            nodes.add(n)
            check(depth < 50 && nodes.size <= 1500)
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        try {
            walk(root, 0)
            return nodes.any { it.packageName?.toString() == pkg &&
                it.isVisibleToUser && it.text?.toString() == SAF_TITLE }
        } finally {
            @Suppress("DEPRECATION")
            nodes.asReversed().forEach { it.recycle() }
        }
    }

    private fun pickerCancel() {
        var admittedWindow = false
        waitFor {
            val root = inst.uiAutomation.rootInActiveWindow ?: return@waitFor false
            val pkg = root.packageName?.toString()
            if (pkg !in pkgs) {
                @Suppress("DEPRECATION")
                root.recycle()
                return@waitFor false
            }
            if (!admittedWindow) {
                admittedWindow = true
                stage("PICKER_WINDOW")
            }
            val packageName = checkNotNull(pkg)
            val window = root.windowId
            if (!hasTitle(root, packageName)) return@waitFor false
            stage("PICKER_TITLE")
            // Before one global Back, reread current active exact window and
            // title. If it changed, fail; do not retry or back out another app.
            val current = checkNotNull(inst.uiAutomation.rootInActiveWindow)
            val same = current.packageName?.toString() == packageName && current.windowId == window
            if (!same) {
                @Suppress("DEPRECATION")
                current.recycle()
                error("QA window changed")
            }
            check(hasTitle(current, packageName))
            stage("BACK_ARMED")
            check(inst.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            stage("BACK_RETURN")
            true
        }
    }

    @Test fun actualPickerCancelDiagnostic() {
        try {
            stage("ADMISSION")
            checkAdmission()
            stage("CONTROL_RESOLVE")
            val pm = ctx.packageManager
            val providerUid = pm.getPackageUid("cn.levanll.inventory.test", 0)
            check(providerUid > 0 && providerUid != Process.myUid())
            val controlInfo = checkNotNull(pm.resolveContentProvider(SAF_CONTROL, 0))
            val docs = checkNotNull(pm.resolveContentProvider(SAF_AUTH, 0))
            check(controlInfo.packageName == "cn.levanll.inventory.test" &&
                docs.packageName == controlInfo.packageName &&
                controlInfo.applicationInfo.uid == providerUid && docs.applicationInfo.uid == providerUid &&
                controlInfo.name == RecoveryQaControlProvider::class.java.name &&
                docs.name == RecoveryQaDocumentsProvider::class.java.name)
            stage("CONTROL_RESET_BEGIN")
            val initial = control("reset", "NORMAL", providerUid)
            blank(initial)
            stage("CONTROL_RESET_OK")
            stage("ACTIVITY_RESOLVE")
            val component = ComponentName(ctx, RecoverySafPickerHarness::class.java)
            val info = pm.getActivityInfo(component, 0)
            check(info.packageName == ctx.packageName && info.applicationInfo.uid == Process.myUid() &&
                info.processName == ctx.applicationInfo.processName && !info.exported)
            stage("ACTIVITY_LAUNCH_BEGIN")
            val activity = inst.startActivitySync(Intent(ctx, RecoverySafPickerHarness::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as RecoverySafPickerHarness
            stage("ACTIVITY_LAUNCH_OK")
            try {
                stage("CHOOSE_BEGIN")
                onMain { check(activity.chooseButton.performClick()) }
                stage("CHOOSE_RETURN")
                pickerCancel()
                stage("RESULT_WAIT")
                waitFor { activity.picked != null }
                stage("RESULT_ARRIVED")
                val picked = checkNotNull(activity.picked)
                check(picked.code == Activity.RESULT_CANCELED && picked.data?.data == null &&
                    !activity.saveRequested)
                check(ctx.contentResolver.persistedUriPermissions.isEmpty())
                stage("RESULT_CANCEL_NO_URI")
                stage("CONTROL_STATE_BEGIN")
                val state = control("state", null, providerUid)
                blank(state)
                check(state.getInt("generation") == initial.getInt("generation"))
                check(!ctx.getDatabasePath("inventory.db").exists())
                stage("CONTROL_STATE_OK")
                stage("ACTIVITY_FINISH_BEGIN")
            } finally {
                // Exact owned Activity only; do not issue a second Back or
                // inspect another provider. Host owns final emulator cleanup.
                onMain { activity.finish() }
                inst.waitForIdleSync()
            }
            stage("ACTIVITY_FINISH_OK")
            stage("DIAGNOSTIC_DONE")
        } catch (t: Throwable) {
            val c = category(t)
            inst.sendStatus(2, Bundle().apply { putString("qa_recovery_picker_failure", c.name) })
            // Do not retain or print exception detail, even though data is synthetic.
            throw AssertionError("QA picker diagnostic " + c.name)
        }
    }
}
