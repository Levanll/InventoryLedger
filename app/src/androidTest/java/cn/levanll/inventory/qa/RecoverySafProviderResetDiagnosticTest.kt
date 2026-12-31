package cn.levanll.inventory.qa

import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

/** One normal reset of the actual separate QA provider only; no document,
 * picker, grant, Activity, Room, save, export, restore or production trust. */
class RecoverySafProviderResetDiagnosticTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private val target = "cn.levanll.inventory"
    private val testPackage = "cn.levanll.inventory.test"
    private val providerLabels = setOf(
        "QA_RESET_CONTEXT", "QA_RESET_CONTEXT_PACKAGE", "QA_RESET_DISTINCT_UID",
        "QA_RESET_CALLER_UID", "QA_RESET_TARGET_DEBUG", "QA_RESET_EXTRAS",
        "QA_RESET_SCENARIO", "QA_RESET_DRAINED", "QA_RESET_PARTIAL", "QA_RESET_FILE_DELETE"
    )

    private class DiagnosticFailure(val label: String) : RuntimeException("QA reset diagnostic")

    private fun stage(name: String) =
        inst.sendStatus(2, Bundle().apply { putString("qa_recovery_reset_stage", name) })

    private fun callReset(): Bundle? {
        // Same original exact call and URI/method/arg/extras. No retry, alternate
        // provider/client, identity clearing, direct grant or state fallback.
        try {
            return ctx.contentResolver.call(Uri.parse("content://" + SAF_CONTROL), "reset", "NORMAL", null)
        } catch (e: IllegalStateException) {
            // Only accept an exact finite label supplied by the unchanged guard
            // predicate. Android may instead return a generic/remote exception.
            val label = e.message
            throw DiagnosticFailure(if (label in providerLabels) checkNotNull(label) else "CALL_STATE_OTHER")
        } catch (e: SecurityException) {
            throw DiagnosticFailure("CALL_SECURITY")
        } catch (e: IllegalArgumentException) {
            throw DiagnosticFailure("CALL_ARGUMENT")
        } catch (e: AssertionError) {
            throw DiagnosticFailure("CALL_ASSERTION")
        } catch (e: Exception) {
            throw DiagnosticFailure("CALL_OTHER")
        }
    }

    private fun failure(t: Throwable): String = when (t) {
        is DiagnosticFailure -> t.label
        is AssertionError -> "ASSERTION"
        is SecurityException -> "SECURITY"
        is IllegalArgumentException -> "ARGUMENT"
        is IllegalStateException -> "STATE_OTHER"
        else -> "OTHER"
    }

    @Suppress("DEPRECATION")
    @Test fun actualProviderResetDiagnostic() {
        try {
            stage("ADMISSION")
            check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true")
            check(Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
                Build.MODEL == "sdk_gphone64_x86_64" &&
                Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys")
            stage("TARGET_IDENTITY")
            check(ctx.packageName == target && inst.context.packageName == testPackage &&
                Process.myUid() == ctx.applicationInfo.uid &&
                (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            check(!ctx.getDatabasePath("inventory.db").exists() &&
                ctx.contentResolver.persistedUriPermissions.isEmpty())
            stage("PROVIDER_UID")
            val pm = ctx.packageManager
            val providerUid = pm.getPackageUid(testPackage, 0)
            check(providerUid > 0 && providerUid != Process.myUid())
            stage("PROVIDER_RESOLVE")
            val control = checkNotNull(pm.resolveContentProvider(SAF_CONTROL, 0))
            val docs = checkNotNull(pm.resolveContentProvider(SAF_AUTH, 0))
            check(control.packageName == testPackage && docs.packageName == testPackage &&
                control.applicationInfo.uid == providerUid && docs.applicationInfo.uid == providerUid &&
                control.name == RecoveryQaControlProvider::class.java.name &&
                docs.name == RecoveryQaDocumentsProvider::class.java.name)
            stage("PROVIDER_PROCESS")
            check(control.processName == "$testPackage:recoveryqa" && docs.processName == control.processName &&
                control.exported && docs.exported && docs.grantUriPermissions &&
                docs.readPermission == "android.permission.MANAGE_DOCUMENTS" &&
                docs.writePermission == "android.permission.MANAGE_DOCUMENTS")
            stage("CALL_BEGIN")
            val result = callReset()
            stage("CALL_RETURN")
            stage("RESULT_PRESENT")
            val b = result ?: throw DiagnosticFailure("RESULT_NULL")
            stage("RESULT_KEYS")
            check(b.keySet() == setOf("uid", "writes", "reads", "entered", "drained", "length", "generation"))
            stage("RESULT_UID")
            check(b.get("uid") is Int && b.getInt("uid", -1) == providerUid && providerUid != Process.myUid())
            stage("RESULT_GENERATION")
            check(b.get("generation") is Int && b.getInt("generation", -1) == 1)
            stage("RESULT_WRITES")
            check(b.get("writes") is Int && b.getInt("writes", -1) == 0)
            stage("RESULT_READS")
            check(b.get("reads") is Int && b.getInt("reads", -1) == 0)
            stage("RESULT_LENGTH")
            check(b.get("length") is Long && b.getLong("length", -2L) == -1L)
            stage("RESULT_DRAINED")
            check(b.get("drained") is Boolean && b.getBoolean("drained"))
            stage("RESULT_ENTERED")
            check(b.get("entered") is Boolean && !b.getBoolean("entered"))
            stage("NO_DATA")
            check(!ctx.getDatabasePath("inventory.db").exists() &&
                ctx.contentResolver.persistedUriPermissions.isEmpty())
            stage("DIAGNOSTIC_DONE")
        } catch (t: Throwable) {
            val label = failure(t)
            inst.sendStatus(2, Bundle().apply { putString("qa_recovery_reset_failure", label) })
            // Never log the supplied exception, UID, URI, Bundle contents or stack.
            throw AssertionError("QA reset diagnostic " + label)
        }
    }
}
