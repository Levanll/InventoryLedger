package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** One private synthetic in-memory database; no app singleton or stock operation. */
class InventorySearchWindowRoomTest {
    @Test fun actualBoundariesStablePrefixCategoryAndUsedUpRemainReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000) {
            val inst = InstrumentationRegistry.getInstrumentation()
            check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
                Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
                Build.MODEL == "sdk_gphone64_x86_64" &&
                Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
                inst.targetContext.packageName == "cn.levanll.inventory.next" &&
                (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            val db = Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
            val at = 1760000000000L
            try {
                db.openHelper.writableDatabase
                val categories = db.categoryDao()
                val dao = db.itemDao()
                val code = "QA-WINDOW-EXACT"
                val root = categories.insert(CategoryEntity(name = "Synthetic Root", sort = 10, createdAt = at))
                val leaf = categories.insert(CategoryEntity(name = "Synthetic Leaf", parentId = root,
                    depth = 2, sort = 10, createdAt = at))
                val other = categories.insert(CategoryEntity(name = "Synthetic Other", sort = 20, createdAt = at))
                suspend fun insert(n: String, spec: String = "", category: Long = leaf, qty: Double = 1.0,
                    barcode: String? = code, deleted: Boolean = false): Long =
                    dao.insert(ItemEntity(name = n, spec = spec, barcode = barcode, quantity = qty,
                        categoryId = category, createdAt = at, updatedAt = at, deletedAt = if (deleted) at else null))
                val ids = db.withTransaction {
                    (1..501).map { index ->
                        val spec = listOfNotNull("QA99".takeIf { index <= 99 },
                            "QA100".takeIf { index <= 100 }, "QA101".takeIf { index <= 101 },
                            "CAP500".takeIf { index <= 500 }).joinToString(" ")
                        insert("Fixture-$index", spec)
                    }
                }
                val another = insert("Other root", category = other)
                val used = insert("Retained zero", qty = 0.0)
                insert("Removed active", deleted = true)
                insert("Removed zero", qty = 0.0, deleted = true)
                insert("Similar code", barcode = "qa-window-exact")
                val service = InventoryService(db)
                suspend fun snap() = RecoveryCapture(db).capture("synthetic-window", at)
                val before = snap()
                suspend fun checkWindow(keyword: String, category: Long?, limit: Int,
                    expected: List<Long>, more: Boolean) {
                    val actual = service.searchWindow(keyword, category, limit)
                    assertEquals(expected, actual.rows.map { it.id })
                    assertEquals(more, actual.hasMore)
                    assertEquals(expected.size, actual.rows.size)
                }

                checkWindow("QA99", root, 100, ids.take(99), false)
                checkWindow("QA100", root, 100, ids.take(100), false)
                checkWindow("QA101", root, 100, ids.take(100), true)
                checkWindow("QA101", root, 200, ids.take(101), false)
                checkWindow("CAP500", root, 500, ids.take(500), false)
                for (limit in listOf(100, 200, 300, 400, 500)) {
                    checkWindow(code, root, limit, ids.take(limit), true)
                    checkWindow(code, leaf, limit, ids.take(limit), true)
                }
                checkWindow(code, other, 100, listOf(another), false)
                checkWindow(code, null, 500, ids.take(500), true)
                checkWindow("No such match", null, 100, emptyList(), false)
                assertEquals(listOf(used), service.listUsedUp(code, root).map { it.id })
                assertEquals(emptyList<Long>(), service.listUsedUp(code, other).map { it.id })
                assertEquals(ids.take(100), service.search(code, root).map { it.id })
                assertEquals(ids.drop(100).take(100), service.search(code, root, 100).map { it.id })
                for (invalid in listOf(0, 99, 101, 501, Int.MAX_VALUE)) {
                    try {
                        service.searchWindow(code, root, invalid)
                        fail("invalid window must not read")
                    } catch (_: IllegalArgumentException) { }
                }
                assertArrayEquals(before, snap())
            } finally {
                db.close()
            }
        }
    }
}
