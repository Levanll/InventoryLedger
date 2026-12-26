package cn.levanll.inventory.qa

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build

internal const val QA_AUTHORITY = "cn.levanll.inventory.next.test.recovery.documents"
internal const val QA_GOOD_TITLE = "QA Recovery Good"
internal const val QA_DENIED_TITLE = "QA Recovery Denied"
internal const val QA_GOOD_DOC = "qa-good-document"
internal const val QA_DENIED_DOC = "qa-denied-document"
internal const val QA_CREATES = "qa_creates"
internal const val QA_WRITES = "qa_writes"
internal const val QA_READS = "qa_reads"
internal const val QA_READ_OK = "qa_read_ok"

internal fun exactQaDevice(context: Context, packageName: String): Boolean =
    context.packageName == packageName &&
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
        Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
        Build.MODEL == "sdk_gphone64_x86_64" &&
        Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
