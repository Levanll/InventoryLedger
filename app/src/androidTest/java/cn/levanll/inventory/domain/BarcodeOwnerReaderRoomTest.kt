package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic in-memory Room on a disposable API 34 debug emulator. */
class BarcodeOwnerReaderRoomTest {
    private val at = 1760000000000L
    private val code = "QA-owner"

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

    private fun item(raw: String? = code, name: String = "Owner", quantity: Double = 1.0,
                     categoryId: Long? = null, deletedAt: Long? = null) =
        ItemEntity(name = name, spec = "Owner spec", unit = "件", barcode = raw,
            categoryId = categoryId, quantity = quantity, createdAt = at, updatedAt = at, deletedAt = deletedAt)

    private suspend fun snapshot(db: AppDatabase) = RecoveryCapture(db).capture("synthetic-owner", at)

    @Test fun soleActiveOwnerWinsOverConflictingMemoIncludingZeroAndNegativeStock() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val cat = db.withTransaction {
                        db.categoryDao().insert(CategoryEntity(name = "Actual category", createdAt = at))
                    }
                    val id = db.withTransaction {
                        db.barcodeDao().insert(BarcodeMemoEntity(barcode = code, name = "Stale memo",
                            spec = "Stale spec", categoryId = null, updatedAt = at))
                        db.itemDao().insert(item(categoryId = cat))
                    }
                    val reader = BarcodeOwnerReader(db)
                    for (quantity in listOf(1.0, 0.0, -2.0)) {
                        db.withTransaction { db.itemDao().setQuantity(id, quantity, at) }
                        val before = snapshot(db)
                        val result = reader.observe(code) as BarcodeOwnerObservation.SoleOwner
                        assertEquals(id, result.item.id)
                        assertEquals("Owner", result.item.name)
                        assertEquals("Owner spec", result.item.spec)
                        assertEquals("件", result.item.unit)
                        assertEquals(cat, result.item.categoryId)
                        assertEquals(quantity, result.item.quantity, 0.0)
                        assertEquals(BarcodeCategoryPath.Resolved(listOf("Actual category")), result.path)
                        assertArrayEquals(before, snapshot(db))
                    }
                }
            }
        }

    @Test fun duplicateActiveRowsAreAmbiguousAndDeletedRowsAreExcluded() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val ids = db.withTransaction {
                        db.barcodeDao().insert(BarcodeMemoEntity(barcode = code, name = "Ignored", updatedAt = at))
                        listOf(db.itemDao().insert(item(name = "First", quantity = 0.0)),
                            db.itemDao().insert(item(name = "Second", quantity = -1.0, deletedAt = at)),
                            db.itemDao().insert(item(name = "Third", quantity = 3.0, deletedAt = at)))
                    }
                    val reader = BarcodeOwnerReader(db)
                    assertEquals(ids[0], (reader.observe(code) as BarcodeOwnerObservation.SoleOwner).item.id)
                    db.withTransaction { db.itemDao().restore(ids[1], at) }
                    val before = snapshot(db)
                    assertSame(BarcodeOwnerObservation.Ambiguous, reader.observe(code))
                    assertArrayEquals(before, snapshot(db))
                    db.withTransaction { db.itemDao().restore(ids[2], at) }
                    assertSame(BarcodeOwnerObservation.Ambiguous, reader.observe(code))
                    db.withTransaction {
                        db.itemDao().softDelete(ids[0], at)
                        db.itemDao().softDelete(ids[1], at)
                    }
                    assertEquals(ids[2], (reader.observe(code) as BarcodeOwnerObservation.SoleOwner).item.id)
                    db.withTransaction { db.itemDao().softDelete(ids[2], at) }
                    val noOwner = reader.observe(code) as BarcodeOwnerObservation.NoOwner
                    assertEquals("Ignored", (noOwner.memo as BarcodeMemoHint.Hint).name)
                }
            }
        }

    @Test fun rawBinaryEqualityDoesNotTrimOrNormalizeAndMemoIsOnlyHint() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val id = db.withTransaction {
                        db.barcodeDao().insert(BarcodeMemoEntity(barcode = code, name = "Memo",
                            brand = "Synthetic", spec = "", updatedAt = at))
                        db.itemDao().insert(item(raw = "é", name = "Composed"))
                        db.itemDao().insert(item(raw = " $code "))
                    }
                    val before = snapshot(db)
                    val reader = BarcodeOwnerReader(db)
                    val hint = (reader.observe(code) as BarcodeOwnerObservation.NoOwner).memo as BarcodeMemoHint.Hint
                    assertEquals("Memo", hint.name)
                    assertEquals("Synthetic", hint.brand)
                    assertEquals("", hint.spec)
                    assertSame(BarcodeCategoryPath.None, hint.path)
                    assertEquals(id, (reader.observe(" $code ") as BarcodeOwnerObservation.SoleOwner).item.id)
                    assertEquals(BarcodeOwnerObservation.NoOwner(BarcodeMemoHint.None), reader.observe("QA-OWNER"))
                    assertEquals(BarcodeOwnerObservation.NoOwner(BarcodeMemoHint.None), reader.observe("unknown"))
                    assertEquals("Composed", (reader.observe("é") as BarcodeOwnerObservation.SoleOwner).item.name)
                    assertEquals(BarcodeOwnerObservation.NoOwner(BarcodeMemoHint.None), reader.observe("e\u0301"))
                    assertSame(BarcodeOwnerObservation.InvalidInput, reader.observe(""))
                    assertSame(BarcodeOwnerObservation.InvalidInput, reader.observe("   "))
                    assertSame(BarcodeOwnerObservation.InvalidInput, reader.observe("bad\u0000code"))
                    assertSame(BarcodeOwnerObservation.InvalidInput, reader.observe("x".repeat(4097)))
                    assertArrayEquals(before, snapshot(db))
                }
            }
        }

    @Test fun categoryPathIsBoundedAndReportsMissingCycleDepthAndMalformed() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val ids = db.withTransaction {
                        val root = db.categoryDao().insert(CategoryEntity(name = "Root", createdAt = at))
                        val child = db.categoryDao().insert(CategoryEntity(name = "Child", parentId = root, depth = 2, createdAt = at))
                        val leaf = db.categoryDao().insert(CategoryEntity(name = "Leaf", parentId = child, depth = 3, createdAt = at))
                        val id = db.itemDao().insert(item(categoryId = leaf))
                        listOf(root, child, leaf, id)
                    }
                    val reader = BarcodeOwnerReader(db)
                    suspend fun path() = (reader.observe(code) as BarcodeOwnerObservation.SoleOwner).path
                    assertEquals(BarcodeCategoryPath.Resolved(listOf("Root", "Child", "Leaf")), path())
                    val original = requireNotNull(db.categoryDao().getById(ids[0]))
                    db.withTransaction { db.categoryDao().update(original.copy(parentId = 999999L)) }
                    // The fourth traversal is out of bound; the helper does not
                    // query whether that fourth parent exists.
                    assertEquals(BarcodeCategoryPath.Unavailable(BarcodeCategoryPath.Problem.DEPTH), path())
                    db.withTransaction { db.categoryDao().update(original.copy(parentId = ids[2])) }
                    assertEquals(BarcodeCategoryPath.Unavailable(BarcodeCategoryPath.Problem.CYCLE), path())
                    db.withTransaction { db.categoryDao().update(original.copy(depth = 2)) }
                    assertEquals(BarcodeCategoryPath.Unavailable(BarcodeCategoryPath.Problem.DEPTH), path())
                    db.withTransaction { db.categoryDao().update(original.copy(name = "")) }
                    assertEquals(BarcodeCategoryPath.Unavailable(BarcodeCategoryPath.Problem.MALFORMED), path())
                    db.withTransaction {
                        db.categoryDao().update(original)
                        val item = requireNotNull(db.itemDao().getById(ids[3]))
                        db.itemDao().update(item.copy(categoryId = 999999L))
                    }
                    assertEquals(BarcodeCategoryPath.Unavailable(BarcodeCategoryPath.Problem.MISSING), path())
                    val before = snapshot(db)
                    assertEquals(BarcodeCategoryPath.Unavailable(BarcodeCategoryPath.Problem.MISSING), path())
                    assertArrayEquals(before, snapshot(db))
                }
            }
        }

    @Test fun malformedOwnerCountsTowardAmbiguityAndMalformedMemoDoesNotBecomeHint() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val invalid = db.withTransaction {
                        db.barcodeDao().insert(BarcodeMemoEntity(barcode = "other", name = "Memo",
                            brand = "x".repeat(4097), updatedAt = at))
                        db.itemDao().insert(item(name = "x".repeat(4097)))
                    }
                    val reader = BarcodeOwnerReader(db)
                    assertSame(BarcodeOwnerObservation.MalformedOwner, reader.observe(code))
                    assertSame(BarcodeMemoHint.Malformed, (reader.observe("other") as BarcodeOwnerObservation.NoOwner).memo)
                    db.withTransaction { db.itemDao().insert(item(name = "Valid")) }
                    assertSame(BarcodeOwnerObservation.Ambiguous, reader.observe(code))
                    assertEquals(4097, requireNotNull(db.itemDao().getById(invalid)).name.length)
                    assertEquals(4097, requireNotNull(db.barcodeDao().get("other")).brand?.length)
                    val malformedQuantity = db.withTransaction {
                        val id = db.itemDao().insert(item(raw = "bad-quantity"))
                        db.openHelper.writableDatabase.execSQL("UPDATE item SET quantity='not-a-number' WHERE id=?", arrayOf(id))
                        id
                    }
                    assertSame(BarcodeOwnerObservation.MalformedOwner, reader.observe("bad-quantity"))
                    db.withTransaction {
                        db.openHelper.writableDatabase.execSQL("UPDATE item SET quantity=0, expiry_enabled=2 WHERE id=?", arrayOf(malformedQuantity))
                    }
                    assertSame(BarcodeOwnerObservation.MalformedOwner, reader.observe("bad-quantity"))
                }
            }
        }

    @Test fun oversizedWrongTypedNumericStorageIsRejectedWithoutChangingRows() =
        runBlocking(Dispatchers.IO) {
            withTimeout(45_000) {
                withDb { db ->
                    val ids = db.withTransaction {
                        val category = db.categoryDao().insert(CategoryEntity(name = "Category", createdAt = at))
                        val owner = db.itemDao().insert(item(categoryId = category))
                        val memo = db.barcodeDao().insert(BarcodeMemoEntity(barcode = "memo-only",
                            name = "Memo", categoryId = category, updatedAt = at))
                        listOf(category, owner, memo)
                    }
                    val before = snapshot(db)
                    val reader = BarcodeOwnerReader(db)
                    // All identifiers below are fixed synthetic test constants.
                    // The bad values exceed the helper's 4096-byte projection cap.
                    data class Field(val table: String, val column: String, val id: Long, val original: Any?)
                    val fields = listOf(
                        Field("item", "category_id", ids[1], ids[0]),
                        Field("item", "quantity", ids[1], 1.0),
                        Field("item", "expiry_enabled", ids[1], 0L),
                        Field("item", "production_date", ids[1], null),
                        Field("item", "shelf_life_days", ids[1], null),
                        Field("item", "created_at", ids[1], at),
                        Field("barcode_memo", "category_id", ids[2], ids[0]),
                        Field("category", "depth", ids[0], 1L),
                        Field("category", "parent_id", ids[0], null)
                    )
                    val payloads: List<Pair<Any, String>> = listOf(
                        ("x".repeat(8192) as Any) to "text",
                        (ByteArray(8192) { 0x41 } as Any) to "blob"
                    )
                    for (field in fields) for ((payload, storageType) in payloads) {
                        val update = "UPDATE ${field.table} SET ${field.column}=? WHERE id=?"
                        db.withTransaction {
                            db.openHelper.writableDatabase.execSQL(update, arrayOf(payload, field.id))
                        }
                        when (field.table) {
                            "item" -> assertSame(BarcodeOwnerObservation.MalformedOwner, reader.observe(code))
                            "barcode_memo" -> assertSame(BarcodeMemoHint.Malformed,
                                (reader.observe("memo-only") as BarcodeOwnerObservation.NoOwner).memo)
                            "category" -> assertEquals(BarcodeCategoryPath.Unavailable(BarcodeCategoryPath.Problem.MALFORMED),
                                (reader.observe(code) as BarcodeOwnerObservation.SoleOwner).path)
                        }
                        // Check type, exact length and equality within SQLite,
                        // not by projecting or logging the malformed payload.
                        db.withTransaction {
                            db.openHelper.readableDatabase.query(
                                "SELECT typeof(${field.column}), length(CAST(${field.column} AS BLOB)), " +
                                    "${field.column}=? FROM ${field.table} WHERE id=?", arrayOf(payload, field.id)
                            ).use { c ->
                                assertTrue(c.moveToFirst())
                                assertEquals(storageType, c.getString(0))
                                assertEquals(8192L, c.getLong(1))
                                assertEquals(1L, c.getLong(2))
                                assertFalse(c.moveToNext())
                            }
                            db.openHelper.writableDatabase.execSQL(update, arrayOf(field.original, field.id))
                        }
                        // After restoring only our deliberate synthetic anomaly,
                        // every ordinary value in all six tables and sequences
                        // must be identical to the pre-observation baseline.
                        assertArrayEquals(before, snapshot(db))
                    }
                }
            }
        }

    @Test fun waitingReaderObservesCompleteWriterCommitNotMixedOwnerAndCategory() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val ids = db.withTransaction {
                        val cat = db.categoryDao().insert(CategoryEntity(name = "Before category", createdAt = at))
                        val id = db.itemDao().insert(item(name = "Before owner", categoryId = cat))
                        listOf(cat, id)
                    }
                    coroutineScope {
                        val writerEntered = CompletableDeferred<Unit>()
                        val release = CompletableDeferred<Unit>()
                        val writer = async {
                            db.withTransaction {
                                val original = requireNotNull(db.itemDao().getById(ids[1]))
                                db.itemDao().update(original.copy(name = "After owner"))
                                writerEntered.complete(Unit)
                                release.await()
                                db.categoryDao().rename(ids[0], "After category")
                            }
                        }
                        writerEntered.await()
                        val reader = async(start = CoroutineStart.UNDISPATCHED) { BarcodeOwnerReader(db).observe(code) }
                        try { assertFalse(reader.isCompleted) } finally { release.complete(Unit) }
                        writer.await()
                        val result = reader.await() as BarcodeOwnerObservation.SoleOwner
                        assertEquals("After owner", result.item.name)
                        assertEquals(BarcodeCategoryPath.Resolved(listOf("After category")), result.path)
                    }
                }
            }
        }

    @Test fun nestedReadAcrossDispatcherCannotExposeUncommittedOwnerAndRollsBack() =
        runBlocking(Dispatchers.IO) {
            withTimeout(30_000) {
                withDb { db ->
                    val id = db.withTransaction { db.itemDao().insert(item()) }
                    val before = snapshot(db)
                    try {
                        db.withTransaction {
                            val row = requireNotNull(db.itemDao().getById(id))
                            db.itemDao().update(row.copy(name = "Uncommitted"))
                            withContext(Dispatchers.Default) { BarcodeOwnerReader(db).observe(code) }
                            fail("nested observation escaped")
                        }
                    } catch (e: IllegalStateException) {
                        assertEquals("barcode_owner_nested_transaction", e.message)
                    }
                    assertArrayEquals(before, snapshot(db))
                    assertEquals("Owner", (BarcodeOwnerReader(db).observe(code) as BarcodeOwnerObservation.SoleOwner).item.name)
                }
            }
        }
}
