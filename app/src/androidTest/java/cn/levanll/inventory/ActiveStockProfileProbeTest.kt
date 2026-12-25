package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import java.io.File

/** Owned profile observation only, no Activity, database open, setter or network. */
class ActiveStockProfileProbeTest {
    @Test fun observeActualProfile() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val args=InstrumentationRegistry.getArguments()
        val context=inst.targetContext
        check(args.getString("disposableEmulator")=="true" &&
            Build.VERSION.SDK_INT==34 && Build.HARDWARE=="ranchu" &&
            Build.MODEL=="sdk_gphone64_x86_64" &&
            Build.FINGERPRINT=="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName=="cn.levanll.inventory.next" &&
            inst.context.packageName=="cn.levanll.inventory.next.test" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0)
        val phase=checkNotNull(args.getString("activeCardProbePhase"))
        check(phase in setOf("baseline","large","canonical","final"))
        fun virgin() {
            val db=context.getDatabasePath("inventory.db")
            check(listOf(db,File(db.path+"-wal"),File(db.path+"-shm"),File(db.path+"-journal")).none{it.exists()})
        }
        if(phase=="baseline") virgin()
        val raw=Settings.System.getString(context.contentResolver,Settings.System.FONT_SCALE)
        val rawClass=when(raw) {
            null->"ABSENT"
            "1"->"ONE"
            "1.0"->"CANONICAL"
            "1.00"->"TWO_DECIMALS"
            "2.0"->"TWO"
            else->error("unsupported raw font class")
        }
        val actual=context.resources.configuration.fontScale.toRawBits()
        val expected=if(phase=="large")2f else 1f
        check(actual==expected.toRawBits())
        val allowedBaseline=setOf("ABSENT","ONE","CANONICAL","TWO_DECIMALS")
        when(phase) {
            "baseline"->check(rawClass in allowedBaseline && args.getString("activeCardExpectedRaw")==null)
            "large"->check(rawClass=="TWO" && args.getString("activeCardExpectedRaw")=="TWO")
            "canonical"->check(rawClass=="CANONICAL" && args.getString("activeCardExpectedRaw")=="CANONICAL")
            "final"->check(rawClass in allowedBaseline && rawClass==args.getString("activeCardExpectedRaw"))
        }
        if(phase=="baseline") virgin()
        inst.sendStatus(2,Bundle().apply {
            putString("qa_active_profile_phase",phase)
            putString("qa_active_profile_raw_class",rawClass)
            putString("qa_active_profile_effective_bits",if(expected==2f)"40000000" else "3f800000")
        })
    }
}
