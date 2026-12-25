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
import org.junit.Test
import java.io.File

/** Real Next MainViewModel and its own singleton Room DB; no Activity/UI, camera or network.
 * Each declared method requires a separate virgin, owned disposable emulator sandbox. */
class HierarchyFilterViewModelRoomTest {
    private val at = 1764979200123L
    private data class Session(val vm: MainViewModel, val store: ViewModelStore, val db: AppDatabase)
    private data class Seed(val a: Long, val leaf: Long, val b: Long, val leafB: Long,
        val active: List<Long>, val used: Long, val other: Long, val uncategorized: Long)

    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_HIERARCHY_VM_" + stage)
    }
    private fun marker(stage: String) = println("QA_HIERARCHY_VM_" + stage)
    private suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main.immediate) { block() }
    private suspend fun waitFor(stage: String, predicate: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 30_000L
        while (!predicate()) {
            gate(SystemClock.elapsedRealtime() < until, stage)
            delay(20)
        }
    }
    private suspend fun idle(s: Session, stage: String) =
        waitFor(stage) { s.vm.viewModelScope.coroutineContext[Job]?.children?.none { !it.isCompleted } == true }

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
        val vm = withContext(Dispatchers.Main.immediate) {
            ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[MainViewModel::class.java]
        }
        val lifetime = requireNotNull(vm.viewModelScope.coroutineContext[Job])
        try {
            val db = AppDatabase.get(c)
            val s = Session(vm, store, db)
            idle(s, "STARTUP_IDLE")
            val initial = vm.inventory.value
            gate(initial.ownsVisibleRows && !initial.loading && !initial.filterLoadFailed &&
                initial.hierarchySelection == null && initial.selectedCat == null &&
                initial.items.isEmpty() && initial.usedUp.isEmpty() && initial.inStockKinds == 0 &&
                initial.totalQty == 0.0 && initial.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                initial.expiredDialogShown && initial.expiredOnLaunch.isEmpty() &&
                vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable,
                "STARTUP_READY")
            marker("VIRGIN_STARTUP_READY")
            block(s)
        } finally {
            main { store.clear() }
            withTimeout(30_000) { lifetime.join() }
        }
    }

    private suspend fun seed(s: Session, n: Int): Seed = withContext(Dispatchers.IO) {
        s.db.withTransaction {
            val cats = s.db.categoryDao()
            val items = s.db.itemDao()
            val a = cats.insert(CategoryEntity(name = "QA-Root-A", sort = 9001, createdAt = at))
            val leaf = cats.insert(CategoryEntity(name = "QA-Same-Leaf", parentId = a, depth = 2, createdAt = at))
            val b = cats.insert(CategoryEntity(name = "QA-Root-B", sort = 9002, createdAt = at))
            val leafB = cats.insert(CategoryEntity(name = "QA-Same-Leaf", parentId = b, depth = 2, createdAt = at))
            suspend fun insert(name: String, cat: Long?, quantity: Double, whenAt: Long,
                spec: String = "", code: String? = null, deleted: Boolean = false): Long =
                items.insert(ItemEntity(name = name, categoryId = cat, quantity = quantity,
                    createdAt = at, updatedAt = whenAt, spec = spec, barcode = code,
                    deletedAt = if (deleted) at else null))
            val active = (1..n).map { index ->
                insert("QA-Item-$index", leaf, 1.0, at + index,
                    spec = if (index == 1) "QA-%_!" else "",
                    code = if (index == 1) "00123" else null)
            }
            val used = insert("QA-Zero", leaf, 0.0, at)
            insert("QA-Deleted", leaf, 9.0, at, deleted = true)
            val other = insert("QA-Other", leafB, 2.0, at, spec = "QA-%_!", code = "00123")
            val uncategorized = insert("QA-Uncategorized", null, 3.0, at)
            // One same-leaf name in each independent branch, one zero, one deleted and one null category.
            Seed(a, leaf, b, leafB, active.reversed(), used, other, uncategorized)
        }
    }

    private suspend fun witness(s: Session): ByteArray = withContext(Dispatchers.IO) {
        RecoveryCapture(s.db).capture("QA-HIERARCHY-VM", at)
    }
    private suspend fun unchanged(s: Session, baseline: ByteArray, stage: String) =
        gate(witness(s).contentEquals(baseline), stage)
    private suspend fun select(s: Session, id: Long): HierarchyFilterSelection {
        val graph = s.vm.readCategoryHierarchy()
        gate(graph is CategoryHierarchyObservation.Ready, "GRAPH_READY")
        val rows = (graph as CategoryHierarchyObservation.Ready).hierarchy.rows
        return requireNotNull(HierarchyFilterSelection.from(rows.single { it.category.id == id }))
    }
    private suspend fun apply(s: Session, selection: HierarchyFilterSelection) {
        main { gate(s.vm.applyHierarchySelection(s.vm.inventory.value, selection), "APPLY_CURRENT") }
    }
    private suspend fun ready(s: Session, selection: HierarchyFilterSelection?, category: Long?,
        ids: List<Long>, zeroIds: List<Long>, hasMore: Boolean = false, size: Int = 100, keyword: String = "") {
        idle(s, "READY_IDLE")
        val v = s.vm.inventory.value
        gate(!v.loading && !v.filterLoadFailed && v.ownsVisibleRows && v.hierarchyFailure == null &&
            v.hierarchySelection == selection && v.selectedCat == category && v.keyword == keyword &&
            v.requestedWindowLimit == size && v.hasMoreInStockMatches == hasMore &&
            v.items.map { it.id } == ids && v.usedUp.map { it.id } == zeroIds &&
            v.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
            v.expiredDialogShown && v.expiredOnLaunch.isEmpty(), "READY_SCOPE_ROWS")
    }
    private fun globals(s: Session, seed: Seed, n: Int, total: Double = n + 5.0) {
        val v = s.vm.inventory.value
        gate(v.inStockKinds == n + 2 && v.totalQty == total &&
            v.lowCount == 0 && v.expiringCount == 0 && v.recent.isEmpty() &&
            v.cats.associate { it.id to it.count } == mapOf(seed.a to n, seed.b to 1),
            "GLOBAL_SUMMARIES")
    }

    @Test fun actualHierarchyScopePrefixAndGlobals() = runBlocking {
        withSession { s ->
            val x = seed(s, 501)
            val before = witness(s)
            main { s.vm.refreshInventory() }
            idle(s, "INITIAL_DATA_REFRESH")
            globals(s, x, 501)
            val leaf = select(s, x.leaf)
            val otherLeaf = select(s, x.leafB)
            gate(leaf != otherLeaf && leaf.rawPath.last().name == otherLeaf.rawPath.last().name, "EXACT_PATH_IDENTITY")
            apply(s, leaf)
            for (size in listOf(100, 200, 300, 400, 500)) {
                ready(s, leaf, null, x.active.take(size), listOf(x.used), true, size)
                globals(s, x, 501)
                val displayed = s.vm.inventory.value
                main { s.vm.showMoreInventory(displayed) }
                if (size < 500) {
                    val after = s.vm.inventory.value
                    main { s.vm.showMoreInventory(displayed) }
                    gate(s.vm.inventory.value.requestedWindowLimit == size + 100 &&
                        after.requestedWindowLimit == size + 100, "STALE_WINDOW_IGNORED")
                } else gate(s.vm.inventory.value === displayed, "CAP_NO_READ")
            }
            main { s.vm.setKeyword("00123") }
            ready(s, leaf, null, listOf(x.active.last()), emptyList(), keyword = "00123")
            main { s.vm.setKeyword("%_!") }
            ready(s, leaf, null, listOf(x.active.last()), emptyList(), keyword = "%_!")
            main { s.vm.setKeyword("0123") }
            ready(s, leaf, null, emptyList(), emptyList(), keyword = "0123")
            main { s.vm.setKeyword("") }
            ready(s, leaf, null, x.active.take(100), listOf(x.used), true)
            val stale = s.vm.inventory.value
            main {
                s.vm.toggleUsedUp()
                s.vm.toggleGroup(x.a)
                gate(!s.vm.applyHierarchySelection(stale, otherLeaf), "STALE_PICK_REJECTED")
                s.vm.setCategory(x.b)
            }
            ready(s, null, x.b, listOf(x.other), emptyList())
            main { s.vm.setKeyword("00123"); s.vm.setCategory(null) }
            ready(s, null, null, listOf(x.active.last(), x.other), emptyList(), keyword = "00123")
            gate(s.vm.inventory.value.usedUpExpanded && x.a in s.vm.inventory.value.collapsedRoots, "COLLAPSE_RETAINED")
            globals(s, x, 501)
            unchanged(s, before, "PREFIX_READ_ONLY")
            marker("PREFIX_GLOBALS_PASS")
        }
    }

    private suspend fun refused(s: Session, selection: HierarchyFilterSelection, reason: HierarchyFilterFailure,
        keyword: String = "") {
        idle(s, "REFUSAL_IDLE")
        val v = s.vm.inventory.value
        gate(v.hierarchySelection == selection && v.selectedCat == null && v.keyword == keyword &&
            !v.loading && v.filterLoadFailed && !v.ownsVisibleRows &&
            v.visibleRowsScope == null && !v.hasMoreInStockMatches && v.hierarchyFailure == reason,
            "TYPED_REFUSAL")
    }

    @Test fun actualTypedRefusalAndPassiveGlobalRefresh() = runBlocking {
        withSession { s ->
            val x = seed(s, 2)
            val base = witness(s)
            val path = select(s, x.leaf)
            apply(s, path)
            ready(s, path, null, x.active, listOf(x.used))
            unchanged(s, base, "READY_READ_ONLY")
            withContext(Dispatchers.IO) { s.db.categoryDao().rename(x.leaf, "QA-Renamed") }
            val renamed = witness(s)
            main { s.vm.refreshInventory() }
            refused(s, path, HierarchyFilterFailure.SELECTION_UNAVAILABLE)
            unchanged(s, renamed, "STALE_PATH_READ_ONLY")
            withContext(Dispatchers.IO) {
                s.db.withTransaction {
                    s.db.categoryDao().rename(x.leaf, "QA-Same-Leaf")
                    val other = requireNotNull(s.db.itemDao().getById(x.other))
                    s.db.itemDao().update(other.copy(quantity = 4.0))
                }
            }
            val restored = witness(s)
            main { s.vm.refreshInventory() }
            refused(s, path, HierarchyFilterFailure.SELECTION_UNAVAILABLE)
            globals(s, x, 2, 9.0)
            main { s.vm.setKeyword("00123") }
            refused(s, path, HierarchyFilterFailure.SELECTION_UNAVAILABLE, "00123")
            unchanged(s, restored, "PASSIVE_LATCH_READ_ONLY")
            gate(select(s, x.leaf) == path, "FRESH_EXACT_PATH")
            apply(s, select(s, x.leaf))
            ready(s, path, null, listOf(x.active.last()), emptyList(), keyword = "00123")
            main { s.vm.setKeyword("") }
            ready(s, path, null, x.active, listOf(x.used))
            unchanged(s, restored, "EXPLICIT_RESELECT_READ_ONLY")
            val extras = withContext(Dispatchers.IO) {
                s.db.withTransaction {
                    val dao = s.db.categoryDao()
                    val count = dao.listAll().size
                    gate(count < 500, "CAP_SEED_BOUNDED")
                    (1..(501 - count)).map { i ->
                        dao.insert(CategoryEntity(name = "QA-Extra-$i", createdAt = at))
                    }
                }
            }
            val capped = witness(s)
            main { s.vm.refreshInventory() }
            refused(s, path, HierarchyFilterFailure.TOO_MANY_CATEGORIES)
            unchanged(s, capped, "CAP_READ_ONLY")
            withContext(Dispatchers.IO) {
                s.db.withTransaction { extras.forEach { s.db.categoryDao().deleteById(it) } }
            }
            val uncapped = witness(s)
            main { s.vm.refreshInventory() }
            refused(s, path, HierarchyFilterFailure.TOO_MANY_CATEGORIES)
            globals(s, x, 2, 9.0)
            unchanged(s, uncapped, "CAP_LATCH_READ_ONLY")
            main { s.vm.setCategory(null) }
            ready(s, null, null, x.active + x.other + x.uncategorized, listOf(x.used))
            unchanged(s, uncapped, "CLEAR_READ_ONLY")
            marker("TYPED_LATCH_PASS")
        }
    }

    @Test fun actualStateFlowReentryAndIndependentFields() = runBlocking {
        withSession { s ->
            val x = seed(s, 2)
            val before = witness(s)
            val path = select(s, x.leaf)
            var admission = 0
            var result = 0
            lateinit var observer: Job
            main {
                observer = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
                    s.vm.inventory.collect { v ->
                        gate(Looper.myLooper() == Looper.getMainLooper(), "OBSERVER_MAIN")
                        if (v.loading && v.hierarchySelection == path && admission == 0) {
                            admission++
                            s.vm.toggleUsedUp()
                        } else if (v.ownsVisibleRows && !v.loading && v.hierarchySelection == path && result == 0) {
                            result++
                            s.vm.toggleGroup(x.a)
                        } else if (v.loading && v.hierarchySelection == null && v.keyword == "QA-Other" && admission == 1) {
                            admission++
                            s.vm.toggleUsedUp()
                        } else if (v.ownsVisibleRows && !v.loading && v.hierarchySelection == null &&
                            v.keyword == "QA-Other" && result == 1) {
                            result++
                            s.vm.toggleGroup(x.b)
                        }
                    }
                }
            }
            try {
                apply(s, path)
                ready(s, path, null, x.active, listOf(x.used))
                gate(admission == 1 && result == 1 && s.vm.inventory.value.usedUpExpanded &&
                    x.a in s.vm.inventory.value.collapsedRoots, "HIERARCHY_REENTRY_FIELDS")
                main { s.vm.setCategory(null); s.vm.setKeyword("QA-Other") }
                ready(s, null, null, listOf(x.other), emptyList(), keyword = "QA-Other")
                gate(admission == 2 && result == 2 && !s.vm.inventory.value.usedUpExpanded &&
                    s.vm.inventory.value.collapsedRoots.containsAll(listOf(x.a, x.b)), "LEGACY_REENTRY_FIELDS")
            } finally { observer.cancelAndJoin() }
            main { s.vm.setKeyword("") }
            idle(s, "CLEAR_KEYWORD_IDLE")
            var transitions = 0
            lateinit var reentry: Job
            main {
                reentry = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
                    s.vm.inventory.collect { v ->
                        if (v.loading && v.hierarchySelection == path && transitions == 0) {
                            transitions++
                            s.vm.setCategory(x.b)
                            gate(s.vm.applyHierarchySelection(s.vm.inventory.value, path), "NEW_B_ACCEPTED")
                        }
                    }
                }
            }
            try {
                // First B may be refused because the observer synchronously chose C then B.
                main { s.vm.applyHierarchySelection(s.vm.inventory.value, path) }
                ready(s, path, null, x.active, listOf(x.used))
                gate(transitions == 1, "B_C_B_REENTRY")
            } finally { reentry.cancelAndJoin() }
            globals(s, x, 2)
            unchanged(s, before, "REENTRY_READ_ONLY")
            marker("STATEFLOW_REENTRY_PASS")
        }
    }

    @Test fun actualHeldWriterLatestAndCancellation() = runBlocking {
        withSession { s ->
            val x = seed(s, 2)
            val before = witness(s)
            val path = select(s, x.leaf)
            val other = select(s, x.leafB)
            var cAdmitted = false
            var stalePublished = false
            lateinit var observer: Job
            main {
                observer = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
                    s.vm.inventory.collect { v ->
                        gate(Looper.myLooper() == Looper.getMainLooper(), "HELD_OBSERVER_MAIN")
                        if (v.loading && v.hierarchySelection == other) cAdmitted = true
                        if (cAdmitted && v.ownsVisibleRows && v.hierarchySelection == path) stalePublished = true
                    }
                }
            }
            try {
                coroutineScope {
                    val entered = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    val writer = launch(Dispatchers.IO) { s.db.withTransaction {
                        entered.complete(Unit)
                        withTimeout(30_000) { release.await() }
                    } }
                    try {
                        withTimeout(30_000) { entered.await() }
                        apply(s, path)
                        gate(s.vm.inventory.value.loading && s.vm.inventory.value.hierarchySelection == path, "HELD_B_LOADING")
                        apply(s, other)
                        gate(s.vm.inventory.value.loading && s.vm.inventory.value.hierarchySelection == other, "HELD_C_LOADING")
                    } finally { release.complete(Unit); writer.join() }
                }
                ready(s, other, null, listOf(x.other), emptyList())
                gate(cAdmitted && !stalePublished, "HELD_NO_STALE_ROWS")
            } finally { observer.cancelAndJoin() }
            unchanged(s, before, "LATEST_READ_ONLY")
            val lifetime = requireNotNull(s.vm.viewModelScope.coroutineContext[Job])
            coroutineScope {
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val writer = launch(Dispatchers.IO) { s.db.withTransaction {
                    entered.complete(Unit)
                    withTimeout(30_000) { release.await() }
                } }
                var frozen: InventoryUiState? = null
                try {
                    withTimeout(30_000) { entered.await() }
                    main {
                        s.vm.refreshInventory()
                        val v = s.vm.inventory.value
                        gate(v.loading && !v.ownsVisibleRows && v.hierarchySelection == other, "CANCEL_LOADING")
                        s.store.clear()
                        frozen = s.vm.inventory.value
                    }
                } finally { release.complete(Unit); writer.join() }
                withTimeout(30_000) { lifetime.join() }
                gate(s.vm.inventory.value === frozen, "CANCEL_NO_LATE_PUBLICATION")
            }
            unchanged(s, before, "CANCEL_READ_ONLY")
            marker("HELD_LATEST_CANCEL_PASS")
        }
    }
}
