package cn.levanll.inventory.ui

import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.CategoryHierarchyObservation
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import org.junit.Test
import java.io.File

/** Actual Stage B2b-1 controller and production MainViewModel singleton adapters.
 * No Activity/UI: lifecycle and competing admission are direct owner calls.
 * Every method requires its own fresh disposable API34 Next sandbox.
 */
class HierarchyPickerViewModelRoomTest {
    private val at = 1764979200123L
    private data class Session(val vm: MainViewModel, val store: ViewModelStore, val db: AppDatabase)
    private data class Seed(val a: Long, val leafA: Long, val b: Long, val leafB: Long,
        val zeroRoot: Long, val first: Long, val zeroA: Long, val other: Long, val zeroOnly: Long)

    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_HIERARCHY_PICKER_" + stage)
    }
    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }
    private suspend fun waitFor(stage: String, predicate: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 30_000L
        while (!predicate()) {
            gate(SystemClock.elapsedRealtime() < until, stage)
            delay(20)
        }
    }
    private suspend fun idle(s: Session) =
        waitFor("VM_IDLE") { s.vm.viewModelScope.coroutineContext[Job]?.children?.none { !it.isCompleted } == true }

    private suspend fun withSession(block: suspend (Session) -> Unit) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val c = inst.targetContext
        val path = c.getDatabasePath("inventory.db")
        gate(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            c.packageName == "cn.levanll.inventory.next" &&
            (c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            listOf(path, File(path.path + "-wal"), File(path.path + "-shm"), File(path.path + "-journal")).none { it.exists() },
            "IDENTITY_VIRGIN")
        val store = ViewModelStore()
        val app = c.applicationContext as Application
        val vm = main {
            ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[MainViewModel::class.java]
        }
        val lifetime = requireNotNull(vm.viewModelScope.coroutineContext[Job])
        try {
            val s = Session(vm, store, AppDatabase.get(c))
            idle(s)
            val initial = vm.inventory.value
            gate(initial.ownsVisibleRows && !initial.loading && !initial.filterLoadFailed &&
                initial.hierarchySelection == null && initial.selectedCat == null &&
                initial.items.isEmpty() && initial.usedUp.isEmpty() && initial.inStockKinds == 0 &&
                initial.totalQty == 0.0 && initial.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                initial.expiredDialogShown && initial.expiredOnLaunch.isEmpty() &&
                vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable, "STARTUP_READY")
            block(s)
        } finally {
            main { store.clear() }
            withTimeout(30_000) { lifetime.join() }
        }
    }

    private suspend fun seed(s: Session): Seed = withContext(Dispatchers.IO) {
        s.db.withTransaction {
            val cats = s.db.categoryDao()
            val items = s.db.itemDao()
            val a = cats.insert(CategoryEntity(name = "QA/A", sort = 9001, createdAt = at))
            val leafA = cats.insert(CategoryEntity(name = "QA-Same", parentId = a, depth = 2, createdAt = at))
            val b = cats.insert(CategoryEntity(name = "QA/B", sort = 9002, createdAt = at))
            val leafB = cats.insert(CategoryEntity(name = "QA-Same", parentId = b, depth = 2, createdAt = at))
            val zeroRoot = cats.insert(CategoryEntity(name = "QA-Zero-Only", sort = 9003, createdAt = at))
            suspend fun item(name: String, category: Long, qty: Double): Long =
                items.insert(ItemEntity(name = name, categoryId = category, quantity = qty,
                    createdAt = at, updatedAt = at))
            val first = item("QA-First", leafA, 1.0)
            val zeroA = item("QA-Zero-A", leafA, 0.0)
            val other = item("QA-Other", leafB, 2.0)
            val zeroOnly = item("QA-Zero-Only", zeroRoot, 0.0)
            Seed(a, leafA, b, leafB, zeroRoot, first, zeroA, other, zeroOnly)
        }
    }
    private suspend fun witness(s: Session): ByteArray = withContext(Dispatchers.IO) {
        RecoveryCapture(s.db).capture("QA-HIERARCHY-PICKER", at)
    }
    private suspend fun unchanged(s: Session, baseline: ByteArray, stage: String) =
        gate(witness(s).contentEquals(baseline), stage)

    private fun ready(s: Session, x: Seed, selection: HierarchyFilterSelection?,
        ids: List<Long>, zeros: List<Long>) {
        val v = s.vm.inventory.value
        gate(v.ownsVisibleRows && !v.loading && !v.filterLoadFailed && v.hierarchyFailure == null &&
            v.hierarchySelection == selection && v.selectedCat == null && v.keyword.isEmpty() &&
            v.requestedWindowLimit == 100 && !v.hasMoreInStockMatches &&
            v.items.map { it.id } == ids && v.usedUp.map { it.id }.toSet() == zeros.toSet() &&
            v.usedUp.size == zeros.size && v.inStockKinds == 2 && v.totalQty == 3.0 &&
            v.cats.associate { it.id to it.count } == mapOf(x.a to 1, x.b to 1) &&
            v.lowCount == 0 && v.expiringCount == 0 && v.recent.isEmpty() &&
            v.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
            v.expiredDialogShown && v.expiredOnLaunch.isEmpty(), "EXACT_VM_READY")
    }

    private class Adapter(val s: Session, var reader: suspend () -> CategoryHierarchyObservation) {
        var reads = 0
        var applies = 0
        var clears = 0
        var allowed = true
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val picker = HierarchyPickerController(
            scope, { s.vm.inventory.value },
            read = { reads++; reader() },
            applySelection = { displayed, selection ->
                applies++
                s.vm.applyHierarchySelection(displayed, selection)
            },
            clearSelection = { displayed ->
                if (s.vm.inventory.value !== displayed || displayed.hierarchySelection == null) false
                else { clears++; s.vm.setCategory(null); true }
            }
        )
        fun entry(): HierarchyPickerEntry =
            HierarchyPickerEntry(s.vm.inventory.value, requireNotNull(picker.currentEpoch()))
        fun open(): Boolean = picker.open(entry()) { allowed }
    }

    private suspend fun withAdapter(s: Session, block: suspend (Adapter) -> Unit) {
        val a = Adapter(s) { s.vm.readCategoryHierarchy() }
        val lifetime = requireNotNull(a.scope.coroutineContext[Job])
        main {
            a.picker.attach()
            gate(a.picker.resume() != null && a.reads == 0 && a.picker.isClosed(), "OWNER_ATTACH_NO_READ")
        }
        try { block(a) }
        finally {
            main { a.picker.dispose(); a.scope.cancel() }
            withTimeout(30_000) { lifetime.join() }
        }
    }

    private suspend fun terminal(a: Adapter): HierarchyPickerState.Terminal = withTimeout(30_000) {
        a.picker.state.filterIsInstance<HierarchyPickerState.Terminal>().first()
    }
    private fun row(t: HierarchyPickerState.Terminal, id: Long): HierarchyPickerRowEntry {
        val observation = t.observation
        gate(observation is CategoryHierarchyObservation.Ready, "ACTUAL_GRAPH_READY")
        val graph = (observation as CategoryHierarchyObservation.Ready).hierarchy
        val member = graph.rows.single { it.category.id == id }
        val bound = requireNotNull(hierarchyPickerRowForRendered(t, member.copy()))
        gate(bound.row === member, "CANONICAL_MEMBER")
        return bound
    }
    private suspend fun open(a: Adapter): HierarchyPickerState.Terminal {
        main { gate(a.open(), "OPEN_CURRENT_OWNER") }
        return terminal(a)
    }

    @Test fun actualCanonicalGraphPickClearAndZeroOnlyScope() = runBlocking {
        withSession { s ->
            val x = seed(s)
            val before = witness(s)
            main { s.vm.refreshInventory() }
            idle(s)
            ready(s, x, null, listOf(x.first, x.other), listOf(x.zeroA, x.zeroOnly))
            withAdapter(s) { a ->
                val initial = s.vm.inventory.value
                val phase = open(a)
                val first = row(phase, x.leafA)
                val second = row(phase, x.leafB)
                gate(first.row.category.name == second.row.category.name &&
                    first.row.path.map { it.id } == listOf(x.a, x.leafA) &&
                    second.row.path.map { it.id } == listOf(x.b, x.leafB) &&
                    first.row.path.first().name == "QA/A" && second.row.path.first().name == "QA/B", "DUPLICATE_PATH_ID")
                gate(row(phase, x.zeroRoot).row.category.id == x.zeroRoot &&
                    initial.cats.none { it.id == x.zeroRoot }, "ZERO_ONLY_GRAPH_MEMBER")
                main {
                    gate(!a.picker.choose(HierarchyPickerRowEntry(phase, first.row.copy())), "FORGED_EQUAL_REJECTED")
                    gate(a.applies == 0 && s.vm.inventory.value === initial, "NO_EARLY_SELECTION")
                    gate(a.picker.choose(first), "CHOOSE_EXACT_ROW")
                    gate(!a.picker.choose(first) && a.applies == 1, "CHOOSE_SINGLE_USE")
                }
                idle(s)
                val firstSelection = requireNotNull(s.vm.inventory.value.hierarchySelection)
                gate(firstSelection.selectedId == x.leafA, "SELECTED_ID_A")
                ready(s, x, firstSelection, listOf(x.first), listOf(x.zeroA))
                val zeroPhase = open(a)
                main {
                    gate(!a.picker.choose(second), "STALE_OTHER_GRAPH_ROW")
                    gate(a.picker.choose(row(zeroPhase, x.zeroRoot)), "CHOOSE_ZERO_ONLY")
                }
                idle(s)
                val zeros = requireNotNull(s.vm.inventory.value.hierarchySelection)
                gate(zeros.selectedId == x.zeroRoot, "SELECTED_ZERO_ID")
                ready(s, x, zeros, emptyList(), listOf(x.zeroOnly))
                val clearPhase = open(a)
                main { gate(a.picker.clear(clearPhase) && !a.picker.clear(clearPhase) && a.clears == 1, "CLEAR_SINGLE_USE") }
                idle(s)
                ready(s, x, null, listOf(x.first, x.other), listOf(x.zeroA, x.zeroOnly))
                val fresh = open(a)
                main { gate(a.picker.choose(row(fresh, x.leafA)), "RESELECT_AFTER_CLEAR") }
                idle(s)
                val reselected = requireNotNull(s.vm.inventory.value.hierarchySelection)
                gate(reselected == firstSelection && reselected !== firstSelection, "FRESH_WRAPPER_AFTER_CLEAR")
                ready(s, x, reselected, listOf(x.first), listOf(x.zeroA))
                val cancelPhase = open(a)
                val selectedSnapshot = s.vm.inventory.value
                main {
                    a.picker.close(cancelPhase.request)
                    gate(a.picker.isClosed() && s.vm.inventory.value === selectedSnapshot &&
                        a.reads == 5 && a.applies == 3 && a.clears == 1, "CLOSE_NO_SELECTION")
                }
                unchanged(s, before, "CANONICAL_PICK_CLEAR_READ_ONLY")
            }
        }
    }

    @Test fun actualHeldGraphPauseResumeAndCompetingAdmissionNeverAdoptOldOwner() = runBlocking {
        withSession { s ->
            val x = seed(s)
            val before = witness(s)
            main { s.vm.refreshInventory() }
            idle(s)
            val initial = s.vm.inventory.value
            ready(s, x, null, listOf(x.first, x.other), listOf(x.zeroA, x.zeroOnly))
            withAdapter(s) { a ->
                val entered = CompletableDeferred<CategoryHierarchyObservation>()
                val release = CompletableDeferred<Unit>()
                val done = CompletableDeferred<Unit>()
                a.reader = {
                    val real = s.vm.readCategoryHierarchy()
                    entered.complete(real)
                    try { withContext(NonCancellable) { release.await() }; real }
                    finally { done.complete(Unit) }
                }
                val oldEntry = main { a.entry() }
                main { gate(a.open(), "OPEN_HELD_REAL_GRAPH") }
                val old = a.picker.state.value as HierarchyPickerState.Loading
                try {
                    val observed = withTimeout(30_000) { entered.await() }
                    gate(observed is CategoryHierarchyObservation.Ready && s.vm.inventory.value === initial,
                        "HELD_ACTUAL_GRAPH_RETURN")
                    main {
                        a.picker.pause()
                        gate(a.picker.isClosed(), "PAUSE_CLOSED")
                        gate(a.picker.resume() != null && a.picker.currentEpoch() !== oldEntry.lifecycleEpoch, "RESUME_NEW_EPOCH")
                        gate(!a.picker.open(oldEntry) { true }, "OLD_EPOCH_REJECTED")
                    }
                    a.reader = { s.vm.readCategoryHierarchy() }
                    val newer = open(a)
                    gate(newer.request !== old.request && s.vm.inventory.value === initial, "NEW_OWNER_SAME_VM")
                    release.complete(Unit)
                    withTimeout(30_000) { done.await() }
                    waitFor("ADAPTER_IDLE_AFTER_HELD") {
                        a.scope.coroutineContext[Job]?.children?.none { !it.isCompleted } == true
                    }
                    main {
                        a.picker.close(old.request)
                        gate(a.picker.state.value === newer && a.applies == 0, "LATE_OLD_GRAPH_NO_REVIVAL")
                    }
                    var competed = false
                    lateinit var watcher: Job
                    main {
                        watcher = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
                            a.picker.state.collect { v ->
                                if (v === HierarchyPickerState.Closed) {
                                    gate(Looper.myLooper() == Looper.getMainLooper(), "COMPETING_MAIN")
                                    competed = a.picker.admitCompetingAction()
                                }
                            }
                        }
                    }
                    try {
                        main {
                            gate(!a.picker.choose(row(newer, x.leafA)) && competed &&
                                a.applies == 0 && s.vm.inventory.value === initial, "COMPETING_ADMISSION_NO_VM")
                        }
                    } finally { watcher.cancelAndJoin() }
                    val fresh = open(a)
                    main { gate(a.picker.choose(row(fresh, x.leafB)), "FRESH_ACTUAL_PICK") }
                    idle(s)
                    val chosen = requireNotNull(s.vm.inventory.value.hierarchySelection)
                    gate(chosen.selectedId == x.leafB && a.reads == 3 && a.applies == 1 && a.clears == 0, "FRESH_OWNER_COUNTS")
                    ready(s, x, chosen, listOf(x.other), emptyList())
                    unchanged(s, before, "HELD_LIFECYCLE_READ_ONLY")
                } finally { release.complete(Unit) }
            }
        }
    }

    @Test fun actualStaleGraphSelectionRefusesThenFreshReselectAndClear() = runBlocking {
        withSession { s ->
            val x = seed(s)
            val before = witness(s)
            main { s.vm.refreshInventory() }
            idle(s)
            ready(s, x, null, listOf(x.first, x.other), listOf(x.zeroA, x.zeroOnly))
            withAdapter(s) { a ->
                val displayed = s.vm.inventory.value
                val phase = open(a)
                val stale = row(phase, x.leafA)
                unchanged(s, before, "GRAPH_READ_ONLY")
                // This single fixture-only category rename deliberately changes
                // the DB without refreshing the VM; the read-only graph remains
                // point-in-time, not authorization for the later stock query.
                withContext(Dispatchers.IO) { s.db.categoryDao().rename(x.leafA, "QA-Renamed") }
                val renamed = witness(s)
                gate(s.vm.inventory.value === displayed, "CONTROLLED_RENAME_SAME_VM")
                main { gate(a.picker.choose(stale), "ATTEMPT_STALE_GRAPH_SELECTION") }
                idle(s)
                val failed = s.vm.inventory.value
                gate(failed.hierarchySelection?.selectedId == x.leafA &&
                    failed.hierarchySelection?.rawPath?.last()?.name == "QA-Same" &&
                    failed.hierarchyFailure == HierarchyFilterFailure.SELECTION_UNAVAILABLE &&
                    failed.filterLoadFailed && !failed.loading && !failed.ownsVisibleRows &&
                    failed.visibleRowsScope == null && !failed.hasMoreInStockMatches, "STALE_PATH_TYPED_REFUSAL")
                unchanged(s, renamed, "TYPED_REFUSAL_READ_ONLY")
                val fresh = open(a)
                val current = row(fresh, x.leafA)
                gate(current.row.path.last().name == "QA-Renamed", "FRESH_GRAPH_RAW_PATH")
                main {
                    gate(!a.picker.choose(stale), "OLD_ROW_REFUSED")
                    gate(a.picker.choose(current), "FRESH_EXPLICIT_RESELECT")
                }
                idle(s)
                val chosen = requireNotNull(s.vm.inventory.value.hierarchySelection)
                gate(chosen.rawPath.last().name == "QA-Renamed", "FRESH_PATH_SELECTED")
                ready(s, x, chosen, listOf(x.first), listOf(x.zeroA))
                val clear = open(a)
                main { gate(a.picker.clear(clear), "CLEAR_CURRENT_PATH") }
                idle(s)
                ready(s, x, null, listOf(x.first, x.other), listOf(x.zeroA, x.zeroOnly))
                gate(a.reads == 3 && a.applies == 2 && a.clears == 1, "STALE_RECOVERY_COUNTS")
                unchanged(s, renamed, "STALE_RESELECT_CLEAR_READ_ONLY")
            }
        }
    }
}
