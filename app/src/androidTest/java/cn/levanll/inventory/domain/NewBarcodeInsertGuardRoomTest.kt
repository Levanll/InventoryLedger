package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.ui.InboundUiState
import cn.levanll.inventory.ui.stageExitAppendMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Private synthetic in-memory Room only; never use the app DB singleton. */
class NewBarcodeInsertGuardRoomTest {
    private val at = 1760000000000L
    private val code = "QA-EXACT-OWNER"
    private val oldName = "Synthetic original"
    private val oldSpec = "old spec"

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

    private suspend fun seed(db: AppDatabase, quantity: Double = 2.0, deleted: Boolean = false): Long =
        db.withTransaction {
            val id = db.itemDao().insert(ItemEntity(name = oldName, spec = oldSpec, barcode = code,
                quantity = quantity, createdAt = at, updatedAt = at, deletedAt = if (deleted) at else null))
            db.barcodeDao().insert(BarcodeMemoEntity(barcode = code, name = oldName, spec = oldSpec, updatedAt = at))
            db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN,
                delta = 2.0, beforeQty = 0.0, afterQty = 2.0, createdAt = at))
            id
        }

    private fun input(raw: String? = code, allow: Boolean = false, name: String = "Synthetic new",
                      spec: String = "new spec", existing: Long? = null) =
        InboundInput(name = name, spec = spec, unit = "件", qty = 1.0, categoryId = null,
            barcode = raw, allowCreateSpec = allow, existingItemId = existing)

    private suspend fun snap(db: AppDatabase) = RecoveryCapture(db).capture("synthetic-new-barcode", at)

    private suspend fun reject(action: suspend () -> Unit) {
        try {
            action()
            fail("expected exact active barcode refusal")
        } catch (e: AppException) {
            assertEquals(ErrCode.BARCODE_ALREADY_LINKED, e.code)
        }
    }

    @Test fun newInsertRefusesExistingPositiveZeroNegativeEvenAllowCreateSpec() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val old = seed(db)
                    val service = InventoryService(db)
                    for (quantity in listOf(2.0, 0.0, -1.0)) {
                        db.withTransaction { db.itemDao().setQuantity(old, quantity, at) }
                        val before = snap(db)
                        for (allow in listOf(false, true)) {
                            reject { service.inbound(input(allow = allow)) }
                            assertArrayEquals(before, snap(db))
                        }
                    }
                }
            }
        }

    @Test fun multipleExistingOwnersRefuseNewButRawCaseAndWhitespaceAreNotAliases() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    seed(db)
                    db.withTransaction {
                        db.itemDao().insert(ItemEntity(name = "Synthetic second old", barcode = code,
                            quantity = 0.0, createdAt = at, updatedAt = at))
                    }
                    val service = InventoryService(db)
                    val before = snap(db)
                    reject { service.inbound(input(allow = true)) }
                    assertArrayEquals(before, snap(db))
                    val lower = service.inbound(input(raw = code.lowercase(), name = "Different raw case"))
                    val spaced = service.inbound(input(raw = " $code ", name = "Different raw whitespace"))
                    assertEquals(code.lowercase(), requireNotNull(db.itemDao().getById(lower.itemId)).barcode)
                    assertEquals(" $code ", requireNotNull(db.itemDao().getById(spaced.itemId)).barcode)
                }
            }
        }

    @Test fun deletedOnlyOwnerDoesNotBlockGenuineNewCodeAndNoCodeInsert() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val old = seed(db, deleted = true)
                    val service = InventoryService(db)
                    val memo = db.barcodeDao().get(code)
                    val history = db.recordDao().listByItem(old, 10)
                    val oldRow = RecoverySnapshotDecoderV1.decode(snap(db)).items.single { it.id == old }
                    val fresh = service.inbound(input())
                    assertNotEquals(old, fresh.itemId)
                    assertEquals(code, requireNotNull(db.itemDao().getById(fresh.itemId)).barcode)
                    assertNull(db.itemDao().getById(old))
                    assertEquals(oldRow, RecoverySnapshotDecoderV1.decode(snap(db)).items.single { it.id == old })
                    assertEquals(memo, db.barcodeDao().get(code))
                    assertEquals(history, db.recordDao().listByItem(old, 10))
                    val noCode = service.inbound(input(raw = null, name = "Barcode-less ordinary"))
                    assertNull(requireNotNull(db.itemDao().getById(noCode.itemId)).barcode)
                    val unowned = service.inbound(input(raw = "QA-NEW-CODE", name = "Unowned ordinary"))
                    assertEquals("QA-NEW-CODE", requireNotNull(db.itemDao().getById(unowned.itemId)).barcode)
                }
            }
        }

    @Test fun ordinaryAppendAndZeroStockRevivalDoNotCreateSecondOwner() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val old = seed(db)
                    val service = InventoryService(db)
                    val append = service.inbound(input(name = oldName, spec = oldSpec, existing = old))
                    assertEquals(old, append.itemId)
                    assertEquals(3.0, append.quantityAfter, 0.0)
                    db.withTransaction { db.itemDao().setQuantity(old, 0.0, at) }
                    val revive = service.inbound(input(name = oldName, spec = oldSpec))
                    assertEquals(old, revive.itemId)
                    assertEquals(1.0, revive.quantityAfter, 0.0)
                    assertEquals(code, requireNotNull(db.itemDao().getById(old)).barcode)
                    assertEquals(old, db.itemDao().findByBarcode(code)?.id)
                }
            }
        }

    @Test fun directCreateNewDraftPreservesOriginalAssociationOnChoiceCancelAndSave() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val old = seed(db)
                    val original = requireNotNull(db.itemDao().getById(old))
                    val memo = db.barcodeDao().get(code)
                    val history = db.recordDao().listByItem(old, 10)
                    val before = snap(db)
                    val displayed = InboundUiState(name = oldName, spec = oldSpec, qty = 3.0,
                        unit = "件", barcode = code, existingItemId = old, lowThresholdText = "2")
                    val separate = requireNotNull(stageExitAppendMode(displayed, displayed))
                    assertNull(separate.barcode)
                    assertNull(separate.existingItemId)
                    assertEquals(setOf(code), separate.blockedConflictBarcodes)
                    assertEquals(displayed.spec, separate.spec)
                    assertEquals(displayed.qty, separate.qty, 0.0)
                    assertArrayEquals(before, snap(db))
                    // Reset/cancel is just a fresh UI state; no DB service invocation.
                    assertTrue(InboundUiState().blockedConflictBarcodes.isEmpty())
                    assertArrayEquals(before, snap(db))
                    val service = InventoryService(db)
                    val saved = service.inbound(InboundInput(name = separate.name, spec = "different spec",
                        unit = separate.unit, qty = separate.qty, categoryId = separate.categoryId,
                        barcode = separate.barcode, lowThreshold = 2.0,
                        blockedConflictBarcodes = separate.blockedConflictBarcodes.toSet()))
                    assertNotEquals(old, saved.itemId)
                    val created = requireNotNull(db.itemDao().getById(saved.itemId))
                    assertNull(created.barcode)
                    assertEquals("different spec", created.spec)
                    assertEquals(3.0, created.quantity, 0.0)
                    assertEquals(original, db.itemDao().getById(old))
                    assertEquals(memo, db.barcodeDao().get(code))
                    assertEquals(history, db.recordDao().listByItem(old, 10))
                }
            }
        }

    @Test fun queuedNewInsertRechecksAfterCompetingWriterCommits() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val service = InventoryService(db)
                    coroutineScope {
                        val entered = CompletableDeferred<Unit>()
                        val release = CompletableDeferred<Unit>()
                        val writer = async {
                            db.withTransaction {
                                val id = db.itemDao().insert(ItemEntity(name = "Winner", barcode = code,
                                    quantity = 0.0, createdAt = at, updatedAt = at))
                                entered.complete(Unit)
                                release.await()
                                id
                            }
                        }
                        entered.await()
                        val loser = async(start = CoroutineStart.UNDISPATCHED) {
                            reject { service.inbound(input(allow = true)) }
                        }
                        try { assertFalse(loser.isCompleted) } finally { release.complete(Unit) }
                        val winnerId = writer.await()
                        val committed = snap(db)
                        loser.await()
                        assertArrayEquals(committed, snap(db))
                        assertEquals(winnerId, db.itemDao().findByBarcode(code)?.id)
                        assertNull(db.itemDao().findByNameSpec("Synthetic new", "new spec"))
                    }
                }
            }
        }
}
