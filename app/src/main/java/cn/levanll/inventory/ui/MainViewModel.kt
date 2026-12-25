package cn.levanll.inventory.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.data.dao.CategoryPick
import cn.levanll.inventory.data.dao.CategoryStat
import cn.levanll.inventory.data.dao.ItemWithCategory
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.domain.AppException
import cn.levanll.inventory.domain.BarcodeLookupService
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.domain.CategoryHierarchyObservation
import cn.levanll.inventory.domain.CategoryHierarchyReader
import cn.levanll.inventory.domain.HierarchyStockObservation
import cn.levanll.inventory.domain.ClassifyService
import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.domain.DetailRow
import cn.levanll.inventory.domain.ErrCode
import cn.levanll.inventory.domain.InboundResult
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.InventorySearchWindow
import cn.levanll.inventory.domain.InventoryWindowLimits
import cn.levanll.inventory.domain.ItemJournalObservation
import cn.levanll.inventory.domain.ItemJournalReader
import cn.levanll.inventory.domain.RemovedItemObservation
import cn.levanll.inventory.domain.RemovedItemReader
import cn.levanll.inventory.domain.MonthItemRow
import cn.levanll.inventory.domain.MonthOverview
import cn.levanll.inventory.domain.PhysicalCountService
import cn.levanll.inventory.domain.RestockObservation
import cn.levanll.inventory.domain.RestockReader
import cn.levanll.inventory.domain.ExpiryReviewObservation
import cn.levanll.inventory.domain.ExpiryReviewReader
import cn.levanll.inventory.domain.recovery.RecoveryLocalObservation
import cn.levanll.inventory.domain.recovery.RecoveryLocalReview
import cn.levanll.inventory.domain.StatsService
import cn.levanll.inventory.domain.UpdateChecker
import cn.levanll.inventory.domain.UpdateDownloader
import cn.levanll.inventory.domain.UpdateInfo
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.domain.startOfDay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal sealed interface InboundSaveCompletion {
    data class Saved(
        val result: InboundResult,
        val submittedName: String,
        val ownsForm: Boolean
    ) : InboundSaveCompletion

    data class DetachedFailure(val message: String) : InboundSaveCompletion
}

enum class LaunchExpiryDecision { PENDING, RESOLVED, UNAVAILABLE }

data class InventoryFilterScope(
    val keyword: String,
    val categoryId: Long?,
    val windowLimit: Int = InventoryWindowLimits.INITIAL,
    val hierarchySelection: HierarchyFilterSelection? = null
) {
    internal val valid: Boolean get() = InventoryWindowLimits.valid(windowLimit) &&
        (hierarchySelection == null || categoryId == null)
}

/** 库存页 UI 状态 */
data class InventoryUiState(
    val items: List<ItemWithCategory> = emptyList(),
    val cats: List<CategoryStat> = emptyList(),
    val recent: List<ItemWithCategory> = emptyList(),
    val lowCount: Int = 0,
    val expiringCount: Int = 0,
    val totalQty: Double = 0.0,
    val inStockKinds: Int = 0,
    val keyword: String = "",
    val selectedCat: Long? = null,
    val requestedWindowLimit: Int = InventoryWindowLimits.INITIAL,
    val hasMoreInStockMatches: Boolean = false,
    val loading: Boolean = true,
    /** 启动时的已过期清单，非空则弹窗 */
    val expiredOnLaunch: List<ItemWithCategory> = emptyList(),
    val expiredDialogShown: Boolean = false,
    /**
     * 已折叠的一级分类 id。
     *
     * 用「折叠集合」而不是「展开集合」：默认全部展开是符合直觉的初始状态，
     * 新出现的分类也默认展开；只有用户主动折叠的才进集合。
     */
    val collapsedRoots: Set<Long> = emptySet(),
    /**
     * 「已用完」分区的商品：数量归零但用户选择保留的。
     *
     * 单独存放而不是混进 items：主列表是「现在有什么」，
     * 已用完是「曾经有什么」。混在一起会把主列表撑长，
     * 而完全不可见又让「保留记录」这个选项没有意义。
     */
    val usedUp: List<ItemWithCategory> = emptyList(),
    /** 「已用完」分区是否展开，默认折叠，不打扰主列表 */
    val usedUpExpanded: Boolean = false,
    val visibleRowsScope: InventoryFilterScope? = null,
    val filterLoadFailed: Boolean = false,
    // An empty list is not a successful expiry decision until the first read returns.
    val launchExpiryDecision: LaunchExpiryDecision = LaunchExpiryDecision.PENDING,
    val hierarchySelection: HierarchyFilterSelection? = null,
    val hierarchyFailure: HierarchyFilterFailure? = null
) {
    internal val filterScope: InventoryFilterScope get() = InventoryFilterScope(keyword, selectedCat, requestedWindowLimit, hierarchySelection)
    val ownsVisibleRows: Boolean get() = filterScope.valid && visibleRowsScope == filterScope &&
        (hierarchySelection == null || hierarchyFailure == null)
    internal val allowsRestockAfterExpiry: Boolean get() =
        launchExpiryDecision == LaunchExpiryDecision.RESOLVED && expiredDialogShown && expiredOnLaunch.isEmpty()
}

/** 条码改名冲突：让用户决定这个条码从此关联谁 */
data class BarcodeConflictState(
    val barcode: String,
    val oldName: String,
    val newName: String,
    val oldItemId: Long
)

/** 入库页 UI 状态 */
data class InboundUiState(
    val name: String = "",
    val spec: String = "",
    val unit: String = "件",
    val qty: Double = 1.0,
    val categoryId: Long? = null,
    val categoryPath: String = "",
    val needConfirm: Boolean = false,
    val suggests: List<ItemWithCategory> = emptyList(),
    val allCats: List<CategoryPick> = emptyList(),
    val existingItemId: Long? = null,
    val saving: Boolean = false,
    val selectingSuggestion: Boolean = false,
    val lowThresholdText: String = "",
    val dupPayload: InboundDuplicateDecision? = null,
    val expiryBatchConflict: Boolean = false,
    // ---- 扫码 ----
    val barcode: String? = null,
    val showScanner: Boolean = false,
    val scanSuggestion: BarcodeLookupService.ProductInfo? = null,
    val lookingUp: Boolean = false,
    // ---- 保质期 ----
    val expiryEnabled: Boolean = false,
    val productionDate: Long? = null,
    val shelfLifeDays: Int? = null,
    // ---- 条码改名冲突 ----
    val nameConflict: BarcodeConflictState? = null,
    val blockedConflictBarcodes: Set<String> = emptySet(),
    val initializing: Boolean = false,
    val openError: InboundOpenError? = null
)

enum class InboundOpenError { PRESET_UNAVAILABLE, READ_FAILED, BARCODE_REOPEN_REQUIRED }

/** 月度统计页状态 */
enum class StatsTab { INVENTORY, CONSUMPTION }

data class StatsUiState(
    val tab: StatsTab = StatsTab.INVENTORY,
    val month: YearMonth = YearMonth.now(),
    val availableMonths: List<YearMonth> = emptyList(),
    val overview: MonthOverview = MonthOverview(),
    val rows: List<MonthItemRow> = emptyList(),
    val loading: Boolean = true,
    val outboundRecordMoMPercent: Double? = null,
    val detail: StatsDetailPhase = StatsDetailPhase.Closed(),
    val overviewLoadFailed: Boolean = false
) {
    // Retain the existing read-only detail row accessor used by count regression tests.
    val detailRows: List<DetailRow> get() = (detail as? StatsDetailPhase.Ready)?.rows.orEmpty()
}

/** 分类管理页状态（三级分类增删改） */
data class CategoryManageState(
    val cats: List<CategoryPick> = emptyList(),
    val editing: Boolean = false,
    val editingId: Long? = null,
    val parentId: Long? = null,
    val parentPath: String = "",
    val inputName: String = "",
    val error: String? = null
)

/** 设置面板状态 */
data class SettingsUiState(
    /**
     * 是否允许检查更新。
     *
     * null 有歧义，不能单独用来判断"要不要弹询问框"：
     *   - 尚未从磁盘加载（冷启动第一帧）
     *   - 加载完了，但用户确实还没表态过
     * 两者都是 null，于是每次冷启动都会先闪一下询问框。
     * 用 [consentLoaded] 区分：只有"已加载 且 仍为 null"才该弹。
     */
    val updateCheckEnabled: Boolean? = null,
    val updateChannelAvailable: Boolean = false,
    /** 同意状态是否已从磁盘读出。false 表示还在加载，此时不应弹任何询问框 */
    val consentLoaded: Boolean = false,
    val checking: Boolean = false,
    /** 检测到的新版本；null 表示已是最新或还没查过 */
    val newVersion: UpdateInfo? = null,
    val currentVersion: String = "",
    val currentCode: Int = 0,
    /** 上次检查的结果提示，用于「立即检查」后的反馈 */
    val lastCheckMessage: String? = null
)

/** 更新下载状态 */
sealed class DownloadUiState {
    object Idle : DownloadUiState()
    data class Running(val percent: Int, val done: Long, val total: Long) : DownloadUiState()
    object Verifying : DownloadUiState()
    /** 需要先授权「安装未知应用」 */
    object NeedInstallPermission : DownloadUiState()
    data class Failed(val message: String) : DownloadUiState()
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val db = AppDatabase.get(app)
    private val inv = InventoryService(db)
    private val cls = ClassifyService(db)
    private val stats = StatsService(db)
    private val physicalCountService = PhysicalCountService(db)
    private val countController = PhysicalCountUiController(
        scope = viewModelScope,
        preview = { id -> withContext(Dispatchers.IO) { physicalCountService.preview(id) } },
        apply = { expected, cents -> withContext(Dispatchers.IO) { physicalCountService.confirm(expected, cents) } },
        refreshReadOnly = { ownsPhase -> refreshAfterPhysicalCount(ownsPhase) }
    )
    internal val physicalCountDialog = countController.state
    private val barcodeLookup = BarcodeLookupService(db)
    private val catSvc = CategoryService(db)
    private val updateChecker = UpdateChecker(app)
    private val updateDownloader = UpdateDownloader(app)

    private val _inventory = MutableStateFlow(InventoryUiState())
    private val inventoryRefresh = InventoryRefreshGate()
    val inventory: StateFlow<InventoryUiState> = _inventory.asStateFlow()

    private val _inbound = MutableStateFlow(InboundUiState())
    val inbound: StateFlow<InboundUiState> = _inbound.asStateFlow()

    private val _stats = MutableStateFlow(StatsUiState())
    val statsState: StateFlow<StatsUiState> = _stats.asStateFlow()
    private val statsDetailController = StatsDetailController(
        scope = viewModelScope,
        current = { _stats.value },
        publish = { phase -> _stats.value = _stats.value.copy(detail = phase) },
        read = { request ->
            withContext(Dispatchers.IO) {
                when (val target = request.target) {
                    StatsDetailTarget.WholeMonth -> stats.detailOfMonth(request.month)
                    is StatsDetailTarget.Item -> stats.detailOfItem(target.id, request.month)
                }
            }
        }
    )

    private val _catManage = MutableStateFlow(CategoryManageState())
    val catManage: StateFlow<CategoryManageState> = _catManage.asStateFlow()

    private val _settings = MutableStateFlow(SettingsUiState())
    val settings: StateFlow<SettingsUiState> = _settings.asStateFlow()

    private val _download = MutableStateFlow<DownloadUiState>(DownloadUiState.Idle)
    val download: StateFlow<DownloadUiState> = _download.asStateFlow()

    /** 正在下载时的协程，取消用 */
    private var downloadJob: Job? = null

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    fun showToast(msg: String) { _toast.value = msg }
    fun clearToast() { _toast.value = null }

    private val launchExpiryClaim = LaunchExpiryClaim()

    init {
        viewModelScope.launch {
            // 种子：全新安装补全三级分类；从旧版升级补齐缺失的三级
            // 顺带清理升级后残留的安装包（续期 24h，见 UpdateDownloader.cleanupStale）
            withContext(Dispatchers.IO) {
                SeedData.ensureSeeded(db)
                updateDownloader.cleanupStale()
            }
            initUpdateState()
            refreshInventory()
            refreshStats()
            // 进入应用即检查已过期商品，非空则弹窗提醒
            checkExpiredOnLaunch()
            // 更新检查放在最后，异步执行，不阻塞首屏
            autoCheckForUpdate()
        }
    }

    /**
     * 启动时检查已过期商品。
     * 只在应用首次进入时弹一次，避免每次回前台都打扰。
     */
    private fun checkExpiredOnLaunch() {
        val owner = launchExpiryClaim.claim() ?: return
        viewModelScope.launch {
            try {
                val expired = withContext(Dispatchers.IO) { inv.listExpired() }
                currentCoroutineContext().ensureActive()
                val live = currentCoroutineContext().isActive && viewModelScope.isActive
                launchExpiryClaim.resolved(owner, live, _inventory.value, expired)?.let {
                    _inventory.value = it
                }
            } catch (e: CancellationException) {
                // A cancelled owner must not publish. A local CE from an otherwise
                // active operation remains unavailable, never an empty success.
                val live = currentCoroutineContext().isActive && viewModelScope.isActive
                launchExpiryClaim.unavailable(owner, live, _inventory.value)?.let {
                    _inventory.value = it
                }
                throw e
            } catch (e: Exception) {
                val live = currentCoroutineContext().isActive && viewModelScope.isActive
                launchExpiryClaim.unavailable(owner, live, _inventory.value)?.let {
                    _inventory.value = it
                }
                // Preserve existing startup error propagation; do not retry.
                throw e
            }
        }
    }

    fun dismissExpiredDialog() {
        _inventory.value = _inventory.value.copy(expiredOnLaunch = emptyList())
    }

    // ==========================================================
    // 库存页
    // ==========================================================

    /** The caller owns this one read's lifecycle. No inventory refresh or write. */
    internal suspend fun readRestockNeeds(): RestockObservation = withContext(Dispatchers.IO) {
        RestockReader(db).observe()
    }

    /** One explicit read of the global expiry review; no stock/alert refresh. */
    internal suspend fun readExpiryReview(): ExpiryReviewObservation = withContext(Dispatchers.IO) {
        ExpiryReviewReader(db).observe()
    }

    /** The selected screen owns this one exact item read; no stock or stats mutation. */
    internal suspend fun readItemJournal(itemId: Long): ItemJournalObservation = withContext(Dispatchers.IO) {
        ItemJournalReader(db).observe(itemId)
    }

    /** Explicit caller-owned global retained removed-item read. No history or restore. */
    internal suspend fun readRemovedItems(): RemovedItemObservation = withContext(Dispatchers.IO) {
        RemovedItemReader(db).observe()
    }

    /** Explicit caller-owned read of the existing local recovery contract, never a file or restore. */
    internal suspend fun readLocalRecoveryReview(): RecoveryLocalObservation {
        val version = settings.value.currentVersion
        if (version.isBlank()) return RecoveryLocalObservation.Unavailable
        return RecoveryLocalReview(db).observe(version)
    }

    /** Read-only category graph for a future explicitly owned picker. */
    internal suspend fun readCategoryHierarchy(): CategoryHierarchyObservation = withContext(Dispatchers.IO) {
        CategoryHierarchyReader(db).observe()
    }

    fun refreshInventory() {
        val request = beginInventoryRefresh() ?: return
        viewModelScope.launch { refreshInventoryRead(request) }
    }

    private fun admitInventory(
        expected: InventoryUiState, intended: InventoryUiState
    ): InventoryRefreshGate.Request? = admitInventoryRead(
        inventoryRefresh, expected, intended, { _inventory.value }, { _inventory.value = it }
    )

    private fun beginInventoryRefresh(): InventoryRefreshGate.Request? {
        val filter = _inventory.value
        return admitInventory(filter, intendedInventoryRefresh(filter))
    }

    private fun startIntendedInventory(expected: InventoryUiState, intended: InventoryUiState): Boolean {
        val request = admitInventory(expected, intended) ?: return false
        viewModelScope.launch { refreshInventoryRead(request) }
        return true
    }

    private fun publishInventory(
        request: InventoryRefreshGate.Request, update: (InventoryUiState) -> InventoryUiState
    ): Boolean = publishInventoryRead(
        inventoryRefresh, request, { _inventory.value }, { _inventory.value = it }, update
    )

    private suspend fun refreshInventoryRead(request: InventoryRefreshGate.Request, countRead: Boolean = false): Boolean {
        if (request.hierarchySelection != null) return refreshHierarchyInventoryRead(request)
        var published = false
        try {
                val r = withContext(Dispatchers.IO) {
                    Quad(
                        inv.searchWindow(request.keyword, request.categoryId, request.windowLimit),
                        db.categoryDao().listRootStats(),
                        inv.listRecentUsed(),
                        inv.countLowStock(),
                        inv.totalQuantity(),
                        inv.countInStock(),
                        inv.countExpiringSoon(),
                        inv.listUsedUp(request.keyword, request.categoryId)
                    )
                }
                published = publishInventory(request) { current ->
                    // Merge into the latest state, never overwrite unrelated expiry/modal fields.
                    current.copy(
                        items = r.window.rows,
                        hasMoreInStockMatches = r.window.hasMore,
                        cats = r.cats,
                        recent = r.recent,
                        lowCount = r.low,
                        totalQty = r.total,
                        inStockKinds = r.kinds,
                        expiringCount = r.expiring,
                        usedUp = r.usedUp,
                        visibleRowsScope = request.scope,
                        loading = false,
                        filterLoadFailed = false
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (countRead && viewModelScope.isActive) inventoryRefresh.publishIfCurrent(request) {
                    _inventory.value = _inventory.value.copy(loading = false, filterLoadFailed = true)
                }
                throw e
            } catch (e: Exception) {
                inventoryRefresh.publishIfCurrent(request) {
                    val current = _inventory.value
                    if (countRead) {
                        _inventory.value = current.copy(loading = false, filterLoadFailed = true)
                    } else if (current.ownsVisibleRows) {
                        _toast.value = I18n.s("读取失败：${e.message}", "Load failed: ${e.message}")
                    } else {
                        _inventory.value = current.copy(loading = false, filterLoadFailed = true)
                    }
                }
            }
        return published
    }

    private data class GlobalInventory(
        val cats: List<CategoryStat>, val recent: List<ItemWithCategory>,
        val low: Int, val total: Double, val kinds: Int, val expiring: Int
    )

    private suspend fun readGlobalInventory(): GlobalInventory = GlobalInventory(
        db.categoryDao().listRootStats(), inv.listRecentUsed(), inv.countLowStock(),
        inv.totalQuantity(), inv.countInStock(), inv.countExpiringSoon()
    )

    private fun InventoryUiState.withGlobals(global: GlobalInventory): InventoryUiState = copy(
        cats = global.cats, recent = global.recent, lowCount = global.low,
        totalQty = global.total, inStockKinds = global.kinds, expiringCount = global.expiring
    )

    private sealed interface HierarchyRefresh {
        data class Rows(val rows: HierarchyStockObservation.Ready, val global: GlobalInventory) : HierarchyRefresh
        data class GlobalsOnly(val global: GlobalInventory) : HierarchyRefresh
        data class Failure(val reason: HierarchyFilterFailure) : HierarchyRefresh
    }

    private fun hierarchyFailure(result: HierarchyStockObservation): HierarchyFilterFailure = when (result) {
        HierarchyStockObservation.InvalidRequest -> HierarchyFilterFailure.INVALID_REQUEST
        HierarchyStockObservation.SelectionUnavailable -> HierarchyFilterFailure.SELECTION_UNAVAILABLE
        HierarchyStockObservation.TooManyCategories -> HierarchyFilterFailure.TOO_MANY_CATEGORIES
        HierarchyStockObservation.TooMuchCategoryText -> HierarchyFilterFailure.TOO_MUCH_CATEGORY_TEXT
        HierarchyStockObservation.Unsupported -> HierarchyFilterFailure.UNSUPPORTED
        HierarchyStockObservation.ReadFailed -> HierarchyFilterFailure.READ_FAILED
        is HierarchyStockObservation.Ready -> HierarchyFilterFailure.UNSUPPORTED
    }

    private fun publishHierarchyFailure(request: InventoryRefreshGate.Request, reason: HierarchyFilterFailure) {
        publishInventory(request) { current -> hierarchyFailureState(current, request, reason) }
    }

    private suspend fun refreshHierarchyInventoryRead(request: InventoryRefreshGate.Request): Boolean {
        val selection = request.hierarchySelection ?: return false
        if (!ownsInventoryRead(inventoryRefresh, request, _inventory.value)) return false
        return try {
            val read = withContext(Dispatchers.IO) {
                if (!request.hierarchyRowsAllowed) {
                    // A passive stock/count/expiry refresh may update the independent
                    // global summary, but must never re-adopt an explicitly refused path.
                    HierarchyRefresh.GlobalsOnly(readGlobalInventory())
                } else {
                    val selected = CategoryHierarchyReader(db).observeSelectedStock(
                        selection.scope, request.keyword, request.windowLimit
                    )
                    currentCoroutineContext().ensureActive()
                    if (selected is HierarchyStockObservation.Ready) {
                        if (selected.scope != selection.scope) HierarchyRefresh.Failure(HierarchyFilterFailure.UNSUPPORTED)
                        else HierarchyRefresh.Rows(selected, readGlobalInventory())
                    } else HierarchyRefresh.Failure(hierarchyFailure(selected))
                }
            }
            currentCoroutineContext().ensureActive()
            when (read) {
                is HierarchyRefresh.Rows -> publishInventory(request) { current ->
                    current.withGlobals(read.global).copy(
                        items = read.rows.active.rows, usedUp = read.rows.usedUp,
                        hasMoreInStockMatches = read.rows.active.hasMore,
                        visibleRowsScope = request.scope, loading = false, filterLoadFailed = false,
                        hierarchyFailure = null
                    )
                }
                is HierarchyRefresh.GlobalsOnly -> {
                    publishInventory(request) { current ->
                        // Row failure remains the original typed refusal, not a new
                        // selection decision; the argument is unused for global-only requests.
                        hierarchyFailureState(current.withGlobals(read.global), request,
                            HierarchyFilterFailure.READ_FAILED)
                    }
                    false // A count refresh must retain its warning: rows were not refreshed.
                }
                is HierarchyRefresh.Failure -> {
                    publishHierarchyFailure(request, read.reason)
                    false
                }
            }
        } catch (e: CancellationException) {
            if (viewModelScope.isActive) publishHierarchyFailure(request, HierarchyFilterFailure.READ_FAILED)
            throw e
        } catch (_: Exception) {
            publishHierarchyFailure(request, HierarchyFilterFailure.READ_FAILED)
            false
        }
    }

    private data class Quad(
        val window: InventorySearchWindow<ItemWithCategory>,
        val cats: List<CategoryStat>,
        val recent: List<ItemWithCategory>,
        val low: Int,
        val total: Double,
        val kinds: Int,
        val expiring: Int,
        val usedUp: List<ItemWithCategory>
    )

    /** 展开 / 折叠「已用完」分区 */
    fun toggleUsedUp() {
        _inventory.value = _inventory.value.copy(usedUpExpanded = !_inventory.value.usedUpExpanded)
    }

    /** 从「已用完」恢复入库 */
    fun restoreUsedUp(itemId: Long, itemName: String, qty: Double = 1.0) {
        viewModelScope.launch {
            try {
                val restored = withContext(Dispatchers.IO) { inv.restoreUsedUp(itemId, qty) }
                if (!restored) return@launch
                refreshInventory()
                refreshStatsIfCurrentMonth()
                _toast.value = I18n.s("已恢复「$itemName」", "Restored $itemName")
            } catch (e: AppException) {
                _toast.value = e.message
            }
        }
    }

    fun setKeyword(kw: String) {
        val current = _inventory.value
        val intended = changedInventoryKeyword(current, kw) ?: return
        startIntendedInventory(current, intended)
    }

    fun setCategory(id: Long?) {
        val current = _inventory.value
        val intended = changedInventoryFilter(current, current.keyword, id) ?: return
        startIntendedInventory(current, intended)
    }

    /** No UI entry in this tranche; only a future owned picker may supply selection. */
    internal fun applyHierarchySelection(displayed: InventoryUiState, selection: HierarchyFilterSelection): Boolean {
        val current = _inventory.value
        if (displayed !== current) return false
        val intended = changedHierarchyFilter(current, selection) ?: return true
        return startIntendedInventory(current, intended)
    }

    /** Only the currently rendered, successful window can request one expansion. */
    internal fun showMoreInventory(displayed: InventoryUiState) {
        val current = _inventory.value
        val intended = expandedInventoryWindow(displayed, current) ?: return
        startIntendedInventory(current, intended)
    }

    /** 折叠 / 展开某个一级分类 */
    fun toggleGroup(rootId: Long) {
        val cur = _inventory.value.collapsedRoots
        _inventory.value = _inventory.value.copy(
            collapsedRoots = if (rootId in cur) cur - rootId else cur + rootId
        )
    }

    /** 全部折叠 / 全部展开 */
    fun setAllCollapsed(collapse: Boolean) {
        val roots = _inventory.value.cats.map { it.id }.toSet()
        _inventory.value = _inventory.value.copy(
            collapsedRoots = if (collapse) roots else emptySet()
        )
    }

    fun dismissLowStockBar() {
        _inventory.value = _inventory.value.copy(lowCount = 0)
    }

    fun dismissExpiringBar() {
        _inventory.value = _inventory.value.copy(expiringCount = 0)
    }

    /** The clicked row must belong to the current visible filter. The
     * controller then reads an independent fresh transaction preview. */
    internal fun openPhysicalCount(row: ItemWithCategory) {
        val current = _inventory.value
        if (!current.ownsVisibleRows || current.expiredOnLaunch.isNotEmpty()) return
        val clicked = CountEntry.from(row)
        val live = (current.items.asSequence() + current.usedUp.asSequence())
            .filter { it.id == row.id }.take(2).toList()
        if (live.size != 1 || CountEntry.from(live.single()) != clicked) return
        countController.open(clicked)
    }

    internal fun editPhysicalCount(owner: Long, text: String) = countController.edit(owner, text)
    internal fun confirmPhysicalCount(expected: CountDialogState.Ready) = countController.confirm(expected)
    internal fun recheckPhysicalCount(expected: CountDialogState.Refused) = countController.recheck(expected)
    internal fun refreshPhysicalCount(expected: CountDialogState) = countController.refresh(expected)
    internal fun closePhysicalCount(owner: Long) = countController.close(owner)

    fun adjustQty(itemId: Long, delta: Double, onZero: (ItemWithCategory) -> Unit = {}) {
        val item = _inventory.value.items.firstOrNull { it.id == itemId } ?: return
        val next = item.quantity + delta
        if (next < 0) {
            _toast.value = I18n.s("已经是 0 了", "Already 0")
            return
        }
        viewModelScope.launch {
            try {
                val after = withContext(Dispatchers.IO) { inv.adjustQuantity(itemId, delta) }
                refreshInventory()
                refreshStatsIfCurrentMonth()
                if (after <= 0.0 && delta < 0) {
                    onZero(item)
                    // 归零后弹窗可能被「保留记录」关掉。此时商品应从主列表
                    // 移到「已用完」分区 —— 但上面那次 refreshInventory 的查询
                    // 早于本次写入，查不到它。补一次，让两个分区都到位。
                    refreshInventory()
                }
            } catch (e: AppException) {
                _toast.value = e.message
            }
        }
    }

    fun deleteZeroItem(itemId: Long, itemName: String) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { inv.deleteZeroItem(itemId) }
                refreshInventory()
                refreshStatsIfCurrentMonth()
                _toast.value = I18n.s("已删除「$itemName」", "Deleted $itemName")
            } catch (e: AppException) {
                _toast.value = e.message
            }
        }
    }

    fun revertRecord(recordId: Long) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { inv.revertRecord(recordId) }
                refreshInventory()
                refreshStatsIfCurrentMonth()
                _toast.value = I18n.s("已撤销", "Undone")
            } catch (e: AppException) {
                _toast.value = e.message
            }
        }
    }

    // ==========================================================
    // 入库页
    // ==========================================================

    // Main-thread lifecycle: a completed save must not mutate a later form.
    private var inboundFormGeneration = 0L
    private var inboundNameLookupGeneration = 0L
    private var inboundManualCategoryGeneration = 0L
    private var inboundBarcodeLookupGeneration = 0L
    private var inboundScanAdoptionGeneration = 0L
    private var inboundRenameOperation = 0L
    private var inboundDraftRevision = 0L

    private fun publishInbound(next: InboundUiState) {
        val publication = prepareInboundDraftPublication(_inbound.value, next, inboundDraftRevision)
        inboundDraftRevision = publication.revision
        _inbound.value = publication.state
    }

    fun openInbound(presetItemId: Long? = null) {
        val generation = ++inboundFormGeneration
        publishInbound(InboundUiState(initializing = true))
        viewModelScope.launch {
            try {
                val defaults = withContext(Dispatchers.IO) { loadFormDefaults() }
                val cats = withContext(Dispatchers.IO) { catSvc.listForPick() }
                if (generation != inboundFormGeneration) return@launch
                val base = InboundUiState(
                    unit = defaults.first,
                    lowThresholdText = formatLowThresholdDefault(defaults.second),
                    allCats = cats
                )
                val ready = if (presetItemId == null) base else {
                    val item = withContext(Dispatchers.IO) { inv.getItem(presetItemId) }
                    if (generation != inboundFormGeneration) return@launch
                    if (item == null) {
                        publishInbound(InboundUiState(openError = InboundOpenError.PRESET_UNAVAILABLE))
                        return@launch
                    }
                    val path = item.categoryId?.let {
                        withContext(Dispatchers.IO) { cls.pathOf(it) }
                    } ?: ""
                    base.copy(
                        existingItemId = item.id,
                        name = item.name,
                        spec = item.spec,
                        unit = item.unit,
                        qty = 1.0,
                        categoryId = item.categoryId,
                        categoryPath = path,
                        needConfirm = false,
                        suggests = emptyList(),
                        barcode = item.barcode,
                        expiryEnabled = item.expiryEnabled,
                        productionDate = item.productionDate,
                        shelfLifeDays = item.shelfLifeDays
                    )
                }
                if (generation == inboundFormGeneration) publishInbound(ready)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == inboundFormGeneration) {
                    publishInbound(InboundUiState(openError = InboundOpenError.READ_FAILED))
                }
            }
        }
    }

    private suspend fun loadFormDefaults(): Pair<String, Double> {
        val unit = db.categoryDao().getMemo(Constants.MEMO_LAST_UNIT) ?: "件"
        val th = db.categoryDao().getMemo(Constants.MEMO_THRESHOLD)?.toDoubleOrNull() ?: 0.0
        return unit to th
    }

    /** 扫码入口：打开相机 */
    fun openScanner() {
        val s = _inbound.value
        if (s.initializing || s.openError != null || s.saving || s.nameConflict != null) return
        inboundNameLookupGeneration++
        publishInbound(s.copy(showScanner = true, suggests = emptyList(), selectingSuggestion = false))
    }

    fun closeScanner() {
        publishInbound(_inbound.value.copy(showScanner = false))
    }

    /**
     * 扫到条码。
     *
     * 三种结果的处理：
     *   1. 本地命中（LOCAL/ITEM）→ 直接进入追加模式，字段全填
     *   2. 联网命中（NET_*）→ 作为「建议」展示，用户点采用才写入
     *   3. 都查不到 → 只填条码，其余手填
     */
    fun onBarcodeScanned(code: String) {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return
        val scanState = _inbound.value
        if (scanState.initializing || scanState.openError != null || scanState.saving || scanState.nameConflict != null) return
        if (scanState.blockedConflictBarcodes.isNotEmpty()) {
            // Ignore delayed scanner delivery into a form that is no longer scanning.
            if (!scanState.showScanner || scanState.saving) return
            if (blocksConflictBarcode(scanState, trimmed)) {
                inboundBarcodeLookupGeneration++
                inboundNameLookupGeneration++
                inboundScanAdoptionGeneration++
                publishInbound(scanState.copy(
                    showScanner = false, lookingUp = false, scanSuggestion = null,
                    suggests = emptyList(), selectingSuggestion = false
                ))
                _toast.value = blockedBarcodeMessage()
                return
            }
        }
        val formGeneration = inboundFormGeneration
        val lookupGeneration = ++inboundBarcodeLookupGeneration
        inboundNameLookupGeneration++

        fun ownsRequest() = formGeneration == inboundFormGeneration &&
            lookupGeneration == inboundBarcodeLookupGeneration

        fun ownsLookup(): Boolean {
            val current = _inbound.value
            return ownsRequest() && current.barcode == trimmed && current.lookingUp
        }

        viewModelScope.launch {
            if (!ownsRequest()) return@launch
            publishInbound(_inbound.value.copy(
                showScanner = false,
                barcode = trimmed,
                suggests = emptyList(),
                selectingSuggestion = false,
                scanSuggestion = null,
                lookingUp = true
            ))

            val info = withContext(Dispatchers.IO) { barcodeLookup.lookup(trimmed) }
            if (!ownsLookup()) return@launch

            if (info == null) {
                publishInbound(_inbound.value.copy(lookingUp = false))
                _toast.value = I18n.s(
                    "未查到该条码的商品信息，请手动填写",
                    "No product found for this barcode, please fill in manually"
                )
                return@launch
            }

            if (info.source == BarcodeLookupService.Source.LOCAL ||
                info.source == BarcodeLookupService.Source.ITEM
            ) {
                val path = info.categoryId?.let {
                    withContext(Dispatchers.IO) { cls.pathOf(it) }
                } ?: info.categoryHint ?: ""
                if (!ownsLookup()) return@launch

                val item = withContext(Dispatchers.IO) { inv.getByBarcode(trimmed) }
                if (!ownsLookup()) return@launch
                publishInbound(_inbound.value.copy(
                    lookingUp = false,
                    existingItemId = item?.id,
                    name = info.name,
                    spec = item?.spec ?: info.spec ?: "",
                    unit = item?.unit ?: "件",
                    qty = 1.0,
                    categoryId = info.categoryId,
                    categoryPath = path,
                    needConfirm = false,
                    suggests = emptyList(),
                    expiryEnabled = item?.expiryEnabled ?: false,
                    productionDate = item?.productionDate,
                    shelfLifeDays = item?.shelfLifeDays
                ))
                _toast.value = if (item != null) {
                    I18n.s(
                        "识别到已有商品「${info.name}」，将追加数量",
                        "Found existing item ${info.name}, quantity will be appended"
                    )
                } else {
                    I18n.s("已从本地记录识别「${info.name}」", "Recognized ${info.name} from local records")
                }
                return@launch
            }

            // 联网结果：作为建议展示
            publishInbound(_inbound.value.copy(
                lookingUp = false,
                scanSuggestion = info
            ))
        }
    }

    /** 用户点「采用建议」：把结果写进表单，并记入本地自学习库 */
    fun applyScanSuggestion() {
        val before = _inbound.value
        val info = before.scanSuggestion ?: return
        if (before.saving) return
        val barcode = before.barcode
        val formGeneration = inboundFormGeneration
        val lookupGeneration = inboundBarcodeLookupGeneration
        val adoptionGeneration = ++inboundScanAdoptionGeneration
        val nameGeneration = ++inboundNameLookupGeneration
        val categoryGeneration = inboundManualCategoryGeneration
        publishInbound(_inbound.value.copy(suggests = emptyList(), selectingSuggestion = false))
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { cls.classify(info.name) }
            val current = _inbound.value
            if (formGeneration != inboundFormGeneration || lookupGeneration != inboundBarcodeLookupGeneration ||
                adoptionGeneration != inboundScanAdoptionGeneration || nameGeneration != inboundNameLookupGeneration ||
                categoryGeneration != inboundManualCategoryGeneration || current.scanSuggestion !== info ||
                current.barcode != barcode || current.saving || current.showScanner || current.lookingUp ||
                current.name != before.name || current.spec != before.spec || current.unit != before.unit ||
                current.qty != before.qty || current.existingItemId != before.existingItemId ||
                current.categoryId != before.categoryId || current.categoryPath != before.categoryPath ||
                current.lowThresholdText != before.lowThresholdText || current.expiryEnabled != before.expiryEnabled ||
                current.productionDate != before.productionDate || current.shelfLifeDays != before.shelfLifeDays
            ) return@launch
            val finalCatId = info.categoryId ?: r.categoryId ?: current.categoryId
            val finalPath = r.categoryPath ?: info.categoryHint ?: current.categoryPath
            val finalName = if (info.brand != null) "${info.brand} ${info.name}" else info.name

            inboundNameLookupGeneration++
            publishInbound(current.copy(
                name = finalName,
                suggests = emptyList(),
                selectingSuggestion = false,
                spec = info.spec ?: current.spec,
                categoryId = finalCatId,
                categoryPath = finalPath,
                needConfirm = r.needConfirm,
                scanSuggestion = null,
                existingItemId = null
            ))

            // 采用即记住，下次扫同一商品直接命中本地库
            if (barcode != null) {
                withContext(Dispatchers.IO) {
                    barcodeLookup.remember(
                        barcode = barcode,
                        name = finalName,
                        brand = info.brand,
                        spec = info.spec,
                        categoryId = finalCatId,
                        source = "net"
                    )
                }
            }
        }
    }

    fun dismissScanSuggestion() {
        publishInbound(_inbound.value.copy(scanSuggestion = null))
    }

    /**
     * 名称变更。
     *
     * 若当前条码已关联了另一个商品，且用户正在改成一个不同的名字，
     * 不阻止，但弹出三选项让用户决定这个条码以后关联谁。
     */
    fun inboundNameChanged(v: String) {
        val cur = _inbound.value
        if (cur.initializing || cur.openError != null || cur.saving || cur.nameConflict != null) return
        if (cur.selectingSuggestion && cur.name == v) return
        val formGeneration = inboundFormGeneration
        val lookupGeneration = ++inboundNameLookupGeneration
        val categoryGeneration = inboundManualCategoryGeneration
        publishInbound(cur.copy(name = v, suggests = emptyList(), selectingSuggestion = false))

        if (v.trim().isEmpty()) {
            publishInbound(_inbound.value.copy(
                suggests = emptyList(), categoryId = null, categoryPath = "", needConfirm = false
            ))
            return
        }

        // 条码冲突检查：只在「追加模式」且名字被改动时触发
        val bc = cur.barcode
        val existingId = cur.existingItemId
        if (bc != null && existingId != null && v.trim() != cur.name.trim()) {
            publishInbound(_inbound.value.copy(
                nameConflict = BarcodeConflictState(
                    barcode = bc,
                    oldName = cur.name,
                    newName = v.trim(),
                    oldItemId = existingId
                )
            ))
            return
        }

        viewModelScope.launch {
            val sug = withContext(Dispatchers.IO) { inv.suggestByName(v) }
            val r = withContext(Dispatchers.IO) { cls.prefill(v, null) }
            val current = _inbound.value
            if (formGeneration != inboundFormGeneration ||
                lookupGeneration != inboundNameLookupGeneration || current.name != v ||
                current.existingItemId != cur.existingItemId || current.barcode != cur.barcode ||
                cur.saving || cur.showScanner || cur.lookingUp ||
                current.saving || current.showScanner || current.lookingUp
            ) return@launch
            val useAutoCategory = categoryGeneration == inboundManualCategoryGeneration
            publishInbound(current.copy(
                suggests = sug.filterNot { blocksConflictBarcode(current, it.barcode) },
                categoryId = if (useAutoCategory) r.categoryId ?: current.categoryId else current.categoryId,
                categoryPath = if (useAutoCategory) r.categoryPath ?: current.categoryPath else current.categoryPath,
                needConfirm = if (useAutoCategory) r.needConfirm else current.needConfirm
            ))
        }
    }

    /** Keep old and dismiss are both draft-only; the exact displayed conflict owns them. */
    internal fun resolveConflictKeepOld(expected: BarcodeConflictState) {
        val next = stageKeepOldBarcodeName(_inbound.value, expected) ?: return
        inboundNameLookupGeneration++
        inboundBarcodeLookupGeneration++
        inboundScanAdoptionGeneration++
        publishInbound(next)
    }

    /** Explicit old-item rename; a later form never inherits this operation's result. */
    internal fun resolveConflictUseNew(expected: BarcodeConflictState) {
        val current = _inbound.value
        if (!ownsBarcodeConflict(current, expected)) return
        val formGeneration = inboundFormGeneration
        val operation = ++inboundRenameOperation
        inboundNameLookupGeneration++
        inboundBarcodeLookupGeneration++
        inboundScanAdoptionGeneration++
        publishInbound(current.copy(saving = true))

        fun ownsOperation() = operation == inboundRenameOperation && formGeneration == inboundFormGeneration
        fun requireReopen() {
            if (ownsOperation()) {
                publishInbound(_inbound.value.copy(saving = false, openError = InboundOpenError.BARCODE_REOPEN_REQUIRED))
            }
        }

        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    inv.renameItemAndMemo(
                        itemId = expected.oldItemId,
                        expectedOldName = expected.oldName,
                        newName = expected.newName,
                        barcode = expected.barcode
                    )
                    barcodeLookup.invalidate(expected.barcode)
                }
                if (ownsOperation()) {
                    val live = _inbound.value
                    if (live.saving && ownsBarcodeConflict(live, expected, allowSaving = true)) {
                        publishInbound(live.copy(name = expected.newName, nameConflict = null, saving = false))
                    } else requireReopen()
                }
                // Explicitly authorized rename may commit after leaving the
                // form; report the actual outcome, never modify the new form.
                refreshInventory()
                _toast.value = I18n.s("已将原商品改名为「${expected.newName}」",
                    "Renamed the original item to ${expected.newName}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                requireReopen()
                throw e
            } catch (e: AppException) {
                requireReopen()
                _toast.value = e.message
            } catch (_: Exception) {
                requireReopen()
                _toast.value = I18n.s("无法确认改名结果，请返回库存重新查看原商品。",
                    "Could not confirm the rename. Return to inventory and check the original item.")
            } finally {
                // No stuck busy state if a same-form operation exits
                // unexpectedly; no mutation to another form/operation.
                if (ownsOperation() && _inbound.value.saving) requireReopen()
            }
        }
    }

    /** A different item starts an unlinked draft; the old barcode never moves here. */
    fun resolveConflictAsNewItem(expected: BarcodeConflictState) {
        val next = stageUnlinkedBarcodeDraft(_inbound.value, expected) ?: return
        inboundNameLookupGeneration++
        inboundBarcodeLookupGeneration++
        inboundScanAdoptionGeneration++
        publishInbound(next)
        _toast.value = I18n.s(
            "此草稿不使用原条码；旧物品条码保留。",
            "This draft does not use the original barcode. The old item keeps its barcode."
        )
    }

    private fun blockedBarcodeMessage() = I18n.s(
        "原条码仍关联旧商品，本次不转移。请使用其他条码，或返回库存重新选择原商品。",
        "The original barcode stays with its item. Use a different barcode, or return to inventory and select the original item."
    )

    internal fun dismissNameConflict(expected: BarcodeConflictState) {
        resolveConflictKeepOld(expected)
    }

    /** 退出追加模式；条码仍保留在旧商品，草稿不使用原条码。 */
    internal fun exitAppendMode(displayed: InboundUiState) {
        val next = stageExitAppendMode(_inbound.value, displayed) ?: return
        inboundNameLookupGeneration++
        inboundBarcodeLookupGeneration++
        inboundScanAdoptionGeneration++
        publishInbound(next)
        _toast.value = if (!displayed.barcode.isNullOrBlank()) I18n.s(
            "此草稿不使用原条码；旧物品条码保留。",
            "This draft does not use the original barcode. The old item keeps its barcode."
        ) else I18n.s("已切换为新建商品", "Switched to creating a new item")
    }

    fun inboundSpecChanged(v: String) { publishInbound(_inbound.value.copy(spec = v)) }

    fun inboundUnitChanged(u: String) {
        publishInbound(_inbound.value.copy(unit = u))
        viewModelScope.launch {
            withContext(Dispatchers.IO) { inv.saveLastUnit(u) }
        }
    }

    fun inboundQtyChanged(q: Double) { publishInbound(_inbound.value.copy(qty = q)) }
    fun inboundThresholdChanged(text: String) { publishInbound(_inbound.value.copy(lowThresholdText = text)) }

    fun inboundPickCategory(id: Long) {
        val current = _inbound.value
        val category = current.allCats.firstOrNull { it.id == id } ?: return
        inboundManualCategoryGeneration++
        publishInbound(current.copy(
            categoryId = category.id,
            categoryPath = category.pathName,
            needConfirm = false,
            selectingSuggestion = false
        ))
        viewModelScope.launch {
            withContext(Dispatchers.IO) { cls.rememberCategory(category.id) }
        }
    }

    fun inboundUseSuggestion(s: ItemWithCategory) {
        val before = _inbound.value
        if (before.saving || before.selectingSuggestion || before.showScanner ||
            before.lookingUp || s !in before.suggests
        ) return
        if (blocksConflictBarcode(before, s.barcode)) {
            _toast.value = blockedBarcodeMessage()
            return
        }
        val formGeneration = inboundFormGeneration
        val lookupGeneration = ++inboundNameLookupGeneration
        val categoryGeneration = inboundManualCategoryGeneration
        publishInbound(before.copy(suggests = emptyList(), selectingSuggestion = true))

        fun ownsSelection() = formGeneration == inboundFormGeneration &&
            lookupGeneration == inboundNameLookupGeneration &&
            categoryGeneration == inboundManualCategoryGeneration

        viewModelScope.launch {
            try {
                val path = try {
                    s.categoryId?.let { withContext(Dispatchers.IO) { cls.pathOf(it) } } ?: ""
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (ownsSelection() && _inbound.value.selectingSuggestion) {
                        _toast.value = I18n.s(
                            "无法选择此商品，请编辑名称后重新选择。",
                            "Could not select this item. Edit the name and try choosing it again."
                        )
                    }
                    return@launch
                }
                val current = _inbound.value
                if (!ownsSelection() || current.name != before.name ||
                    current.existingItemId != before.existingItemId || current.barcode != before.barcode ||
                    current.saving || current.showScanner || current.lookingUp
                ) return@launch
                if (blocksConflictBarcode(current, s.barcode)) {
                    _toast.value = blockedBarcodeMessage()
                    return@launch
                }
                publishInbound(current.copy(
                    existingItemId = s.id,
                    name = s.name,
                    spec = s.spec,
                    unit = s.unit,
                    qty = 1.0,
                    categoryId = s.categoryId,
                    categoryPath = path,
                    needConfirm = false,
                    suggests = emptyList(),
                    barcode = s.barcode,
                    expiryEnabled = s.expiryEnabled,
                    productionDate = s.productionDate,
                    shelfLifeDays = s.shelfLifeDays,
                    selectingSuggestion = false
                ))
            } finally {
                if (ownsSelection() && _inbound.value.selectingSuggestion) {
                    publishInbound(_inbound.value.copy(selectingSuggestion = false))
                }
            }
        }
    }

    // ---- 保质期表单 ----

    fun setExpiryEnabled(on: Boolean) {
        publishInbound(if (on) {
            // 打开时给个合理默认：今天生产、保质期 30 天
            _inbound.value.copy(
                expiryEnabled = true,
                productionDate = _inbound.value.productionDate
                    ?: startOfDay(System.currentTimeMillis()),
                shelfLifeDays = _inbound.value.shelfLifeDays ?: 30
            )
        } else {
            // 关闭时清空，避免残留导致「关了还显示到期」
            _inbound.value.copy(
                expiryEnabled = false,
                productionDate = null,
                shelfLifeDays = null
            )
        })
    }

    fun setProductionDate(ms: Long) {
        publishInbound(_inbound.value.copy(productionDate = startOfDay(ms)))
    }

    fun setShelfLifeDays(days: Int?) {
        publishInbound(_inbound.value.copy(shelfLifeDays = days))
    }

    private var inboundSubmitGeneration = 0L

    internal fun inboundSave(allowCreateSpec: Boolean, onSaved: (InboundSaveCompletion) -> Unit) {
        // A separate-item submission is admitted only by the exact duplicate decision.
        if (allowCreateSpec) return
        val current = _inbound.value
        submitInbound(current, null, onSaved)
    }

    private fun submitInbound(
        current: InboundUiState, duplicate: InboundDuplicateSubmission?,
        onSaved: (InboundSaveCompletion) -> Unit
    ) {
        val duplicateResolution = duplicate != null
        val s = duplicate?.reservedDraft ?: current
        if (_inbound.value !== current || (!duplicateResolution && current.dupPayload != null)) return
        if (s.initializing || s.openError != null) return
        if (s.name.trim().isEmpty() || !s.qty.isFinite() || s.qty <= 0 || s.saving || s.selectingSuggestion ||
            s.nameConflict != null || s.expiryBatchConflict) return
        if (s.blockedConflictBarcodes.isNotEmpty() && (s.lookingUp || s.showScanner)) return
        if (blocksConflictBarcode(s, s.barcode)) {
            _toast.value = blockedBarcodeMessage()
            return
        }
        val submittedInput = prepareInboundServiceInput(s, duplicate) ?: return
        val formGeneration = inboundFormGeneration
        val submittedName = s.name.trim()
        val submittedDraft = s.duplicateDraftKey()
        val submitGeneration = ++inboundSubmitGeneration
        val submittedRevision = prepareInboundDraftPublication(current, s.copy(saving = true), inboundDraftRevision).revision
        fun ownsAttempt() = formGeneration == inboundFormGeneration && submitGeneration == inboundSubmitGeneration
        fun ownsSubmittedDraft() = ownsAttempt() && inboundDraftRevision == submittedRevision &&
            _inbound.value.duplicateDraftKey() == submittedDraft
        fun ownsPreparedDispatch() = ownsDuplicateDispatch(
            _inbound.value, submittedDraft, inboundFormGeneration, formGeneration,
            inboundDraftRevision, submittedRevision, inboundSubmitGeneration, submitGeneration
        )
        fun clearOwnSaving() {
            if (ownsAttempt() && _inbound.value.saving) publishInbound(_inbound.value.copy(saving = false))
        }
        // A confirmed Save owns this snapshot; earlier name work must not target the form later.
        inboundNameLookupGeneration++
        // Consume the exact duplicate receipt and reserve Save on the original manual draft.
        // The accepted append target lives only in submittedInput, never in the UI reservation.
        publishInbound(s.copy(saving = true))
        if (duplicateResolution && !ownsPreparedDispatch()) {
            clearOwnSaving()
            return
        }

        viewModelScope.launch {
            // A queued dispatcher may enter after the synchronous publication.
            if (duplicateResolution && !ownsPreparedDispatch()) {
                clearOwnSaving()
                return@launch
            }
            fun reportDetachedFailure(code: String?) {
                val message = when (code) {
                    ErrCode.DUPLICATE_ITEM -> I18n.s(
                        "未入库「$submittedName」：已有同名同规格商品。",
                        "$submittedName was not added: an item with the same name and spec already exists."
                    )
                    ErrCode.INBOUND_UNIT_MISMATCH, ErrCode.INBOUND_UNIT_UNVERIFIED -> I18n.s(
                        "未入库「$submittedName」：单位或数量无法匹配，请核对库存。",
                        "$submittedName was not added: the unit or quantity could not be matched. Check inventory."
                    )
                    ErrCode.EXPIRY_BATCH_CONFLICT -> I18n.s(
                        "未入库「$submittedName」：已有库存与本次保质期设置不一致。",
                        "$submittedName was not added: the expiry settings conflict with existing stock."
                    )
                    ErrCode.BARCODE_ALREADY_LINKED -> I18n.s(
                        "未入库「$submittedName」：该条码已关联现有商品，请重新选择原商品或另建不使用该条码的商品。",
                        "$submittedName was not added: this barcode is already linked. Select the original item in a new entry or start a separate entry without it."
                    )
                    ErrCode.UNLINKED_DRAFT_CONFLICT -> I18n.s(
                        "未入库「$submittedName」：该草稿不转移原条码，请重新选择库存商品或另建规格。",
                        "$submittedName was not added: this draft does not take the original barcode. Start a new entry for the original item or use a different spec."
                    )
                    else -> I18n.s(
                        "无法确认「$submittedName」是否已入库，请查看库存。",
                        "Could not confirm whether $submittedName was added. Check inventory."
                    )
                }
                onSaved(InboundSaveCompletion.DetachedFailure(message))
            }

            // Main admission boundary: once entered, the immutable submission remains the
            // accepted action. IO never reads or retargets the live form.
            val result = try {
                withContext(Dispatchers.IO) {
                    val res = inv.inbound(submittedInput)
                    if (s.categoryId != null) cls.learn(s.name, s.categoryId)
                    // 只要带条码保存，就记住「条码 → 商品信息」。
                    // 这样即使用户纯手填，下次扫同一商品也能自动带出。
                    val bc = s.barcode
                    if (!bc.isNullOrBlank()) {
                        barcodeLookup.remember(
                            barcode = bc,
                            name = s.name,
                            brand = null,
                            spec = s.spec,
                            categoryId = s.categoryId,
                            source = "local"
                        )
                    }
                    res
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: AppException) {
                val requiresCurrentDraft = duplicateResolution || e.code == ErrCode.DUPLICATE_ITEM ||
                    e.code == ErrCode.INBOUND_UNIT_MISMATCH || e.code == ErrCode.INBOUND_UNIT_UNVERIFIED
                if (ownsAttempt() && (!requiresCurrentDraft || ownsSubmittedDraft())) {
                    when (e.code) {
                        ErrCode.EXPIRY_BATCH_CONFLICT -> {
                            publishInbound(_inbound.value.copy(expiryBatchConflict = true))
                        }
                        ErrCode.DUPLICATE_ITEM -> {
                            val decision = duplicateDecision(formGeneration, submittedRevision, submittedDraft, e.payload)
                            if (decision != null && ownsSubmittedDraft() && _inbound.value.dupPayload == null) {
                                publishInbound(_inbound.value.copy(dupPayload = decision))
                            } else {
                                // A changed/replaced draft must never inherit this earlier decision.
                                reportDetachedFailure(ErrCode.DUPLICATE_ITEM)
                            }
                        }
                        ErrCode.UNLINKED_DRAFT_CONFLICT -> {
                            // Keep the typed draft editable, without its declined barcode.
                            // An admitted duplicate target was never attached to this draft.
                            val current = _inbound.value
                            publishInbound(current.copy(existingItemId = null,
                                barcode = current.barcode?.takeUnless { blocksConflictBarcode(current, it) },
                                dupPayload = null))
                            _toast.value = e.message
                        }
                        else -> _toast.value = e.message
                    }
                } else {
                    reportDetachedFailure(e.code)
                }
                return@launch
            } catch (_: Exception) {
                if (ownsAttempt() && (!duplicateResolution || ownsSubmittedDraft())) {
                    _toast.value = I18n.s(
                        "无法确认是否已入库，请先查看库存再重试。",
                        "Could not confirm stock was added. Check inventory before retrying."
                    )
                } else {
                    reportDetachedFailure(null)
                }
                return@launch
            } finally {
                clearOwnSaving()
            }

            refreshInventory()
            refreshStatsIfCurrentMonth()
            onSaved(InboundSaveCompletion.Saved(result, submittedName,
                ownsAttempt() && (!duplicateResolution || ownsSubmittedDraft())))
        }
    }

    internal fun inboundResolveDuplicate(
        displayed: InboundDuplicateDecision, choice: InboundDuplicateChoice,
        onSaved: (InboundSaveCompletion) -> Unit
    ) {
        val current = _inbound.value
        val prepared = prepareDuplicateSubmission(current, inboundFormGeneration, inboundDraftRevision, displayed, choice) ?: return
        submitInbound(current, prepared, onSaved)
    }

    internal fun inboundDismissDup(displayed: InboundDuplicateDecision) {
        val current = _inbound.value
        if (ownsDuplicateDecision(current, inboundFormGeneration, inboundDraftRevision, displayed)) {
            publishInbound(current.copy(dupPayload = null))
        }
    }

    fun inboundDismissExpiryBatchConflict() {
        publishInbound(_inbound.value.copy(expiryBatchConflict = false))
    }

    fun resetInbound() {
        inboundFormGeneration++
        publishInbound(InboundUiState())
    }

    // ==========================================================
    // 月度统计
    // ==========================================================

    private var statsOverviewGeneration = 0L

    private fun ownsStatsOverviewScope(generation: Long, requested: StatsUiState, current: StatsUiState): Boolean =
        generation == statsOverviewGeneration && requested.month == current.month && requested.tab == current.tab

    fun refreshStats() {
        val s = _stats.value
        val generation = statsOverviewGeneration
        // An already selected month load owns the loading state. Generation zero is the initial load.
        if (s.loading && generation != 0L) return
        viewModelScope.launch {
            try {
                val months = withContext(Dispatchers.IO) { stats.availableMonths() }
                val merged = (listOf(YearMonth.now()) + months).distinct().sortedDescending()
                if (!ownsStatsOverviewScope(generation, s, _stats.value)) return@launch
                val target = if (merged.contains(s.month)) s.month else YearMonth.now()
                loadMonth(target, s.tab, months = merged)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val current = _stats.value
                if (!ownsStatsOverviewScope(generation, s, current)) return@launch
                _stats.value = current.copy(loading = false)
                _toast.value = I18n.s("读取统计失败：${e.message}", "Failed to load stats: ${e.message}")
            }
        }
    }

    private fun loadMonth(ym: YearMonth, tab: StatsTab, months: List<YearMonth>? = null) {
        val generation = ++statsOverviewGeneration
        // Invalidate the old detail and publish the new selected scope atomically.
        statsDetailController.reset { closed ->
            _stats.value = _stats.value.copy(
                month = ym, tab = tab, loading = true, overviewLoadFailed = false, detail = closed
            )
        }
        viewModelScope.launch {
            if (generation != statsOverviewGeneration) return@launch
            try {
                val avail = months ?: withContext(Dispatchers.IO) { stats.availableMonths() }
                    .let { (listOf(YearMonth.now()) + it).distinct().sortedDescending() }
                val ov = withContext(Dispatchers.IO) { stats.overview(ym) }
                val rows = withContext(Dispatchers.IO) {
                    if (tab == StatsTab.INVENTORY) stats.monthlyInventory(ym)
                    else stats.monthlyConsumption(ym)
                }
                val mom = withContext(Dispatchers.IO) { stats.outboundRecordCountMoM(ym) }
                if (generation != statsOverviewGeneration) return@launch
                _stats.value = _stats.value.copy(
                    month = ym,
                    tab = tab,
                    availableMonths = avail,
                    overview = ov,
                    rows = rows,
                    outboundRecordMoMPercent = mom,
                    loading = false,
                    overviewLoadFailed = false
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != statsOverviewGeneration) return@launch
                _stats.value = _stats.value.copy(loading = false, overviewLoadFailed = true)
            }
        }
    }

    fun setStatsTab(tab: StatsTab) {
        val s = _stats.value
        loadMonth(s.month, tab, s.availableMonths)
    }

    fun setMonth(ym: YearMonth) {
        val s = _stats.value
        loadMonth(ym, s.tab, s.availableMonths)
    }

    fun retryStatsOverview() {
        val s = _stats.value
        if (s.loading || !s.overviewLoadFailed) return
        loadMonth(s.month, s.tab)
    }

    fun prevMonth() {
        val s = _stats.value
        loadMonth(s.month.prev(), s.tab, s.availableMonths)
    }

    fun nextMonth() {
        val s = _stats.value
        if (s.month.next() > YearMonth.now()) return
        loadMonth(s.month.next(), s.tab, s.availableMonths)
    }

    internal fun attachStatsDetail(token: Any, resumed: () -> Boolean) =
        statsDetailController.attach(token, resumed)

    internal fun detachStatsDetail(token: Any) = statsDetailController.detach(token)

    internal fun preemptStatsDetail(token: Any) = statsDetailController.preempt(token)

    internal fun preemptStatsDetailForTabExit() = statsDetailController.reset()

    internal fun openItemDetail(token: Any, displayed: StatsUiState, itemId: Long) =
        statsDetailController.open(token, displayed, itemId)

    internal fun openMonthDetails(token: Any, displayed: StatsUiState) =
        statsDetailController.open(token, displayed, null)

    internal fun retryStatsDetail(token: Any, displayed: StatsDetailPhase.Unavailable) =
        statsDetailController.retry(token, displayed)

    internal fun closeDetail(token: Any, request: StatsDetailRequest) =
        statsDetailController.close(token, request)

    // Count-only awaited reads. A committed correction remains committed if any
    // cache refresh fails or is superseded. No count confirmation is called here.
    private suspend fun refreshAfterPhysicalCount(ownsPhase: () -> Boolean): CountRefreshStatus {
        // Capture intended Stats selection AND both generations before inventory
        // suspends. Do not claim/clear that UI while reading, and never adopt a
        // newer selection or detail request after the dialog detaches.
        val s = _stats.value
        val generation = statsOverviewGeneration
        val detailGeneration = statsDetailController.generation
        fun ownsStatsRefresh(): Boolean {
            val current = _stats.value
            return ownsPhase() && ownsStatsOverviewScope(generation, s, current) &&
                statsDetailController.generation == detailGeneration && s.detail === current.detail
        }
        return refreshCountOwnedReads(
            isCurrent = ::ownsStatsRefresh,
            readInventory = { beginInventoryRefresh()?.let { refreshInventoryRead(it, countRead = true) } ?: false },
            readStats = {
                withContext(Dispatchers.IO) {
                    val months = (listOf(YearMonth.now()) + stats.availableMonths()).distinct().sortedDescending()
                    val overview = stats.overview(s.month)
                    val rows = if (s.tab == StatsTab.INVENTORY) stats.monthlyInventory(s.month)
                        else stats.monthlyConsumption(s.month)
                    Triple(overview, rows, Pair(stats.outboundRecordCountMoM(s.month), months))
                }
            },
            publishStats = { result ->
                // The helper checks owner + scope immediately before this
                // synchronous main-thread publication. Only now invalidate
                // still-in-flight reads from the captured generation.
                statsOverviewGeneration++
                statsDetailController.reset { closed ->
                    _stats.value = _stats.value.copy(loading = false, overviewLoadFailed = false,
                        overview = result.first, rows = result.second,
                        outboundRecordMoMPercent = result.third.first, availableMonths = result.third.second,
                        detail = closed)
                }
            },
            onCurrentFailure = { showCountReadWarning() }
        )
    }

    private fun showCountReadWarning() {
        _toast.value = I18n.s("盘点后的库存或统计刷新未完成，请重新读取，不要直接重复提交。",
            "Inventory or stats refresh after counting did not finish. Read again rather than resubmitting.")
    }

    private fun refreshStatsIfCurrentMonth() {
        val s = _stats.value
        val generation = statsOverviewGeneration
        if (s.month != YearMonth.now() || s.overviewLoadFailed) return
        viewModelScope.launch {
            val ov = withContext(Dispatchers.IO) { stats.overview(s.month) }
            val rows = withContext(Dispatchers.IO) {
                if (s.tab == StatsTab.INVENTORY) stats.monthlyInventory(s.month)
                else stats.monthlyConsumption(s.month)
            }
            val mom = withContext(Dispatchers.IO) { stats.outboundRecordCountMoM(s.month) }
            val months = withContext(Dispatchers.IO) { stats.availableMonths() }
            val current = _stats.value
            if (!ownsStatsOverviewScope(generation, s, current) || current.loading || current.overviewLoadFailed) {
                return@launch
            }
            // This newer current-month overview invalidates the old history snapshot.
            // Publish both changes atomically, without ordering or adding any overview read.
            statsDetailController.reset { closed ->
                _stats.value = current.copy(
                    overview = ov,
                    rows = rows,
                    outboundRecordMoMPercent = mom,
                    availableMonths = (listOf(YearMonth.now()) + months).distinct().sortedDescending(),
                    detail = closed
                )
            }
        }
    }

    // ==========================================================
    // 分类管理（三级分类增删改）
    // ==========================================================

    fun loadCategoryManage() {
        viewModelScope.launch {
            val cats = withContext(Dispatchers.IO) { catSvc.listForPick() }
            _catManage.value = _catManage.value.copy(cats = cats)
        }
    }

    /** 打开新建弹窗；parentId 为 null 表示新建一级 */
    fun openCreateCategory(parentId: Long?, parentPath: String) {
        _catManage.value = _catManage.value.copy(
            editing = true,
            editingId = null,
            parentId = parentId,
            parentPath = parentPath,
            inputName = "",
            error = null
        )
    }

    fun openRenameCategory(id: Long, currentName: String) {
        _catManage.value = _catManage.value.copy(
            editing = true,
            editingId = id,
            inputName = currentName,
            error = null
        )
    }

    fun setCategoryInput(v: String) {
        _catManage.value = _catManage.value.copy(inputName = v, error = null)
    }

    fun closeCategoryEditor() {
        _catManage.value = _catManage.value.copy(editing = false, error = null)
    }

    fun submitCategoryEdit() {
        val st = _catManage.value
        val name = st.inputName.trim()
        if (name.isEmpty()) {
            _catManage.value = st.copy(error = I18n.s("名称不能为空", "Name cannot be empty"))
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (st.editingId == null) {
                        catSvc.create(st.parentId, name)
                    } else {
                        catSvc.rename(st.editingId, name)
                    }
                }
                _catManage.value = _catManage.value.copy(editing = false, error = null)
                loadCategoryManage()
                refreshInboundCategories()
                _toast.value = if (st.editingId == null) {
                    I18n.s("已创建「$name」", "Created $name")
                } else {
                    I18n.s("已重命名", "Renamed")
                }
            } catch (e: AppException) {
                _catManage.value = _catManage.value.copy(error = e.message)
            }
        }
    }

    /** 删除分类：有内容时抛错，UI 引导迁移 */
    fun deleteCategory(id: Long) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { catSvc.delete(id) }
                loadCategoryManage()
                refreshInboundCategories()
                _toast.value = I18n.s("已删除", "Deleted")
            } catch (e: AppException) {
                _toast.value = e.message
            }
        }
    }

    fun migrateAndDeleteCategory(fromId: Long, toId: Long) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { catSvc.migrateAndDelete(fromId, toId) }
                loadCategoryManage()
                refreshInboundCategories()
                refreshInventory()
                _toast.value = I18n.s("已迁移并删除", "Migrated and deleted")
            } catch (e: AppException) {
                _toast.value = e.message
            }
        }
    }

    /** 刷新入库页的分类可选列表 */
    fun refreshInboundCategories() {
        viewModelScope.launch {
            val cats = withContext(Dispatchers.IO) { catSvc.listForPick() }
            publishInbound(_inbound.value.copy(allCats = cats))
        }
    }

    // ==========================================================
    // 更新检查
    // ==========================================================

    private fun initUpdateState() {
        val app = getApplication<Application>()
        val info = try {
            app.packageManager.getPackageInfo(app.packageName, 0)
        } catch (e: Exception) {
            null
        }
        _settings.value = _settings.value.copy(
            updateCheckEnabled = updateChecker.consentState(),
            updateChannelAvailable = updateChecker.channelAvailable,
            // 读完磁盘才允许 UI 决定是否弹询问框。放在同一 copy 里，
            // 保证"值"与"已加载"这两个字段不会出现一个更新一个没更新的中间态。
            consentLoaded = true,
            currentVersion = info?.versionName ?: "",
            currentCode = info?.let {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    it.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION")
                    it.versionCode
                }
            } ?: 0
        )
    }

    /** 首次启动询问用户是否允许检查更新 */
    fun setUpdateCheckEnabled(enabled: Boolean) {
        if (!updateChecker.channelAvailable) return
        updateChecker.setEnabled(enabled)
        _settings.value = _settings.value.copy(
            updateCheckEnabled = enabled,
            consentLoaded = true,
        )
        if (enabled) autoCheckForUpdate()
    }

    /**
     * 启动时自动检查。只在用户已允许且未被 24 小时闸拦下时才会真正发请求。
     * 有新版就写进状态，由 UI 弹窗；查不到什么都不做。
     */
    private fun autoCheckForUpdate() {
        if (!updateChecker.channelAvailable || updateChecker.consentState() != true) return
        viewModelScope.launch {
            val info = updateChecker.check(force = false)
            if (info != null) {
                _settings.value = _settings.value.copy(newVersion = info)
            }
        }
    }

    /** 设置面板里点版本行：强制检查，跳过 24 小时闸，并给明确反馈 */
    fun checkForUpdateManually() {
        if (!updateChecker.channelAvailable) {
            _settings.value = _settings.value.copy(
                checking = false, newVersion = null,
                lastCheckMessage = I18n.s("Next 更新渠道尚未配置。", "The Next update channel is not configured yet.")
            )
            return
        }
        if (_settings.value.checking) return
        _settings.value = _settings.value.copy(checking = true, lastCheckMessage = null)
        viewModelScope.launch {
            val info = updateChecker.check(force = true)
            _settings.value = _settings.value.copy(
                checking = false,
                newVersion = info,
                lastCheckMessage = if (info == null) {
                    I18n.s("未确认有可用更新", "No update was confirmed.")
                } else {
                    null
                }
            )
        }
    }

    /** 「以后再说」：只关掉本次弹窗，下次启动仍会提醒 */
    fun dismissUpdate() {
        _settings.value = _settings.value.copy(newVersion = null)
    }

    fun clearCheckMessage() {
        _settings.value = _settings.value.copy(lastCheckMessage = null)
    }

    // ---- 下载与安装 ----

    fun startUpdateDownload() {
        if (!updateChecker.channelAvailable) return
        val info = _settings.value.newVersion ?: return
        if (_download.value is DownloadUiState.Running) return

        // 授权没开就先去开，开了再回来点一次
        if (!updateDownloader.canInstall()) {
            _download.value = DownloadUiState.NeedInstallPermission
            updateDownloader.openInstallPermissionSettings()
            return
        }

        downloadJob = viewModelScope.launch {
            _download.value = DownloadUiState.Running(0, 0, info.sizeBytes)
            try {
                val apk = updateDownloader.download(
                    url = info.downloadUrl,
                    expectedSize = info.sizeBytes
                ) { pct, done, total ->
                    _download.value = DownloadUiState.Running(pct, done, total)
                }

                _download.value = DownloadUiState.Verifying
                if (!updateDownloader.verifyUpdate(apk)) {
                    updateDownloader.discard()
                    apk.delete()
                    _download.value = DownloadUiState.Failed(
                        I18n.s("安装包校验失败，请重试", "Package verification failed, please retry")
                    )
                    return@launch
                }

                // 唤起系统安装器。文件不在这里删 —— 安装是异步的，
                // 立即删除会和系统读取抢跑，导致「解析包时出现问题」。
                // 由下次启动的 cleanupStale() 清理。
                updateDownloader.install(apk)
                _download.value = DownloadUiState.Idle
                _settings.value = _settings.value.copy(newVersion = null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                updateDownloader.discard()
                _download.value = DownloadUiState.Idle
                throw e
            } catch (e: Exception) {
                updateDownloader.discard()
                _download.value = DownloadUiState.Failed(
                    e.message ?: I18n.s("下载失败", "Download failed")
                )
            }
        }
    }

    fun cancelUpdateDownload() {
        downloadJob?.cancel()
        downloadJob = null
        updateDownloader.discard()
        _download.value = DownloadUiState.Idle
    }

    fun dismissDownloadError() {
        _download.value = DownloadUiState.Idle
    }

    /** 用户从「安装未知应用」设置页回来后，重新走下载流程 */
    fun retryInstallAfterPermission() {
        if (!updateChecker.channelAvailable) return
        // 先清掉「需要授权」状态，否则再进 startUpdateDownload 时
        // canInstall() 仍为 false，会立刻又被设回这个状态，形成死循环
        _download.value = DownloadUiState.Idle
        if (updateDownloader.canInstall()) {
            startUpdateDownload()
        } else {
            // 用户还没真正授权（可能只是切回来），再跳一次设置页
            updateDownloader.openInstallPermissionSettings()
            _download.value = DownloadUiState.NeedInstallPermission
        }
    }
}
