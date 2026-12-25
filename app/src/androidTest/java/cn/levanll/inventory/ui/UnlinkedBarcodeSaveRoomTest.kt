package cn.levanll.inventory.ui

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.AppException
import cn.levanll.inventory.domain.ErrCode
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Private synthetic in-memory Room only; no AppDatabase.get or user file. */
class UnlinkedBarcodeSaveRoomTest {
    private val barcode = "QA-OLD-LINK"
    private val oldName = "Synthetic old item"
    private val newName = "Synthetic new item"
    private val time = 1760000000000L

    private suspend fun withDb(test: suspend (AppDatabase) -> Unit) {
        val inst = InstrumentationRegistry.getInstrumentation()
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.VERSION.SDK_INT == 34 &&
            inst.targetContext.packageName == "cn.levanll.inventory.next" &&
            (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
        try {
            db.openHelper.writableDatabase
            test(db)
        } finally { db.close() }
    }

    private suspend fun seed(db: AppDatabase): Long = db.withTransaction {
        val id = db.itemDao().insert(ItemEntity(name = oldName, spec = "old spec",
            barcode = barcode, quantity = 2.0, createdAt = time, updatedAt = time))
        db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN, delta = 2.0,
            beforeQty = 0.0, afterQty = 2.0, createdAt = time))
        db.barcodeDao().insert(BarcodeMemoEntity(barcode = barcode, name = oldName,
            spec = "old spec", updatedAt = time))
        id
    }

    private fun draft(oldId: Long): InboundUiState {
        val c = BarcodeConflictState(barcode, oldName, newName, oldId)
        val current = InboundUiState(name = newName, spec = "new spec", qty = 2.5,
            unit = "克", barcode = barcode, existingItemId = oldId,
            lowThresholdText = "3.5", nameConflict = c)
        return requireNotNull(stageUnlinkedBarcodeDraft(current, c))
    }

    private fun input(s: InboundUiState): InboundInput {
        check(!blocksConflictBarcode(s, s.barcode))
        return InboundInput(name = s.name, spec = s.spec, unit = s.unit, qty = s.qty,
            categoryId = s.categoryId, barcode = s.barcode,
            lowThreshold = requireNotNull(parseLowThresholdDraft(s.lowThresholdText)),
            existingItemId = s.existingItemId, expiryEnabled = s.expiryEnabled,
            productionDate = s.productionDate, shelfLifeDays = s.shelfLifeDays,
            blockedConflictBarcodes = s.blockedConflictBarcodes.toSet())
    }

    private suspend fun snapshot(db: AppDatabase) = RecoveryCapture(db).capture("synthetic-unlinked", time)

    @Test fun choosingAndCancellingDraftLeaveAllRowsAndSequencesUnchanged() = runBlocking(Dispatchers.IO) {
        withTimeout(30_000) {
            withDb { db ->
                val old = seed(db)
                val before = snapshot(db)
                val newDraft = draft(old)
                assertNull(newDraft.barcode)
                assertNull(newDraft.existingItemId)
                assertTrue(blocksConflictBarcode(newDraft, barcode))
                assertArrayEquals(before, snapshot(db))
                // Cancelling/resetting the form does not call any write service.
                assertFalse(blocksConflictBarcode(InboundUiState(), barcode))
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    @Test fun normalSaveOfUnlinkedNewItemKeepsOriginalBarcodeMemoAndHistory() = runBlocking(Dispatchers.IO) {
        withTimeout(30_000) {
            withDb { db ->
                val old = seed(db)
                val original = requireNotNull(db.itemDao().getById(old))
                val memo = requireNotNull(db.barcodeDao().get(barcode))
                val history = db.recordDao().listByItem(old, 10)
                val s = draft(old)
                val result = InventoryService(db).inbound(input(s))
                assertNotEquals(old, result.itemId)
                val created = requireNotNull(db.itemDao().getById(result.itemId))
                assertEquals(newName, created.name)
                assertEquals("new spec", created.spec)
                assertEquals("克", created.unit)
                assertEquals(2.5, created.quantity, 0.0)
                assertEquals(3.5, created.lowThreshold, 0.0)
                assertNull(created.barcode)
                assertEquals(original, db.itemDao().getById(old))
                assertEquals(old, db.itemDao().findByBarcode(barcode)?.id)
                assertEquals(memo, db.barcodeDao().get(barcode))
                assertEquals(history, db.recordDao().listByItem(old, 10))
                assertEquals(listOf(result.recordId), db.recordDao().listByItem(result.itemId, 10).map { it.id })
            }
        }
    }

    @Test fun failedNewSaveDoesNotDetachOrModifyOriginalLink() = runBlocking(Dispatchers.IO) {
        withTimeout(30_000) {
            withDb { db ->
                val old = seed(db)
                db.withTransaction {
                    db.itemDao().insert(ItemEntity(name = newName, spec = "new spec",
                        quantity = 1.0, createdAt = time, updatedAt = time))
                }
                val before = snapshot(db)
                val s = draft(old)
                try {
                    InventoryService(db).inbound(input(s))
                    fail("expected duplicate item failure")
                } catch (e: AppException) {
                    assertEquals(ErrCode.DUPLICATE_ITEM, e.code)
                }
                assertArrayEquals(before, snapshot(db))
                assertEquals(old, db.itemDao().findByBarcode(barcode)?.id)
            }
        }
    }

    private suspend fun rejectUnlinkedConflict(action: suspend () -> Unit) {
        try {
            action()
            fail("expected declined-barcode conflict")
        } catch (e: AppException) {
            assertEquals(ErrCode.UNLINKED_DRAFT_CONFLICT, e.code)
        }
    }

    @Test fun blockedZeroStockDuplicateCannotBeSilentlyRevived() = runBlocking(Dispatchers.IO) {
        withTimeout(30_000) {
            withDb { db ->
                val old = seed(db)
                val service = InventoryService(db)
                assertEquals(0.0, service.adjustQuantity(old, -2.0), 0.0)
                // The user changed the unlinked draft name/spec back to an
                // existing zero-stock row. Its live barcode must still block.
                val changed = draft(old).copy(name = oldName, spec = "old spec")
                val before = snapshot(db)
                rejectUnlinkedConflict { service.inbound(input(changed)) }
                assertArrayEquals(before, snapshot(db))
                assertEquals(0.0, requireNotNull(db.itemDao().getById(old)).quantity, 0.0)
                assertEquals(barcode, requireNotNull(db.itemDao().getById(old)).barcode)
            }
        }
    }

    @Test fun blockedPositiveDuplicateAndExplicitAppendByOldIdRefuseWithoutWriting() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val old = seed(db)
                    val service = InventoryService(db)
                    val changed = draft(old).copy(name = oldName, spec = "old spec")
                    val before = snapshot(db)
                    // No silent duplicate prompt leading to a blocked owner.
                    rejectUnlinkedConflict { service.inbound(input(changed)) }
                    assertArrayEquals(before, snapshot(db))
                    // Explicit append from a stale duplicate dialog must also
                    // validate the actual current row inside the transaction.
                    rejectUnlinkedConflict { service.inbound(input(changed).copy(existingItemId = old)) }
                    assertArrayEquals(before, snapshot(db))
                    // Defensive input guard cannot be bypassed with a raw
                    // submitted barcode while the draft still blocks it.
                    rejectUnlinkedConflict { service.inbound(input(changed).copy(barcode = barcode)) }
                    assertArrayEquals(before, snapshot(db))
                }
            }
        }

    @Test fun ordinaryUnblockedPositiveAndZeroDuplicatesKeepNormalBehavior() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val old = seed(db)
                    val service = InventoryService(db)
                    val ordinary = db.withTransaction {
                        db.itemDao().insert(ItemEntity(name = newName, spec = "new spec", unit = "克",
                            barcode = "QA-OTHER", quantity = 1.0, createdAt = time, updatedAt = time))
                    }
                    val s = input(draft(old))
                    val before = snapshot(db)
                    try {
                        service.inbound(s)
                        fail("expected ordinary positive duplicate")
                    } catch (e: AppException) {
                        assertEquals(ErrCode.DUPLICATE_ITEM, e.code)
                    }
                    assertArrayEquals(before, snapshot(db))
                    val appended = service.inbound(s.copy(existingItemId = ordinary))
                    assertEquals(ordinary, appended.itemId)
                    assertEquals(3.5, appended.quantityAfter, 0.0)
                    assertEquals("QA-OTHER", requireNotNull(db.itemDao().getById(ordinary)).barcode)
                    assertEquals(0.0, service.adjustQuantity(ordinary, -3.5), 0.0)
                    val revived = service.inbound(s)
                    assertEquals(ordinary, revived.itemId)
                    assertEquals(2.5, revived.quantityAfter, 0.0)
                    assertEquals("QA-OTHER", requireNotNull(db.itemDao().getById(ordinary)).barcode)
                    // The declined original row remains unchanged.
                    assertEquals(2.0, requireNotNull(db.itemDao().getById(old)).quantity, 0.0)
                    assertEquals(barcode, requireNotNull(db.itemDao().getById(old)).barcode)
                }
            }
        }

    @Test fun freshFormWithNoBlockedCodesCanAppendToOriginalNormally() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val old = seed(db)
                    val result = InventoryService(db).inbound(InboundInput(
                        name = oldName, spec = "old spec", unit = "件", qty = 1.0,
                        categoryId = null, barcode = barcode, existingItemId = old
                    ))
                    assertEquals(old, result.itemId)
                    assertEquals(3.0, result.quantityAfter, 0.0)
                    assertEquals(barcode, requireNotNull(db.itemDao().getById(old)).barcode)
                }
            }
        }
}
