package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import java.io.File

/** QA-only observation of the actual target-process config and nullable raw
 * system key. No Activity, database open, network, file content or setter. */
class CompactFontScaleRestorationProbeTest {
    @Test fun observeActualDefaultFontScaleAndRawKeyPresence() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val context = inst.targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Only the approved disposable Next debug emulator"
        }
        val phase = args.getString("fontProbePhase")
        check(phase == "baseline" || phase == "effective" || phase == "final")
        fun assertVirginDb() {
            val db = context.getDatabasePath("inventory.db")
            check(listOf(db, File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal"))
                .none { it.exists() }) { "Baseline probe requires no private inventory database files" }
        }
        if (phase == "baseline") assertVirginDb()

        val actualBits = context.resources.configuration.fontScale.toRawBits()
        check(actualBits == 1f.toRawBits()) { "Effective configuration font scale is not exactly 1.0" }
        val raw = Settings.System.getString(context.contentResolver, Settings.System.FONT_SCALE)
        // Distinguish actual nullable key absence from a literal string "null".
        // Never return/log raw text or accept other numeric spellings.
        val rawClass = when (raw) {
            null -> "ABSENT"
            "1" -> "ONE"
            "1.0" -> "CANONICAL"
            "1.00" -> "TWO_DECIMALS"
            else -> error("Unexpected raw font scale representation")
        }
        when (phase) {
            "baseline" -> check(args.getString("expectedFontRawClass") == null)
            "effective" -> {
                check(args.getString("expectedFontRawClass") == "CANONICAL")
                check(rawClass == "CANONICAL") { "Effective restore requires exactly canonical raw key" }
            }
            "final" -> {
                val expected = args.getString("expectedFontRawClass")
                check(expected in setOf("ABSENT", "ONE", "CANONICAL", "TWO_DECIMALS"))
                check(rawClass == expected) { "Exact original raw font representation differs" }
            }
        }
        if (phase == "baseline") assertVirginDb()
        // Dedicated host parser accepts exactly one bounded custom status
        // bundle between exact JUnit START and PASS. Other test parsers remain
        // unchanged; no arbitrary stream or raw system value is emitted.
        inst.sendStatus(2, Bundle().apply {
            putString("qa_font_phase", phase)
            putString("qa_font_raw_class", rawClass)
            putString("qa_font_effective_bits", "3f800000")
        })
    }
}
