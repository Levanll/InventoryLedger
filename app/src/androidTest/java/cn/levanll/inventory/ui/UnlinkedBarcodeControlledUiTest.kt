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
class UnlinkedBarcodeControlledUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val code = "QA-SYNTHETIC-OLD"
    private val oldName = "Synthetic original owner"
    private val oldSpec = "Synthetic original spec"
    private val newName = "Synthetic separate entry"
    private val newSpec = "Synthetic separate spec"
    private val time = 1760000000000L

    private fun <T> io(block: suspend () -> T): T = runBlocking(Dispatchers.IO) {
        withTimeout(15_000) { block() }
    }

    private fun waitFor(predicate: () -> Boolean) = compose.waitUntil(10_000) { predicate() }

    @Test fun chooseCancelDeclinedRescanBlockedSaveAndFreshEntry() {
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
        val old = io {
            db.withTransaction {
                check(db.itemDao().findByBarcode(code) == null)
                val id = db.itemDao().insert(ItemEntity(name = oldName, spec = oldSpec,
                    barcode = code, quantity = 2.0, createdAt = time, updatedAt = time))
                db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN,
                    delta = 2.0, beforeQty = 0.0, afterQty = 2.0, createdAt = time))
                db.barcodeDao().insert(BarcodeMemoEntity(barcode = code, name = oldName,
                    spec = oldSpec, updatedAt = time))
                id
            }
        }
        fun snapshot() = io { RecoveryCapture(db).capture("synthetic-controlled-unlinked", time) }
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

        fun openOriginalAndChoose(lang: Lang, stale: BarcodeConflictState? = null): BarcodeConflictState {
            compose.runOnIdle {
                I18n.set(lang)
                vm.openInbound(old)
            }
            waitFor { !vm.inbound.value.initializing && vm.inbound.value.existingItemId == old }
            compose.runOnIdle {
                vm.inboundNameChanged(newName)
                vm.inboundSpecChanged(newSpec)
                vm.inboundQtyChanged(3.0)
                vm.inboundThresholdChanged("2")
            }
            val conflict = requireNotNull(vm.inbound.value.nameConflict)
            if (stale != null) compose.runOnIdle {
                assertNotSame(stale, conflict)
                val before = vm.inbound.value
                vm.resolveConflictAsNewItem(stale)
                assertSame(conflict, vm.inbound.value.nameConflict)
                assertEquals(before, vm.inbound.value)
            }
            compose.onNodeWithText(if (lang == Lang.EN)
                "Create different item (keep old barcode)" else "新建另一件商品（不转移条码）").performClick()
            waitFor { vm.inbound.value.nameConflict == null &&
                vm.inbound.value.blockedConflictBarcodes == setOf(code) }
            val draft = vm.inbound.value
            assertNull(draft.barcode)
            assertNull(draft.existingItemId)
            assertEquals(newName, draft.name)
            assertEquals(newSpec, draft.spec)
            assertEquals(3.0, draft.qty, 0.0)
            assertEquals("2", draft.lowThresholdText)
            compose.onNodeWithTag("inbound.barcode.unlinked.notice").assertExists()
            compose.onNodeWithText(if (lang == Lang.EN)
                "This draft does not use the original barcode. The old item keeps its barcode. Moving it is not supported yet. You may scan a different barcode."
                else "此草稿不使用原条码；旧物品条码保留。暂不支持转移，可扫描其他条码。").assertExists()
            assertArrayEquals(initial, snapshot())
            return conflict
        }

        val stale = openOriginalAndChoose(Lang.EN)
        // Actual Back control; no submit, no DB mutation.
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor { closes.get() == 1 && vm.inbound.value.blockedConflictBarcodes.isEmpty() }
        assertArrayEquals(initial, snapshot())

        val current = openOriginalAndChoose(Lang.ZH, stale)
        assertNotSame(stale, current)
        compose.runOnIdle {
            val before = vm.inbound.value
            vm.resolveConflictAsNewItem(stale)
            assertEquals(before, vm.inbound.value)
            // Closed scanner stale delivery cannot change the draft.
            vm.onBarcodeScanned(code)
            assertEquals(before, vm.inbound.value)
            // Direct VM callback in one main-thread turn, no camera view or
            // external provider. The declined-code guard executes synchronously
            // before barcodeLookup and closes the scanner.
            vm.openScanner()
            vm.onBarcodeScanned(code)
            assertFalse(vm.inbound.value.showScanner)
            assertFalse(vm.inbound.value.lookingUp)
            assertNull(vm.inbound.value.barcode)
            assertEquals(setOf(code), vm.inbound.value.blockedConflictBarcodes)
        }
        assertArrayEquals(initial, snapshot())

        // Same name/spec as old positive stock must refuse Save in the
        // transaction, not offer duplicate append. English message verified.
        compose.runOnIdle {
            I18n.set(Lang.EN)
            vm.clearToast()
            vm.inboundNameChanged(oldName)
            vm.inboundSpecChanged(oldSpec)
        }
        compose.onNodeWithText("Save", ignoreCase = false).performClick()
        waitFor { !vm.inbound.value.saving && vm.toast.value != null }
        assertTrue(requireNotNull(vm.toast.value).contains("original barcode", ignoreCase = true))
        assertNull(vm.inbound.value.dupPayload)
        assertNull(completion.get())
        assertArrayEquals(initial, snapshot())

        // Genuinely separate draft saves without the original code.
        compose.runOnIdle {
            vm.clearToast()
            vm.inboundNameChanged(newName)
            vm.inboundSpecChanged(newSpec)
        }
        compose.onNodeWithText("Save", ignoreCase = false).performClick()
        waitFor { completion.get() is InboundSaveCompletion.Saved }
        val saved = completion.get() as InboundSaveCompletion.Saved
        assertTrue(saved.ownsForm)
        val new = io { requireNotNull(db.itemDao().getById(saved.result.itemId)) }
        assertNotEquals(old, new.id)
        assertNull(new.barcode)
        assertEquals(newName, new.name)
        assertEquals(newSpec, new.spec)
        assertEquals(3.0, new.quantity, 0.0)
        assertEquals(original, io { db.itemDao().getById(old) })
        assertEquals(memo, io { db.barcodeDao().get(code) })
        assertEquals(history, io { db.recordDao().listByItem(old, 10) })

        // Re-entry as a new workflow can select the original owner normally;
        // do not re-submit or exercise any ordinary barcode lookup/network.
        compose.runOnIdle { vm.resetInbound(); vm.openInbound(old) }
        waitFor { !vm.inbound.value.initializing && vm.inbound.value.existingItemId == old }
        assertEquals(code, vm.inbound.value.barcode)
        assertTrue(vm.inbound.value.blockedConflictBarcodes.isEmpty())
        assertEquals(original, io { db.itemDao().getById(old) })
        assertFalse(checker.isEnabled())
    }
}
