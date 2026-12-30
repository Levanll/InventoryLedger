package cn.levanll.inventory.domain

import android.os.Build
import android.content.pm.ApplicationInfo
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.CategoryRuleEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class InboundExpiryRoomTest {
    // Opt in on a fresh disposable API 34 Google emulator only:
    // gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.disposableEmulator=true
    private fun withTestRoom(test: suspend (AppDatabase, InventoryService) -> Unit) {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.FINGERPRINT.contains("sdk_gphone") &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "Run only on a fresh disposable API 34 Google Android emulator"
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            runBlocking { test(db, InventoryService(db)) }
        } finally {
            db.close()
        }
    }

    private fun input(categoryId: Long, productionDate: Long = 1_785_518_400_000L) =
        InboundInput(
            name = "Room fixtures only",
            spec = "synthetic lot",
            unit = "pack",
            qty = 3.0,
            categoryId = categoryId,
            barcode = "fixture-barcode",
            expiryEnabled = true,
            productionDate = productionDate,
            shelfLifeDays = 8
        )

    @Test
    fun mixedExpiryConflictDoesNotMutateRowsRecordsOrMemos() = withTestRoom { db, service ->
        val categories = db.categoryDao()
        val originalCategory = categories.insert(CategoryEntity(name = "Original", createdAt = 1L))
        val incomingCategory = categories.insert(CategoryEntity(name = "Incoming", createdAt = 1L))
        val original = input(originalCategory)
        val id = service.inbound(original).itemId
        val barcode = requireNotNull(original.barcode)
        db.barcodeDao().insert(BarcodeMemoEntity(barcode = barcode, name = original.name, updatedAt = 1))
        val token = "synthetic-token"
        categories.insertRule(CategoryRuleEntity(token = token, categoryId = originalCategory, updatedAt = 1))
        val beforeItem = requireNotNull(db.itemDao().getById(id))
        val beforeRecords = db.recordDao().listAllForExport()
        val beforeBarcode = requireNotNull(db.barcodeDao().get(barcode))
        val beforeRules = categories.findRulesByTokens(listOf(token))

        try {
            service.inbound(original.copy(existingItemId = id, categoryId = incomingCategory,
                shelfLifeDays = 9))
            fail("Mixed expiry must reject")
        } catch (error: AppException) {
            assertEquals(ErrCode.EXPIRY_BATCH_CONFLICT, error.code)
        }

        assertEquals(beforeItem, db.itemDao().getById(id))
        assertEquals(beforeRecords, db.recordDao().listAllForExport())
        assertEquals(original.unit, categories.getMemo(Constants.MEMO_LAST_UNIT))
        assertEquals(originalCategory.toString(), categories.getMemo(Constants.MEMO_LAST_CATEGORY))
        assertEquals(beforeBarcode, db.barcodeDao().get(barcode))
        assertEquals(beforeRules, categories.findRulesByTokens(listOf(token)))
    }

    @Test
    fun equalEffectiveDeadlineMergesAndKeepsExistingExpiryTuple() = withTestRoom { db, service ->
        val category = db.categoryDao().insert(CategoryEntity(name = "Original", createdAt = 1L))
        val original = input(category)
        val id = service.inbound(original).itemId
        val before = requireNotNull(db.itemDao().getById(id))
        // Identical dates keep this Room fixture timezone-independent. Pure tests
        // cover distinct stored tuples with an identical calculated deadline.
        val result = service.inbound(original.copy(existingItemId = id, qty = 2.0))
        val after = requireNotNull(db.itemDao().getById(id))
        assertEquals(id, result.itemId)
        assertEquals(5.0, after.quantity, 0.0)
        assertEquals(before.expiryEnabled, after.expiryEnabled)
        assertEquals(before.productionDate, after.productionDate)
        assertEquals(before.shelfLifeDays, after.shelfLifeDays)
        assertEquals(2, db.recordDao().listByItem(id, 10).size)
    }

    @Test
    fun zeroStockRefillCanClearOldExpiry() = withTestRoom { db, service ->
        val category = db.categoryDao().insert(CategoryEntity(name = "Original", createdAt = 1L))
        val original = input(category)
        val id = service.inbound(original).itemId
        val row = requireNotNull(db.itemDao().getById(id))
        db.itemDao().update(row.copy(quantity = 0.0))
        val result = service.inbound(original.copy(existingItemId = id,
            expiryEnabled = false, productionDate = null, shelfLifeDays = null))
        val after = requireNotNull(db.itemDao().getById(id))
        assertEquals(id, result.itemId)
        assertEquals(original.qty, after.quantity, 0.0)
        assertFalse(after.expiryEnabled)
        assertNull(after.productionDate)
        assertNull(after.shelfLifeDays)
    }
}
