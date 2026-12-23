package cn.levanll.inventory.ui

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.UpdateChecker
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** One controlled real screen/VM test in a fresh disposable debug install. */
class CreateNewAttachmentControlledUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val code = "QA-SYNTHETIC-OLD"
    private val oldName = "Synthetic original owner"
    private val oldSpec = "Synthetic original spec"
    private val newSpec = "Synthetic separate spec"
    private val time = 1760000000000L

    private fun <T> io(block: suspend () -> T): T = runBlocking(Dispatchers.IO) {
        withTimeout(15_000) { block() }
    }

    private fun waitFor(predicate: () -> Boolean) = compose.waitUntil(10_000) { predicate() }

    @Test fun directAttachmentButtonCancelStaleCallbackAndSeparateSave() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true")
        check(Build.VERSION.SDK_INT == 34 && Build.FINGERPRINT.contains("sdk_gphone"))
        check(ctx.packageName == "cn.levanll.inventory" &&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        // Never open an existing app database; the VM below deliberately uses
        // the installed app's real singleton in this fresh isolated emulator.
        check(!ctx.getDatabasePath("inventory.db").exists())
        val checker = UpdateChecker(ctx)
        check(checker.consentState() != true)
        checker.setEnabled(false)
        check(checker.consentState() == false)

        lateinit var vm: MainViewModel
        compose.runOnIdle {
            I18n.init(ctx)
            I18n.set(Lang.EN)
            vm = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        }
        waitFor { vm.settings.value.consentLoaded &&
            vm.settings.value.updateCheckEnabled == false &&
            !vm.inventory.value.loading && vm.inventory.value.expiredDialogShown }
        assertFalse(vm.settings.value.checking)
        val db = AppDatabase.get(ctx)
        val ids = io {
            db.withTransaction {
                check(db.itemDao().findByBarcode(code) == null)
                val id = db.itemDao().insert(ItemEntity(name = oldName, spec = oldSpec,
                    barcode = code, quantity = 2.0, createdAt = time, updatedAt = time))
                db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN,
                    delta = 2.0, beforeQty = 0.0, afterQty = 2.0, createdAt = time))
                db.barcodeDao().insert(BarcodeMemoEntity(barcode = code, name = oldName,
                    spec = oldSpec, updatedAt = time))
                val noCode = db.itemDao().insert(ItemEntity(name = "Synthetic no code", spec = "plain spec",
                    quantity = 2.0, createdAt = time, updatedAt = time))
                listOf(id, noCode)
            }
        }
        val old = ids[0]
        val noCode = ids[1]
        fun snapshot() = io { RecoveryCapture(db).capture("synthetic-controlled-create-new", time) }
        val initial = snapshot()
        val original = io { requireNotNull(db.itemDao().getById(old)) }
        val memo = io { requireNotNull(db.barcodeDao().get(code)) }
        val history = io { db.recordDao().listByItem(old, 10) }
        val closes = AtomicInteger()
        val completion = AtomicReference<InboundSaveCompletion?>()
        compose.setContent {
            MaterialTheme {
                InboundScreen(vm, onSaved = { completion.set(it) }, onClose = {
                    vm.resetInbound()
                    closes.incrementAndGet()
                })
            }
        }

        fun openAndEdit(lang: Lang): InboundUiState {
            compose.runOnIdle {
                I18n.set(lang)
                vm.openInbound(old)
            }
            waitFor { !vm.inbound.value.initializing && vm.inbound.value.existingItemId == old }
            compose.runOnIdle {
                // Quantity is editable in append mode; spec/threshold are
                // left at their actual displayed values until unlinked.
                vm.inboundQtyChanged(3.0)
            }
            compose.waitForIdle()
            return vm.inbound.value.also {
                assertEquals(old, it.existingItemId)
                assertEquals(code, it.barcode)
                assertNull(it.nameConflict)
                assertTrue(canExitAppendMode(it))
            }
        }

        fun clickAndVerify(lang: Lang, displayed: InboundUiState) {
            compose.onNodeWithText(if (lang == Lang.EN)
                "Create new instead (keep old barcode)" else "另建商品（保留原条码归属）")
                .performScrollTo().performClick()
            waitFor { vm.inbound.value.existingItemId == null &&
                vm.inbound.value.blockedConflictBarcodes == setOf(code) }
            val draft = vm.inbound.value
            assertNull(draft.barcode)
            assertEquals(oldName, draft.name)
            assertEquals(displayed.spec, draft.spec)
            assertEquals(3.0, draft.qty, 0.0)
            assertEquals(displayed.lowThresholdText, draft.lowThresholdText)
            compose.onNodeWithTag("inbound.barcode.unlinked.notice").assertExists()
            compose.onNodeWithText(if (lang == Lang.EN)
                "This draft does not use the original barcode. The old item keeps its barcode. Moving it is not supported yet. You may scan a different barcode."
                else "此草稿不使用原条码；旧物品条码保留。暂不支持转移，可扫描其他条码。").assertExists()
            assertArrayEquals(initial, snapshot())
        }

        val stale = openAndEdit(Lang.EN)
        clickAndVerify(Lang.EN, stale)
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor { closes.get() == 1 && vm.inbound.value.blockedConflictBarcodes.isEmpty() }
        assertArrayEquals(initial, snapshot())

        val current = openAndEdit(Lang.ZH)
        assertEquals(stale, current)
        assertNotSame(stale, current)
        compose.runOnIdle {
            vm.exitAppendMode(stale)
            assertSame(current, vm.inbound.value)
        }
        clickAndVerify(Lang.ZH, current)
        compose.runOnIdle {
            val before = vm.inbound.value
            vm.exitAppendMode(current)
            assertSame(before, vm.inbound.value)
            // No camera view is rendered: direct stale and declined code
            // callbacks in the same main-thread turn, before any provider.
            vm.onBarcodeScanned(code)
            assertEquals(before, vm.inbound.value)
            vm.openScanner()
            vm.onBarcodeScanned(code)
            assertFalse(vm.inbound.value.showScanner)
            assertFalse(vm.inbound.value.lookingUp)
            assertNull(vm.inbound.value.barcode)
            assertEquals(setOf(code), vm.inbound.value.blockedConflictBarcodes)
        }
        assertArrayEquals(initial, snapshot())

        compose.runOnIdle {
            I18n.set(Lang.EN)
            vm.clearToast()
            vm.inboundSpecChanged(oldSpec)
        }
        compose.onNodeWithText("Save", ignoreCase = false).performClick()
        waitFor { !vm.inbound.value.saving && vm.toast.value != null }
        assertTrue(requireNotNull(vm.toast.value).contains("original barcode", ignoreCase = true))
        assertNull(vm.inbound.value.dupPayload)
        assertNull(completion.get())
        assertArrayEquals(initial, snapshot())

        compose.runOnIdle {
            vm.clearToast()
            vm.inboundSpecChanged(newSpec)
        }
        compose.onNodeWithText("Save", ignoreCase = false).performClick()
        waitFor { completion.get() is InboundSaveCompletion.Saved }
        val saved = completion.get() as InboundSaveCompletion.Saved
        assertTrue(saved.ownsForm)
        val new = io { requireNotNull(db.itemDao().getById(saved.result.itemId)) }
        assertNotEquals(old, new.id)
        assertNull(new.barcode)
        assertEquals(oldName, new.name)
        assertEquals(newSpec, new.spec)
        assertEquals(3.0, new.quantity, 0.0)
        assertEquals(original, io { db.itemDao().getById(old) })
        assertEquals(memo, io { db.barcodeDao().get(code) })
        assertEquals(history, io { db.recordDao().listByItem(old, 10) })

        // Unlinked no-code attachment retains its original reset behavior.
        val beforeNoCode = snapshot()
        compose.runOnIdle { vm.resetInbound(); vm.openInbound(noCode) }
        waitFor { !vm.inbound.value.initializing && vm.inbound.value.existingItemId == noCode }
        compose.runOnIdle {
            vm.inboundQtyChanged(4.0)
        }
        compose.onNodeWithText("Create new instead").performScrollTo().performClick()
        waitFor { vm.inbound.value.existingItemId == null }
        assertEquals("", vm.inbound.value.spec)
        assertEquals(1.0, vm.inbound.value.qty, 0.0)
        assertNull(vm.inbound.value.barcode)
        assertTrue(vm.inbound.value.blockedConflictBarcodes.isEmpty())
        assertArrayEquals(beforeNoCode, snapshot())
        assertFalse(checker.isEnabled())
    }
}
