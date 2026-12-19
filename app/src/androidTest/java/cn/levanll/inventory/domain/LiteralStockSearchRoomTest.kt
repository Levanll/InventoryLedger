package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class LiteralStockSearchRoomTest {
    @Test
    fun searchAndSuggestionTreatWildcardsAsLiteralOnAndroid() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.FINGERPRINT.contains("sdk_gphone") &&
            app.packageName == "cn.levanll.inventory" &&
            (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        try {
            runBlocking {
                withTimeout(10_000) {
                    val dao = db.itemDao()
                    suspend fun insert(name: String, stamp: Long, spec: String = "", qty: Double = 1.0) {
                        dao.insert(ItemEntity(name = name, spec = spec, quantity = qty,
                            createdAt = stamp, updatedAt = stamp))
                    }

                    insert("Milk 50%", 2)
                    insert("Milk 50", 10)
                    insert("Synthetic milk pack", 50)
                    insert("Tea_Leaf", 4)
                    insert("TeaXLeaf", 5)
                    insert("Spec only", 6, spec = "Batch_%")
                    insert("!%_ Mix", 7)
                    insert("Archive 20%", 8, qty = 0.0)
                    insert("Archive 20", 9, qty = 0.0)
                    insert("Used Tea_Leaf", 11, qty = -1.0)
                    insert("Used TeaXLeaf", 12, qty = 0.0)
                    val service = InventoryService(db)
                    suspend fun active(keyword: String) = service.search(keyword, null).map { it.name }.toSet()
                    suspend fun used(keyword: String) = service.listUsedUp(keyword, null).map { it.name }.toSet()
                    suspend fun suggestions(keyword: String) = service.suggestByName(keyword).map { it.name }

                    assertEquals(setOf("Milk 50%", "Spec only", "!%_ Mix"), active("%"))
                    assertEquals(setOf("Tea_Leaf", "Spec only", "!%_ Mix"), active("_"))
                    assertEquals(setOf("!%_ Mix"), active("!%_"))
                    assertEquals(setOf("Archive 20%"), used("%"))
                    assertEquals(setOf("Used Tea_Leaf"), used("_"))
                    assertEquals(listOf("!%_ Mix", "Milk 50%"), suggestions("%"))
                    assertEquals(listOf("!%_ Mix", "Tea_Leaf"), suggestions("_"))
                    assertEquals(listOf("!%_ Mix"), suggestions("!"))
                    assertEquals(listOf("Milk 50", "Milk 50%", "Synthetic milk pack"), suggestions("mILk"))
                    assertEquals(7, active("").size)
                    assertEquals(4, used("").size)
                }
            }
        } finally {
            db.close()
        }
    }
}
