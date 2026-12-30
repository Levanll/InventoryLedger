package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RestoreUsedUpRoomTest {
    private fun withTestRoom(test: suspend (AppDatabase, InventoryService) -> Unit) {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator with a debug APK"
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            runBlocking { test(db, InventoryService(db)) }
        } finally {
            db.close()
        }
    }

    private suspend fun seedUsedUp(service: InventoryService): Long {
        val id = service.inbound(InboundInput(
            name = "Synthetic used-up stock", spec = "test only", unit = "件", qty = 1.0, categoryId = null
        )).itemId
        assertEquals(0.0, service.adjustQuantity(id, -1.0), 0.0)
        return id
    }

    @Test
    fun concurrentRestoreRequestsWriteOnlyOneMovementAndOneUnit() = withTestRoom { db, service ->
        val id = seedUsedUp(service)
        val recordsBefore = db.recordDao().listByItem(id, 10)
        val outcomes = coroutineScope {
            val start = CompletableDeferred<Unit>()
            val restores = List(2) {
                async(Dispatchers.IO) {
                    start.await()
                    service.restoreUsedUp(id, 1.0)
                }
            }
            start.complete(Unit)
            restores.awaitAll()
        }

        assertEquals(1, outcomes.count { it })
        assertEquals(1, outcomes.count { !it })
        val current = requireNotNull(db.itemDao().getById(id))
        val recordsAfter = db.recordDao().listByItem(id, 10)
        assertEquals(1.0, current.quantity, 0.0)
        assertEquals(recordsBefore, recordsAfter.drop(1))
        val restored = recordsAfter.first()
        assertEquals(RecType.IN, restored.type)
        assertEquals(1.0, restored.delta, 0.0)
        assertEquals(0.0, restored.beforeQty, 0.0)
        assertEquals(1.0, restored.afterQty, 0.0)
        assertFalse(service.restoreUsedUp(id, 9.0))
        assertEquals(current, db.itemDao().getById(id))
        assertEquals(recordsAfter, db.recordDao().listByItem(id, 10))
    }

    @Test
    fun negativeLegacyRowStillUsesExistingUsedUpSemantics() = withTestRoom { db, service ->
        val id = db.itemDao().insert(ItemEntity(
            name = "Synthetic legacy negative stock", quantity = -1.0, createdAt = 0, updatedAt = 0
        ))
        assertEquals(id, service.listUsedUp("", null).single().id)
        assertTrue(service.restoreUsedUp(id, 2.0))
        assertEquals(1.0, requireNotNull(db.itemDao().getById(id)).quantity, 0.0)
        val record = db.recordDao().listByItem(id, 10).single()
        assertEquals(-1.0, record.beforeQty, 0.0)
        assertEquals(1.0, record.afterQty, 0.0)
        assertEquals(2.0, record.delta, 0.0)
    }

    @Test
    fun deletedAndMissingRowsStillRejectWithoutWritingMovements() = withTestRoom { db, service ->
        val id = seedUsedUp(service)
        service.deleteZeroItem(id)
        val recordsBefore = db.recordDao().listByItem(id, 10)

        for (absent in listOf(id, Long.MAX_VALUE)) {
            try {
                service.restoreUsedUp(absent, 1.0)
                fail("Deleted or missing items must still reject restore")
            } catch (error: AppException) {
                assertEquals(ErrCode.ITEM_NOT_FOUND, error.code)
            }
        }
        assertNull(db.itemDao().getById(id))
        assertEquals(recordsBefore, db.recordDao().listByItem(id, 10))
        assertTrue(db.recordDao().listByItem(Long.MAX_VALUE, 10).isEmpty())
    }
}
