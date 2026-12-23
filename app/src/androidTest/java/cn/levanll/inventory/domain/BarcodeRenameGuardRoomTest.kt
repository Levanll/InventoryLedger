package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteException
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Synthetic in-memory Room only; never open the installed app database. */
class BarcodeRenameGuardRoomTest {
    private val at = 1760000000000L
    private val code = "QA-RENAME-OWNER"
    private val oldName = "Synthetic original"
    private val newName = "Synthetic renamed"
    private val oldSpec = "actual spec"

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

    private suspend fun seed(db: AppDatabase, memo: Boolean = true): Long = db.withTransaction {
        val category = db.categoryDao().insert(CategoryEntity(name = "Actual category", createdAt = at))
        val id = db.itemDao().insert(ItemEntity(name = oldName, spec = oldSpec, barcode = code,
            categoryId = category, quantity = 2.0, createdAt = at, updatedAt = at))
        db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN,
            delta = 2.0, beforeQty = 0.0, afterQty = 2.0, createdAt = at))
        if (memo) db.barcodeDao().insert(BarcodeMemoEntity(barcode = code, name = "Stale memo",
            brand = "Synthetic brand", spec = "stale spec", categoryId = null,
            source = "net", updatedAt = at))
        id
    }

    private suspend fun snap(db: AppDatabase) = RecoveryCapture(db).capture("synthetic-barcode-rename", at)

    private suspend fun reject(action: suspend () -> Unit) {
        try {
            action()
            fail("expected exact source refusal")
        } catch (e: AppException) {
            assertEquals(ErrCode.BARCODE_RENAME_SOURCE_CHANGED, e.code)
        }
    }

    @Test fun soleOwnerRenameUpdatesActualPersistedSpecAndCategoryForExistingOrNewMemo() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                for (hadMemo in listOf(false, true)) withDb { db ->
                    val id = seed(db, hadMemo)
                    val original = requireNotNull(db.itemDao().getById(id))
                    val history = db.recordDao().listByItem(id, 10)
                    val before = RecoverySnapshotDecoderV1.decode(snap(db))
                    InventoryService(db).renameItemAndMemo(id, oldName, " $newName ", code)
                    val renamed = requireNotNull(db.itemDao().getById(id))
                    assertEquals(original.copy(name = newName, updatedAt = renamed.updatedAt), renamed)
                    val memo = requireNotNull(db.barcodeDao().get(code))
                    assertEquals(newName, memo.name)
                    assertEquals(original.spec, memo.spec)
                    assertEquals(original.categoryId, memo.categoryId)
                    assertNull(memo.brand)
                    assertEquals("local", memo.source)
                    assertEquals(if (hadMemo) 2 else 1, memo.hitCount)
                    assertEquals(history, db.recordDao().listByItem(id, 10))
                    val after = RecoverySnapshotDecoderV1.decode(snap(db))
                    assertEquals(before.categories, after.categories)
                    assertEquals(before.records, after.records)
                    assertEquals(before.rules, after.rules)
                    assertEquals(before.memos, after.memos)
                    assertEquals(1, after.items.size)
                    assertEquals(1, after.barcodes.size)
                }
            }
        }

    @Test fun missingDeletedChangedRawNameAndInvalidInputRefuseWithoutWrites() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val id = seed(db)
                    val service = InventoryService(db)
                    val initial = snap(db)
                    reject { service.renameItemAndMemo(999999L, oldName, newName, code) }
                    assertArrayEquals(initial, snap(db))
                    reject { service.renameItemAndMemo(id, oldName, newName, code.lowercase()) }
                    assertArrayEquals(initial, snap(db))
                    reject { service.renameItemAndMemo(id, oldName, newName, " $code ") }
                    assertArrayEquals(initial, snap(db))
                    reject { service.renameItemAndMemo(id, "Stale old name", newName, code) }
                    assertArrayEquals(initial, snap(db))
                    reject { service.renameItemAndMemo(id, oldName, " ", code) }
                    assertArrayEquals(initial, snap(db))
                    reject { service.renameItemAndMemo(id, oldName, oldName, code) }
                    assertArrayEquals(initial, snap(db))
                    db.withTransaction {
                        val row = requireNotNull(db.itemDao().getById(id))
                        db.itemDao().update(row.copy(barcode = "QA-OTHER-OWNER"))
                    }
                    val moved = snap(db)
                    reject { service.renameItemAndMemo(id, oldName, newName, code) }
                    assertArrayEquals(moved, snap(db))
                    db.withTransaction { db.itemDao().softDelete(id, at) }
                    val deleted = snap(db)
                    reject { service.renameItemAndMemo(id, oldName, newName, "QA-OTHER-OWNER") }
                    assertArrayEquals(deleted, snap(db))
                }
            }
        }

    @Test fun otherActiveExactOwnerIncludingZeroNegativeIsAmbiguousDeletedAndRawAliasesAreNot() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val id = seed(db)
                    val other = db.withTransaction {
                        db.itemDao().insert(ItemEntity(name = "Other", barcode = code, quantity = 0.0,
                            createdAt = at, updatedAt = at))
                    }
                    val service = InventoryService(db)
                    for (quantity in listOf(0.0, -1.0, 2.0)) {
                        db.withTransaction { db.itemDao().setQuantity(other, quantity, at) }
                        val before = snap(db)
                        reject { service.renameItemAndMemo(id, oldName, newName, code) }
                        assertArrayEquals(before, snap(db))
                    }
                    db.withTransaction {
                        db.itemDao().softDelete(other, at)
                        db.itemDao().insert(ItemEntity(name = "Other case", barcode = code.lowercase(),
                            quantity = 2.0, createdAt = at, updatedAt = at))
                        db.itemDao().insert(ItemEntity(name = "Other spacing", barcode = " $code ",
                            quantity = 0.0, createdAt = at, updatedAt = at))
                    }
                    service.renameItemAndMemo(id, oldName, newName, code)
                    assertEquals(newName, requireNotNull(db.itemDao().getById(id)).name)
                    assertEquals("Other case", db.itemDao().findByBarcode(code.lowercase())?.name)
                    assertEquals("Other spacing", db.itemDao().findByBarcode(" $code ")?.name)
                    assertNull(db.itemDao().getById(other))
                }
            }
        }

    @Test fun sameOwnerQuantityChangeAloneAllowsExplicitRename() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val id = seed(db)
                    db.withTransaction { db.itemDao().setQuantity(id, 0.0, at) }
                    val original = requireNotNull(db.itemDao().getById(id))
                    InventoryService(db).renameItemAndMemo(id, oldName, newName, code)
                    val renamed = requireNotNull(db.itemDao().getById(id))
                    assertEquals(original.copy(name = newName, updatedAt = renamed.updatedAt), renamed)
                    assertEquals(0.0, renamed.quantity, 0.0)
                }
            }
        }

    @Test fun syntheticMemoInsertOrUpdateFaultRollsBackExactRenameAndAllRows() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                for (hadMemo in listOf(false, true)) withDb { db ->
                    val id = seed(db, hadMemo)
                    val event = if (hadMemo) "UPDATE" else "INSERT"
                    // Fixed synthetic trigger in disposable in-memory DB only.
                    db.withTransaction {
                        db.openHelper.writableDatabase.execSQL(
                            "CREATE TRIGGER qa_reject_rename_memo BEFORE $event ON barcode_memo " +
                                "BEGIN SELECT RAISE(ABORT, 'qa synthetic memo failure'); END"
                        )
                    }
                    val before = snap(db)
                    try {
                        InventoryService(db).renameItemAndMemo(id, oldName, newName, code)
                        fail("expected synthetic memo write failure")
                    } catch (_: SQLiteException) {
                        // Room must roll back the earlier item rename too.
                    }
                    assertArrayEquals(before, snap(db))
                    assertEquals(oldName, requireNotNull(db.itemDao().getById(id)).name)
                }
            }
        }

    @Test fun queuedRenameRechecksCompetingOwnerAndNameChangesBeforeWrite() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                for (addOwner in listOf(false, true)) withDb { db ->
                    val id = seed(db)
                    val service = InventoryService(db)
                    coroutineScope {
                        val entered = CompletableDeferred<Unit>()
                        val release = CompletableDeferred<Unit>()
                        val writer = async {
                            db.withTransaction {
                                if (addOwner) {
                                    db.itemDao().insert(ItemEntity(name = "Winner owner", barcode = code,
                                        quantity = 0.0, createdAt = at, updatedAt = at))
                                } else {
                                    val row = requireNotNull(db.itemDao().getById(id))
                                    db.itemDao().update(row.copy(name = "Winner name"))
                                }
                                entered.complete(Unit)
                                release.await()
                            }
                        }
                        entered.await()
                        val loser = async(start = CoroutineStart.UNDISPATCHED) {
                            reject { service.renameItemAndMemo(id, oldName, newName, code) }
                        }
                        try { assertFalse(loser.isCompleted) } finally { release.complete(Unit) }
                        writer.await()
                        val committed = snap(db)
                        loser.await()
                        assertArrayEquals(committed, snap(db))
                        assertEquals(if (addOwner) oldName else "Winner name",
                            requireNotNull(db.itemDao().getById(id)).name)
                        assertEquals("Stale memo", db.barcodeDao().get(code)?.name)
                    }
                }
            }
        }
}
