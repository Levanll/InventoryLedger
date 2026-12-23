package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Synthetic in-memory statistics, including historical ADJUST distinct from COUNT. */
class PhysicalCountStatsRoomTest {
    @Test fun zeroNetAdjustmentsRemainVisibleAndDoNotBecomeInboundOrConsumption() = runBlocking(Dispatchers.IO) {
        withTimeout(30_000) {
            val inst = InstrumentationRegistry.getInstrumentation()
            check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
                Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
                Build.MODEL == "sdk_gphone64_x86_64" &&
                Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
                inst.targetContext.packageName == "cn.levanll.inventory.next" &&
                (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            val db = Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
            try {
                db.openHelper.writableDatabase
                val ym = YearMonth(2026, 7)
                val at = ym.startMillis() + 1000
                val id = db.withTransaction {
                    val item = db.itemDao().insert(ItemEntity(
                        name = "Synthetic correction stats", unit = "件", quantity = 4.0,
                        createdAt = at, updatedAt = at + 2
                    ))
                    db.recordDao().insert(StockRecordEntity(itemId = item, type = RecType.IN,
                        delta = 5.0, beforeQty = 0.0, afterQty = 5.0, reason = "MANUAL", createdAt = at))
                    db.recordDao().insert(StockRecordEntity(itemId = item, type = RecType.OUT,
                        delta = -2.0, beforeQty = 5.0, afterQty = 3.0, reason = "MANUAL", createdAt = at + 1))
                    db.recordDao().insert(StockRecordEntity(itemId = item, type = RecType.ADJUST,
                        delta = 1.0, beforeQty = 3.0, afterQty = 4.0, note = "Synthetic old adjustment", createdAt = at + 2))
                    item
                }
                val count = PhysicalCountService(db) { at + 3 }
                val ready = (count.preview(id) as CountPreviewResult.Ready).preview
                val saved = count.confirm(ready, 300L) as CountApplyResult.Saved
                val svc = StatsService(db)
                val month = svc.monthlyInventory(ym).single()
                assertEquals(5.0, month.inQty, 0.0)
                assertEquals(2.0, month.outQty, 0.0)
                assertEquals(0.0, month.adjustQty, 0.0)
                assertEquals(2, month.adjustCount)
                assertEquals(3.0, month.netDelta, 0.0)
                assertEquals(3.0, month.endQty, 0.0)
                assertEquals(4, month.recordCount)
                val out = svc.monthlyConsumption(ym).single()
                assertEquals(2.0, out.outQty, 0.0)
                assertEquals(1, out.recordCount)
                assertEquals(0, out.adjustCount)
                val overview = svc.overview(ym)
                assertEquals(1, overview.inCount)
                assertEquals(1, overview.outCount)
                val details = svc.detailOfItem(id, ym)
                val older = details.single { it.note == "Synthetic old adjustment" }
                assertNull(older.reason)
                assertEquals(RecType.ADJUST, older.type)
                val correction = details.single { it.id == saved.recordId }
                assertEquals(PhysicalCountAudit.REASON, correction.reason)
                assertEquals(RecType.ADJUST, correction.type)
                assertEquals(4.0, correction.beforeQty, 0.0)
                assertEquals(3.0, correction.afterQty, 0.0)
                assertEquals(PhysicalCountAudit.NOTE, correction.note)
                assertEquals(correction, svc.detailOfMonth(ym).single { it.id == saved.recordId })
            } finally { db.close() }
        }
    }
}
