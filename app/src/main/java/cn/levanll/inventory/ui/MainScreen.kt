package cn.levanll.inventory.ui

import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.domain.OriginalUpdateCheckPolicy

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.levanll.inventory.i18n.I18n
import kotlinx.coroutines.launch

/**
 * 主界面：两个 Tab（库存 / 统计）+ 入库浮层。
 *
 * statusBarsPadding 必须加：enableEdgeToEdge 之后，
 * 不加这一层标题栏会画到状态栏下面且点击被系统拦截。
 */
@Composable
fun MainScreen(vm: MainViewModel,updateActivity:MainActivity?=null) {
    var currentTab by remember { mutableIntStateOf(0) }
    var tabEpoch by remember { mutableStateOf(Any()) }
    var showInbound by remember { mutableStateOf(false) }
    var restockShareParent by remember { mutableStateOf(Any()) }
    DisposableEffect(updateActivity) {
        updateActivity?.attachRestockShareParent(restockShareParent)
        onDispose { updateActivity?.detachRestockShareParent(restockShareParent) }
    }
    fun rotateRestockShareParent() {
        val old=restockShareParent
        val next=Any()
        updateActivity?.rotateRestockShareParent(old,next)
        restockShareParent=next
    }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val toast by vm.toast.collectAsState()
    val update by vm.originalUpdater.state.collectAsState()

    LaunchedEffect(toast) {
        toast?.let {
            snackbar.showSnackbar(it)
            vm.clearToast()
        }
    }

    fun openInbound(id: Long?) {
        if(!showInbound)rotateRestockShareParent()
        vm.openInbound(id)
        showInbound = true
    }

    Scaffold(
        snackbarHost = { if (!showInbound) SnackbarHost(snackbar) },
        bottomBar = {
            if (!showInbound) {
                BottomTabBar(currentTab) {
                    if (currentTab != it) {
                        rotateRestockShareParent()
                        val oldTab = currentTab
                        if(oldTab==1&&it!=1)updateActivity?.clearUpdateSettingsParent()
                        val oldDetail = vm.statsState.value.detail
                        val nextEpoch = Any()
                        tabEpoch = nextEpoch
                        currentTab = it
                        // Invalidate the old Stats route before any reentrant cleanup.
                        if (oldTab == 1 && it != 1 && tabEpoch === nextEpoch &&
                            currentTab == it && vm.statsState.value.detail === oldDetail) {
                            vm.preemptStatsDetailForTabExit()
                        }
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { pad ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .statusBarsPadding()
        ) {
            when (currentTab) {
                0 -> InventoryScreen(
                    vm = vm,
                    onOpenInbound = { openInbound(it) },
                    isInboundShowing = { showInbound },
                    isInventoryShowing = { currentTab == 0 },
                    restockShareActivity = updateActivity,
                    restockShareParent = restockShareParent
                )
                else -> {
                    // 每次切到统计页都重载本月数据。
                    // Exact tab epoch also handles a rapid away-and-back transition.
                    LaunchedEffect(currentTab, tabEpoch) {
                        if (currentTab == 1) vm.refreshStats()
                    }
                    val renderedTabEpoch = tabEpoch
                    key(renderedTabEpoch) {
                        StatsScreen(vm = vm, updateActivity=updateActivity, isStatsShowing = {
                            currentTab == 1 && !showInbound && tabEpoch === renderedTabEpoch
                        })
                    }
                }
            }
        }
    }

    // 入库浮层
    if (showInbound) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            InboundScreen(
                vm = vm,
                onSaved = { completion ->
                    when (completion) {
                        is InboundSaveCompletion.Saved -> {
                            val r = completion.result
                            if (completion.ownsForm) {
                                if(showInbound)rotateRestockShareParent()
                                showInbound = false
                                vm.resetInbound()
                            }
                            scope.launch {
                                val res = snackbar.showSnackbar(
                                    message = if (completion.ownsForm) I18n.s(
                                        "已入库，数量 ${fmtQty(r.quantityAfter)}",
                                        "Added, now ${fmtQty(r.quantityAfter)}"
                                    ) else I18n.s(
                                        "已入库「${completion.submittedName}」，数量 ${fmtQty(r.quantityAfter)}",
                                        "Added ${completion.submittedName}, now ${fmtQty(r.quantityAfter)}"
                                    ),
                                    actionLabel = I18n.s("撤销", "Undo"),
                                    withDismissAction = true,
                                    duration = androidx.compose.material3.SnackbarDuration.Short
                                )
                                if (res == SnackbarResult.ActionPerformed) {
                                    vm.revertRecord(r.recordId)
                                }
                            }
                        }
                        is InboundSaveCompletion.DetachedFailure -> {
                            scope.launch {
                                snackbar.showSnackbar(
                                    completion.message,
                                    withDismissAction = true,
                                    duration = androidx.compose.material3.SnackbarDuration.Short
                                )
                            }
                        }
                    }
                },
                onClose = {
                    if(showInbound)rotateRestockShareParent()
                    showInbound = false
                    vm.resetInbound()
                }
            )
            SnackbarHost(
                snackbar,
                modifier = Modifier.align(Alignment.BottomCenter).imePadding()
            )
        }
    }

    // Automatic checking still follows the legacy opt-in/throttle. Its
    // notice is nonmodal, so inventory/expiry/delete/count decisions keep
    // ownership; all explicit updater actions live in the Settings route.
    val missingConsent=update.channelReady&&update.validConsent&&update.consent==OriginalUpdateCheckPolicy.Consent.MISSING
    LaunchedEffect(missingConsent){
        if(missingConsent)snackbar.showSnackbar(I18n.s(
            "可在统计 → 设置选择是否自动检查更新。","Choose automatic update checks in Stats → Settings."),
            duration=androidx.compose.material3.SnackbarDuration.Short)
    }
    val candidate=update.candidate
    LaunchedEffect(candidate){
        if(candidate!=null){
            val version=candidate.completion.candidate.descriptor.version
            snackbar.showSnackbar(I18n.s("发现已验证的更新信息 v$version，请到统计 → 设置查看。",
                "Verified update metadata for v$version. See Stats → Settings."),
                duration=androidx.compose.material3.SnackbarDuration.Short)
        }
    }

}

@Composable
private fun BottomTabBar(current: Int, onSelect: (Int) -> Unit) {
    val labels = listOf(I18n.s("库存", "Inventory"), I18n.s("统计", "Stats"))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(56.dp)
                .selectableGroup()
        ) {
            labels.forEachIndexed { i, label ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .selectable(selected = current == i, role = Role.Tab, onClick = { onSelect(i) }),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        fontSize = 13.sp,
                        color = if (current == i) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
