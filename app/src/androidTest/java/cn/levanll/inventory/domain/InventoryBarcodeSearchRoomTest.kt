package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Synthetic in-memory Room only. No lookup, memo hit, camera, or stock operation. */
class InventoryBarcodeSearchRoomTest {
    private val at = 1760000000000L

    private suspend fun withDb(test: suspend (AppDatabase, InventoryService) -> Unit) {
        val inst = InstrumentationRegistry.getInstrumentation()
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.FINGERPRINT.contains("sdk_gphone") && Build.VERSION.SDK_INT == 34 &&
            inst.targetContext.packageName == "cn.levanll.inventory.next" &&
            (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
        try {
            db.openHelper.writableDatabase
            test(db, InventoryService(db))
        } finally { db.close() }
    }

    private fun item(name: String, code: String? = null, spec: String = "", qty: Double = 1.0,
                     category: Long? = null, updated: Long = at, deleted: Boolean = false) =
        ItemEntity(name = name, spec = spec, barcode = code, quantity = qty, categoryId = category,
            createdAt = at, updatedAt = updated, deletedAt = if (deleted) at else null)

    private suspend fun snapshot(db: AppDatabase) = RecoveryCapture(db).capture("synthetic-barcode-search", at)

    @Test fun exactItemCodesRemainDistinctAcrossStockAndCategoryScopes() = runBlocking(Dispatchers.IO) {
        withTimeout(30_000) {
            withDb { db, service ->
                val dao = db.itemDao()
                val cats = db.categoryDao()
                val root = cats.insert(CategoryEntity(name = "Synthetic Alpha", sort = 10, createdAt = at))
                val leaf = cats.insert(CategoryEntity(name = "Synthetic Leaf", parentId = root,
                    depth = 2, sort = 10, createdAt = at))
                val other = cats.insert(CategoryEntity(name = "Synthetic Beta", sort = 20, createdAt = at))
                val first = dao.insert(item("First", "00123", category = leaf, updated = at + 2))
                val second = dao.insert(item("Second", "00123", category = leaf, updated = at + 1))
                val third = dao.insert(item("Third", "00123", category = other))
                val used = dao.insert(item("Used", "00123", qty = 0.0, category = leaf))
                val legacy = dao.insert(item("Legacy", "00123", qty = -1.0, category = other))
                dao.insert(item("Removed", "00123", category = leaf, deleted = true))
                dao.insert(item("RemovedZero", "00123", qty = 0.0, category = leaf, deleted = true))
                val noLeadingZero = dao.insert(item("Different", "123"))
                db.barcodeDao().insert(BarcodeMemoEntity(barcode = "00123", name = "Memo", hitCount = 7, updatedAt = at))
                db.barcodeDao().insert(BarcodeMemoEntity(barcode = "MEMO-ONLY", name = "Ghost", hitCount = 9, updatedAt = at))
                val before = snapshot(db)

                assertEquals(listOf(first, second, third), service.search("00123", null).map { it.id })
                assertEquals(setOf(used, legacy), service.listUsedUp("00123", null).map { it.id }.toSet())
                for (scope in listOf(root, leaf)) {
                    assertEquals(listOf(first, second), service.search("00123", scope).map { it.id })
                    assertEquals(listOf(second), service.search("00123", scope, 1).map { it.id })
                    assertEquals(listOf(used), service.listUsedUp("00123", scope).map { it.id })
                }
                assertEquals(listOf(third), service.search("00123", other).map { it.id })
                assertEquals(listOf(legacy), service.listUsedUp("00123", other).map { it.id })
                assertEquals(listOf(noLeadingZero), service.search("123", null).map { it.id })
                assertEquals(emptyList<Long>(), service.listUsedUp("123", null).map { it.id })
                for (query in listOf("0012", "MEMO-ONLY", "Ghost")) {
                    assertEquals(emptyList<Long>(), service.search(query, null).map { it.id })
                    assertEquals(emptyList<Long>(), service.listUsedUp(query, null).map { it.id })
                }
                assertArrayEquals(before, snapshot(db))
            }
        }
    }

    @Test fun binaryCodeEqualityAndLiteralNameSpecSearchStaySeparate() = runBlocking(Dispatchers.IO) {
        withTimeout(30_000) {
            withDb { db, service ->
                val dao = db.itemDao()
                suspend fun seed(name: String, code: String? = null, spec: String = "", qty: Double = 1.0) =
                    dao.insert(item(name, code, spec, qty))
                val upper = seed("Upper", "AbC")
                val lower = seed("Lower", "abc")
                val spaced = seed("Spaced", " AbC ")
                val composed = seed("Composed", "\u00e9")
                val decomposed = seed("Decomposed", "e\u0301")
                val code = seed("Symbols", "A%_!")
                val codeUsed = seed("SymbolsUsed", "A%_!", qty = 0.0)
                val name = seed("NameA%_!Suffix", "Other")
                val spec = seed("SpecRow", spec = "prefixA%_!suffix")
                val usedName = seed("UsedA%_!Suffix", qty = 0.0)
                val usedSpec = seed("UsedSpec", spec = "prefixA%_!suffix", qty = 0.0)
                val wildcardDecoy = seed("NameAXY!Suffix", "Axy!")
                val noCode = seed("NoCode")
                val emptyCode = seed("EmptyCode", "")
                val blankCode = seed("BlankCode", " \t ")
                val before = snapshot(db)

                suspend fun active(query: String) = service.search(query, null).map { it.id }
                suspend fun used(query: String) = service.listUsedUp(query, null).map { it.id }
                assertEquals(listOf(upper), active("AbC"))
                assertEquals(listOf(lower), active("abc"))
                assertEquals(listOf(spaced), active(" AbC "))
                assertEquals(emptyList<Long>(), active("ABC"))
                assertEquals(listOf(composed), active("\u00e9"))
                assertEquals(listOf(decomposed), active("e\u0301"))
                assertEquals(setOf(name, spec), active("A%_").toSet())
                assertEquals(setOf(usedName, usedSpec), used("A%_").toSet())
                assertEquals(setOf(code, name, spec), active("A%_!").toSet())
                assertEquals(3, active("A%_!").size)
                assertEquals(setOf(codeUsed, usedName, usedSpec), used("A%_!").toSet())
                assertEquals(3, used("A%_!").size)
                assertEquals(listOf(name), active("namea%_!suffix"))
                assertEquals(listOf(spec), active("prefixa%_!suffix"))
                assertEquals(listOf(wildcardDecoy), active("Axy!"))
                assertEquals(emptyList<Long>(), active(" \t "))
                assertEquals(emptyList<Long>(), used(" \t "))
                assertEquals(listOf(noCode), active("NoCode"))
                assertEquals(listOf(emptyCode), active("EmptyCode"))
                assertEquals(listOf(blankCode), active("BlankCode"))
                assertEquals(setOf(upper, lower, spaced, composed, decomposed, code, name, spec,
                    wildcardDecoy, noCode, emptyCode, blankCode), active("").toSet())
                assertEquals(12, active("").size)
                assertEquals(setOf(codeUsed, usedName, usedSpec), used("").toSet())
                assertArrayEquals(before, snapshot(db))
            }
        }
    }
}
