package cn.levanll.inventory

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.core.content.FileProvider
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.RecType
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.util.Locale

/** Shared QA-only source for the exact legacy/Next debug builds on a disposable AVD.
 * No Activity, cross-package reads, external provider or real records.
 */
class NextCoexistenceRoomTest {
    private data class Own(
        val context: Context,
        val pkg: String,
        val name: String,
        val opposite: String,
        val qty: Double,
        val dir: File,
        val dbPath: File,
        val authority: String,
        val zh: String,
        val en: String
    )

    private fun guard(): Own {
        val args = InstrumentationRegistry.getArguments()
        val inst = InstrumentationRegistry.getInstrumentation()
        val c = inst.targetContext
        val pkg = c.packageName
        val old = pkg == "cn.levanll.inventory"
        check(old || pkg == "cn.levanll.inventory.next")
        check(args.getString("disposableEmulator") == "true" &&
            args.getString("expectedPackage") == pkg &&
            args.getString("expectedSdk") in setOf("24", "34") &&
            args.getString("expectedSdk") == Build.VERSION.SDK_INT.toString() &&
            args.getString("expectedFingerprint") == Build.FINGERPRINT &&
            args.getString("expectedModel") == Build.MODEL &&
            args.getString("expectedHardware") == Build.HARDWARE &&
            Build.HARDWARE in setOf("ranchu", "goldfish") &&
            (c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            c.applicationInfo.uid == Process.myUid() &&
            inst.context.packageName == "$pkg.test") {
            "Use only the approved fresh disposable debug emulator"
        }
        val dir = File(requireNotNull(c.applicationInfo.dataDir)).canonicalFile
        val path = c.getDatabasePath("inventory.db").canonicalFile
        check(dir.name == pkg && path == File(dir, "databases/inventory.db").canonicalFile)
        val pm = c.packageManager
        val activity = pm.getActivityInfo(ComponentName(c, MainActivity::class.java), 0)
        check(activity.packageName == pkg && activity.name == MainActivity::class.java.name &&
            activity.enabled && activity.exported && activity.labelRes == R.string.app_name)
        val provider = pm.getProviderInfo(ComponentName(c, FileProvider::class.java), 0)
        val authority = "$pkg.fileprovider"
        check(provider.packageName == pkg && provider.authority == authority &&
            !provider.exported && provider.grantUriPermissions)
        fun label(locale: Locale): String {
            val config = Configuration(c.resources.configuration)
            config.setLocale(locale)
            return c.createConfigurationContext(config).getString(R.string.app_name)
        }
        val zh = label(Locale.SIMPLIFIED_CHINESE)
        val en = label(Locale.US)
        check(zh == if (old) "库存盘点" else "库存盘点 Next")
        check(en == if (old) "库存盘点" else "InventoryLedger Next")
        return Own(c, pkg,
            if (old) "QA coexist legacy" else "QA coexist next",
            if (old) "QA coexist next" else "QA coexist legacy",
            if (old) 2.0 else 3.0, dir,path,authority,zh,en)
    }

    private fun counts(db: AppDatabase): Pair<Long, Long> {
        // Fixed count-only queries on this fixture's own database and transaction.
        fun single(sql: String): Long = db.query(SimpleSQLiteQuery(sql)).use { cursor ->
            check(cursor.moveToFirst())
            val value = cursor.getLong(0)
            check(!cursor.moveToNext())
            value
        }
        return single("SELECT COUNT(*) FROM item") to single("SELECT COUNT(*) FROM stock_record")
    }

    private suspend fun verify(db: AppDatabase, own: Own, returnedIds: Pair<Long, Long>? = null) {
        db.withTransaction {
            check(counts(db) == (1L to 1L))
            val item = checkNotNull(db.itemDao().findByNameSpec(own.name, "fixture"))
            check(item.id > 0L && item.name == own.name && item.spec == "fixture" &&
                item.unit == "piece" && item.quantity == own.qty && item.barcode == null &&
                item.deletedAt == null)
            check(db.itemDao().findByNameSpec(own.opposite, "fixture") == null)
            val records = db.recordDao().listByItem(item.id, 2)
            check(records.size == 1)
            val record = records.single()
            check(record.id > 0L && record.itemId == item.id && record.type == RecType.IN &&
                record.delta == own.qty && record.beforeQty == 0.0 && record.afterQty == own.qty)
            if (returnedIds != null) check(returnedIds == (item.id to record.id))
        }
    }

    private fun evidence(own: Own, phase: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(42, Bundle().apply {
            putString("coexistence_phase", phase)
            putString("coexistence_package", own.pkg)
            putInt("coexistence_uid", Process.myUid())
            putString("coexistence_data_dir", own.dir.path)
            putString("coexistence_provider", own.authority)
            putString("coexistence_zh", own.zh)
            putString("coexistence_en", own.en)
            putString("coexistence_result", "verified_one_own_item_one_own_in_movement")
        })
    }

    @Test fun seedOwnSyntheticInventory() = runBlocking {
        val own = guard()
        // Refuse before opening if this is not a fresh app's private DB.
        check(!own.dbPath.exists())
        val db = AppDatabase.get(own.context)
        db.withTransaction { check(counts(db) == (0L to 0L)) }
        val result = InventoryService(db).inbound(InboundInput(
            name = own.name, spec = "fixture", unit = "piece", qty = own.qty, categoryId = null
        ))
        check(result.quantityAfter == own.qty)
        verify(db, own, result.itemId to result.recordId)
        evidence(own, "seed")
    }

    @Test fun verifyOwnSyntheticInventory() = runBlocking {
        val own = guard()
        check(own.dbPath.isFile)
        verify(AppDatabase.get(own.context), own)
        evidence(own, "verify")
    }
}
