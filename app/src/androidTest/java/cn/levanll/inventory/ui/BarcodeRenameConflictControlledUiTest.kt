package cn.levanll.inventory.ui

import android.content.pm.ApplicationInfo
import android.os.Build
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.UpdateChecker
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/** One controlled real screen/VM test in a fresh disposable debug install. */
class BarcodeRenameConflictControlledUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val code = "QA-SYNTHETIC-OLD"
    private val oldName = "Synthetic original owner"
    private val oldSpec = "Synthetic original spec"
    private val newName = "Synthetic renamed owner"
    private val competingName = "Synthetic competing name"
    private val detachedName = "Synthetic detached rename"
    private val blankCode = "QA-SYNTHETIC-BLANK"
    private val time = 1760000000000L

    private fun <T> io(block: suspend () -> T): T = runBlocking(Dispatchers.IO) {
        withTimeout(15_000) { block() }
    }

    private fun waitFor(predicate: () -> Boolean) = compose.waitUntil(10_000) { predicate() }

    @Test fun dismissKeepStaleBlockedSaveReopenAndDetachedRename() {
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
                val cat = db.categoryDao().insert(CategoryEntity(name = "Synthetic actual category", createdAt = time))
                val id = db.itemDao().insert(ItemEntity(name = oldName, spec = oldSpec,
                    barcode = code, categoryId = cat, quantity = 2.0, createdAt = time, updatedAt = time))
                db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN,
                    delta = 2.0, beforeQty = 0.0, afterQty = 2.0, createdAt = time))
                db.barcodeDao().insert(BarcodeMemoEntity(barcode = code, name = "Synthetic stale memo",
                    spec = "stale", categoryId = null, updatedAt = time))
                val unrelated = db.itemDao().insert(ItemEntity(name = "Synthetic unrelated item",
                    spec = "unrelated spec", quantity = 2.0, createdAt = time, updatedAt = time))
                val blank = db.itemDao().insert(ItemEntity(name = "", barcode = blankCode,
                    quantity = 0.0, createdAt = time, updatedAt = time))
                listOf(id, unrelated, blank)
            }
        }
        val old = ids[0]
        val unrelated = ids[1]
        val blank = ids[2]
        fun snapshot() = io { RecoveryCapture(db).capture("synthetic-controlled-rename", time) }
        val initial = snapshot()
        val original = io { requireNotNull(db.itemDao().getById(old)) }
        val history = io { db.recordDao().listByItem(old, 10) }
        val completion = AtomicReference<InboundSaveCompletion?>()
        compose.setContent {
            MaterialTheme {
                InboundScreen(vm, onSaved = { completion.set(it) }, onClose = { vm.resetInbound() })
            }
        }

        fun open(id: Long) {
            compose.runOnIdle { vm.openInbound(id) }
            waitFor { !vm.inbound.value.initializing && vm.inbound.value.existingItemId == id }
            compose.waitForIdle()
        }

        fun conflict(name: String): BarcodeConflictState {
            compose.runOnIdle { vm.inboundNameChanged(name) }
            waitFor { vm.inbound.value.nameConflict != null }
            compose.onNodeWithText("This barcode already exists").assertExists()
            return requireNotNull(vm.inbound.value.nameConflict)
        }

        fun useNew() = compose.onNodeWithText("Use new name (rename the old item too)").performClick()

        open(old)
        val first = conflict(newName)
        compose.runOnIdle {
            vm.inboundSave(false) { completion.set(it) }
            vm.inboundSave(true) { completion.set(it) }
        }
        assertNull(completion.get())
        assertArrayEquals(initial, snapshot())
        // Real dialog control restores the displayed old name without writing.
        compose.onNodeWithText("Keep the old name").performClick()
        waitFor { vm.inbound.value.nameConflict == null }
        assertEquals(oldName, vm.inbound.value.name)
        assertArrayEquals(initial, snapshot())

        val second = conflict(newName)
        assertEquals(first, second)
        assertNotSame(first, second)
        compose.runOnIdle {
            val before = vm.inbound.value
            vm.resolveConflictKeepOld(first)
            vm.resolveConflictUseNew(first)
            vm.resolveConflictAsNewItem(first)
            vm.dismissNameConflict(first)
            assertSame(before, vm.inbound.value)
        }
        // Actual Android Back key dismisses the modal, not a VM-only shortcut.
        inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitFor { vm.inbound.value.nameConflict == null }
        assertEquals(oldName, vm.inbound.value.name)
        assertArrayEquals(initial, snapshot())

        // Blank displayed original name is not a safe name to save or rename.
        open(blank)
        val blankConflict = conflict("Synthetic attempted blank rename")
        assertEquals("", blankConflict.oldName)
        compose.onNodeWithText("Keep the old name").performClick()
        waitFor { vm.inbound.value.nameConflict == null }
        assertEquals("", vm.inbound.value.name)
        compose.runOnIdle { vm.inboundSave(false) { completion.set(it) } }
        assertNull(completion.get())
        assertArrayEquals(initial, snapshot())
        conflict("Synthetic attempted blank rename")
        useNew()
        waitFor { vm.inbound.value.openError == InboundOpenError.BARCODE_REOPEN_REQUIRED }
        assertFalse(vm.inbound.value.saving)
        compose.runOnIdle { vm.inboundSave(false) { completion.set(it) } }
        assertNull(completion.get())
        assertArrayEquals(initial, snapshot())

        // Actual same-owner explicit rename succeeds and uses persisted item fields.
        open(old)
        conflict(newName)
        useNew()
        waitFor { !vm.inbound.value.saving && vm.inbound.value.nameConflict == null &&
            vm.inbound.value.name == newName }
        val renamed = io { requireNotNull(db.itemDao().getById(old)) }
        assertEquals(original.copy(name = newName, updatedAt = renamed.updatedAt), renamed)
        val memo = io { requireNotNull(db.barcodeDao().get(code)) }
        assertEquals(newName, memo.name)
        assertEquals(original.spec, memo.spec)
        assertEquals(original.categoryId, memo.categoryId)
        assertEquals(history, io { db.recordDao().listByItem(old, 10) })
        assertNull(completion.get())

        // Another authorized source change before the click makes the conflict
        // stale; known refusal requires reopening and cannot continue to Save.
        conflict(detachedName)
        io { db.withTransaction {
            val row = requireNotNull(db.itemDao().getById(old))
            db.itemDao().update(row.copy(name = competingName))
        } }
        val staleBaseline = snapshot()
        useNew()
        waitFor { vm.inbound.value.openError == InboundOpenError.BARCODE_REOPEN_REQUIRED }
        assertFalse(vm.inbound.value.saving)
        compose.runOnIdle {
            vm.inboundSave(false) { completion.set(it) }
            vm.inboundSave(true) { completion.set(it) }
        }
        assertNull(completion.get())
        assertArrayEquals(staleBaseline, snapshot())

        // Hold a synthetic write transaction so the next explicitly authorized
        // rename stays busy while the test drives a later unrelated form.
        open(old)
        assertEquals(competingName, vm.inbound.value.name)
        val pending = conflict(detachedName)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writer = CoroutineScope(Dispatchers.IO).async {
            withTimeout(30_000) {
                db.withTransaction {
                    entered.complete(Unit)
                    release.await()
                }
            }
        }
        try {
            io { entered.await() }
            useNew()
            waitFor { vm.inbound.value.saving }
            compose.onNodeWithText("Use new name (rename the old item too)").assertIsNotEnabled()
            compose.onNodeWithText("Keep the old name").assertIsNotEnabled()
            compose.runOnIdle {
                val before = vm.inbound.value
                vm.resolveConflictUseNew(pending)
                vm.resolveConflictKeepOld(pending)
                vm.resolveConflictAsNewItem(pending)
                vm.dismissNameConflict(pending)
                vm.inboundNameChanged("Synthetic stale callback")
                vm.openScanner()
                // Busy guard executes before any provider invocation.
                vm.onBarcodeScanned(code)
                vm.inboundSave(false) { completion.set(it) }
                vm.inboundSave(true) { completion.set(it) }
                assertSame(before, vm.inbound.value)
                vm.resetInbound()
                vm.openInbound(unrelated)
            }
        } finally { release.complete(Unit) }
        io { writer.await() }
        waitFor { !vm.inbound.value.initializing && vm.inbound.value.existingItemId == unrelated &&
            vm.toast.value?.contains(detachedName) == true }
        assertFalse(vm.inbound.value.saving)
        assertNull(vm.inbound.value.nameConflict)
        assertEquals("Synthetic unrelated item", vm.inbound.value.name)
        assertNull(vm.inbound.value.barcode)
        assertNull(completion.get())
        val detached = io { requireNotNull(db.itemDao().getById(old)) }
        assertEquals(detachedName, detached.name)
        assertEquals(original.barcode, detached.barcode)
        assertEquals(original.spec, detached.spec)
        assertEquals(original.categoryId, detached.categoryId)
        assertEquals(original.quantity, detached.quantity, 0.0)
        val finalMemo = io { requireNotNull(db.barcodeDao().get(code)) }
        assertEquals(detachedName, finalMemo.name)
        assertEquals(original.spec, finalMemo.spec)
        assertEquals(original.categoryId, finalMemo.categoryId)
        // Existing memo was updated only by the two explicitly authorized,
        // successful renames, not stale/duplicate/failed actions.
        assertEquals(3, finalMemo.hitCount)
        assertEquals(history, io { db.recordDao().listByItem(old, 10) })
        assertFalse(checker.isEnabled())
    }
}
