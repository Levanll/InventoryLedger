package cn.levanll.inventory.ui

import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.domain.OriginalUpdateCheckPolicy
import cn.levanll.inventory.domain.OriginalUpdateOwner
import cn.levanll.inventory.domain.OriginalInstallerCallbackGate

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang

/**
 * 设置面板。
 *
 * 应用开关和显式只读本地检查。这里不提供库存写入操作。
 */
@Composable
fun SettingsScreen(
    vm: MainViewModel,
    onClose: () -> Unit,
    parentIdentity: Any? = null,
    updateActivity:MainActivity?=null,
    isSettingsCurrent: () -> Boolean = { true }
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val routes = remember(vm, lifecycle, parentIdentity) { RemovedSettingsRoutes() }
    var epoch by remember(routes, lifecycle) { mutableStateOf<Any?>(null) }
    DisposableEffect(routes, lifecycle) {
        fun updateEpoch() {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                if (epoch == null) epoch = Any()
            } else epoch = null
        }
        val observer = LifecycleEventObserver { _, _ -> updateEpoch() }
        lifecycle.addObserver(observer)
        updateEpoch()
        onDispose {
            epoch = null
            routes.dispose()
            lifecycle.removeObserver(observer)
        }
    }
    val displayedPage = routes.page.collectAsState().value
    val displayedEpoch = epoch
    fun pageCurrent(): Boolean = isSettingsCurrent() && routes.isCurrent(displayedPage)
    fun rootCurrent(): Boolean = displayedPage is RemovedSettingsPage.Root && pageCurrent() &&
        displayedEpoch != null && epoch === displayedEpoch &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    var updateRouteLease by remember(routes,updateActivity){mutableStateOf<UpdateSettingsRouteGate.Lease?>(null)}
    DisposableEffect(routes,displayedPage,displayedEpoch,parentIdentity,updateActivity){
        val lease=if(parentIdentity!=null&&displayedPage is RemovedSettingsPage.Root&&rootCurrent())
            updateActivity?.attachUpdateSettingsRoot(parentIdentity,routes,displayedPage) else null
        updateRouteLease=lease
        onDispose{
            if(updateRouteLease===lease)updateRouteLease=null
            if(lease!=null)updateActivity?.detachUpdateSettingsRoot(lease)
        }
    }
    when (displayedPage) {
        is RemovedSettingsPage.Recovery -> {
            // A -> Root -> B may skip an intermediate composition. Key the
            // exact child identity so B never reuses A's controller/effects.
            key(displayedPage) {
                RecoveryLocalReviewScreen(vm = vm, onClose = {
                    if (pageCurrent()) routes.close(displayedPage)
                }, isCurrent = ::pageCurrent)
            }
            return
        }
        is RemovedSettingsPage.RecoverySave -> {
            key(displayedPage) {
                RecoverySaveScreen(vm = vm, activity = updateActivity, onClose = {
                    if (pageCurrent()) routes.close(displayedPage)
                }, isCurrent = ::pageCurrent)
            }
            return
        }
        is RemovedSettingsPage.Removed -> {
            key(displayedPage) {
                RemovedItemReviewScreen(vm = vm, route = displayedPage, isCurrent = ::pageCurrent,
                    onClose = { if (pageCurrent()) routes.close(displayedPage) })
            }
            return
        }
        is RemovedSettingsPage.Stocktake -> {
            key(displayedPage) {
                StocktakeChecklistScreen(vm = vm, isCurrent = ::pageCurrent,
                    onClose = { if (pageCurrent()) routes.close(displayedPage) })
            }
            return
        }
        is RemovedSettingsPage.Root -> Unit
    }
    val st by vm.settings.collectAsState()
    val update by vm.originalUpdater.state.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // ---- 标题栏 ----
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.ArrowBack,
                contentDescription = I18n.s("返回", "Back"),
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier
                    .size(24.dp)
                    .clickable { if (rootCurrent()) onClose() }
            )
            Spacer(Modifier.width(12.dp))
            Text(
                I18n.s("设置", "Settings"),
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            OriginalUpdatePanel(update,st.currentVersion,vm.originalUpdater,updateActivity,updateRouteLease,::rootCurrent)

            Spacer(Modifier.height(12.dp))

            // ---- 语言 ----
            SectionCard {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            I18n.s("语言", "Language"),
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            if (I18n.lang == Lang.ZH) "中文" else "English",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable { if (rootCurrent()) I18n.toggle() }
                                .padding(vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // ---- 本地恢复合约检查（显式只读；进入页面不会自动读取）----
            SectionCard {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                    TextButton(
                        onClick = { (displayedPage as? RemovedSettingsPage.Root)?.let { routes.openRecovery(it, ::rootCurrent) } },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings.recovery.review")
                    ) {
                        Text(I18n.s("本地恢复合约检查", "Local recovery contract review"),
                            modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        I18n.s("手动检查本地数据的合约发现；不是备份或恢复。",
                            "Manually review local contract findings. Not a backup or restore."),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            SectionCard {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                    TextButton(
                        onClick = { (displayedPage as? RemovedSettingsPage.Root)?.let {
                            routes.openRecoverySave(it, ::rootCurrent)
                        } },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings.recovery.save")
                    ) {
                        Text(I18n.s("保存恢复文档", "Save recovery document"), modifier = Modifier.fillMaxWidth())
                    }
                    Text(I18n.s("手动保存并即时核验逻辑文档。暂不能恢复。", "Manually save and immediately verify a logical document. Restore is unavailable."),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth())
                }
            }

            Spacer(Modifier.height(12.dp))

            SectionCard {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                    TextButton(
                        onClick = { (displayedPage as? RemovedSettingsPage.Root)?.let {
                            routes.openRemoved(it, ::rootCurrent)
                        } },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings.removed.review")
                    ) {
                        Text(I18n.s("已从库存移除（只读）", "Removed items (read-only)"),
                            modifier = Modifier.fillMaxWidth())
                    }
                    Text(I18n.s("手动查看最近保留的已移除商品；不能恢复或修改。",
                        "Manually view recently retained removed items. No restore or edit."),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth())
                }
            }

            Spacer(Modifier.height(12.dp))

            SectionCard {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                    TextButton(
                        onClick = { (displayedPage as? RemovedSettingsPage.Root)?.let {
                            routes.openStocktake(it, ::rootCurrent)
                        } },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings.stocktake.checklist")
                    ) {
                        Text(I18n.s("分类盘点工作清单", "Stocktake checklist"),
                            modifier = Modifier.fillMaxWidth())
                    }
                    Text(I18n.s("手动逐项核对本机库存；仅本次页面记录勾选，不会调整数量。",
                        "Manually review local stock item by item. Temporary checks on this page only; no stock adjustment."),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth())
                }
            }

            Spacer(Modifier.height(20.dp))

            // ---- 隐私说明（简短，避免占太多空间）----
            Text(
                I18n.s(
                    "仅在你允许后才检查原版更新；更新检查连接 GitHub，下载后还会验证原包名、签名和文件。系统安装需要你逐步确认。未确认更新时不会自动重试。",
                    "Only check for original updates after your consent. Checks connect to GitHub; the downloaded package, signer and file are verified. System installation requires your explicit steps. Unconfirmed updates are not automatically retried."
                ),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            Spacer(Modifier.height(10.dp))

            Text(
                I18n.s(
                    "这是库存盘点（cn.levanll.inventory），使用原版的应用私有数据。同包名、同签名正常覆盖升级旨在保留原版数据，不会读取或自动迁移其他应用的数据。若已安装独立 Next，请保留它及其数据。" +
                        "可以手动保存并即时核验逻辑恢复文档，但当前不支持恢复。请不要先卸载原应用或清除数据；更换手机时也不要假定数据会保留。",
                    "This is InventoryLedger (cn.levanll.inventory), using the original application's private data. A normal update with the same package and signer is intended to retain original data; it does not read or automatically migrate data from another app. If you installed the separate Next edition, keep it and its data. " +
                        "You can manually save and immediately verify a logical recovery document, but restore is not supported currently. Do not uninstall the original app or clear its data first; do not assume data will be retained when switching phones."
                ),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            )

            Spacer(Modifier.height(32.dp))
        }
    }
}

/** Existing Settings route supplies exact parent/foreground ownership. */
@Composable
internal fun OriginalUpdatePanel(update:OriginalUpdateUiState,version:String,
    controller:OriginalUpdaterUiController,activity:MainActivity?,routeLease:UpdateSettingsRouteGate.Lease?,isCurrent:()->Boolean) {
    val label=I18n.s("检查更新","Check for updates")
    val unavailable=I18n.s("更新渠道未配置","Update channel unavailable")
    val consent=update.consent
    val allowed=consent==OriginalUpdateCheckPolicy.Consent.ALLOWED&&update.observed?.trusted==true
    fun current()=isCurrent()&&controller.state.value===update
    SectionCard {
        Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=12.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(label,fontSize=15.sp,color=MaterialTheme.colorScheme.onSurface)
                    Text(when{
                        !update.loaded->I18n.s("正在读取更新设置…","Reading update settings…")
                        !update.channelReady->I18n.s("当前更新渠道不可用，不会开始新的更新检查。","The update channel is unavailable; no new checks will start.")
                        !update.validConsent->I18n.s("更新设置未确认，不会发起请求。","Update settings are unverified; no request will start.")
                        update.observed?.proxyDirect==false->I18n.s("当前系统代理路径不支持应用内更新。不会绕过代理；请在官方 GitHub Releases 手动获取原包名正式签名更新。","The current system proxy route is unsupported for in-app updates. It will not be bypassed; use the official GitHub Releases for a signed original-package update.")
                        else->I18n.s("仅在允许后联网检查，可随时关闭。","Checks only after consent; you can turn it off.")
                    },fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Switch(modifier=Modifier.testTag("settings.update.switch").semantics {
                    contentDescription=label
                    if(!update.channelReady)stateDescription=unavailable
                },checked=allowed,enabled=if(allowed)update.canDisable
                    else consent==OriginalUpdateCheckPolicy.Consent.DENIED&&update.canEnable,
                    onCheckedChange={if(current())controller.setConsent(update,it)})
            }
            if(update.busy&&!allowed&&update.canDisable){
                UpdatePanelButton(I18n.s("停止更新检查","Stop update checks"),"settings.update.revoke",true){
                    if(current())controller.setConsent(update,false)
                }
            }
            if(update.validConsent&&consent==OriginalUpdateCheckPolicy.Consent.MISSING&&update.observed?.trusted==true){
                Text(I18n.s("尚未选择是否允许更新检查。允许后应用会最多每24小时自动检查一次。",
                    "Update checks are not yet authorized. If allowed, the app checks automatically no more than once per 24 hours."),
                    color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=12.sp)
                UpdatePanelButton(I18n.s("允许检查更新","Allow update checks"),"settings.update.allow",update.canEnable){
                    if(current())controller.setConsent(update,true)
                }
                UpdatePanelButton(I18n.s("不允许","Do not allow"),"settings.update.deny",update.canDisable){
                    if(current())controller.setConsent(update,false)
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    SectionCard {
        Row(Modifier.fillMaxWidth().testTag("settings.version").then(
            if(update.canManual)Modifier.clickable { if(current())controller.manual(update) }
            else Modifier.semantics(mergeDescendants=true){}).padding(horizontal=14.dp,vertical=14.dp),
            verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(I18n.s("当前版本","App version"),fontSize=15.sp,color=MaterialTheme.colorScheme.onSurface)
                if(update.canManual)Text(I18n.s("点按检查更新","Tap to check for updates"),fontSize=12.sp,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(update.state is OriginalUpdateOwner.State.Checking)Text(I18n.s("正在检查更新…","Checking for updates…"),
                    fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if(update.state is OriginalUpdateOwner.State.Checking){
                CircularProgressIndicator(Modifier.size(16.dp),strokeWidth=2.dp);Spacer(Modifier.width(8.dp))
            }
            Text("v$version",fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    val showStatus=update.state!==OriginalUpdateOwner.State.Idle||update.message!=null||
        update.observed?.restartPending==true||update.observed?.admission?.held==true
    if(!showStatus)return
    Spacer(Modifier.height(8.dp))
    val enabled=!update.busy
    SectionCard {
        Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=10.dp)){
            when(val state=update.state){
                OriginalUpdateOwner.State.Idle->Unit
                is OriginalUpdateOwner.State.Refused->{
                    if(state.reason!=OriginalUpdateCheckPolicy.Denial.THROTTLED)
                        UpdatePanelText(I18n.s("未开始更新检查。","No update check was started."))
                }
                OriginalUpdateOwner.State.NoVerifiedUpdate->UpdatePanelText(I18n.s("未确认有可用更新。","No update was confirmed."))
                OriginalUpdateOwner.State.Unavailable->{
                    if(update.channelReady)UpdatePanelText(I18n.s("更新未确认，没有自动重试。","Update unconfirmed; no automatic retry."))
                }
                is OriginalUpdateOwner.State.Checking->UpdatePanelButton(I18n.s("取消检查","Cancel check"),
                    "settings.update.cancelCheck",enabled){if(current())controller.cancel(update)}
                is OriginalUpdateOwner.State.Verified->{
                    val descriptor=state.receipt.completion.candidate.descriptor
                    UpdatePanelText(I18n.s("验证的更新信息：v${descriptor.version}，${descriptor.bytes} 字节。下载后还需验证安装包。",
                        "Verified update metadata: v${descriptor.version}, ${descriptor.bytes} bytes. The downloaded APK still needs verification."))
                    UpdatePanelButton(I18n.s("下载并验证","Download and verify"),"settings.update.download",enabled){
                        if(current())controller.download(update)
                    }
                    UpdatePanelButton(I18n.s("以后再说","Later"),"settings.update.later",enabled){
                        if(current())controller.dismiss(update)
                    }
                }
                is OriginalUpdateOwner.State.Downloading->{
                    UpdatePanelText(I18n.s("正在下载并验证安装包…","Downloading and verifying the APK…"))
                    UpdatePanelButton(I18n.s("取消","Cancel"),"settings.update.cancel",enabled){
                        if(current())controller.cancel(update)
                    }
                }
                is OriginalUpdateOwner.State.Downloaded->{
                    UpdatePanelText(I18n.s("安装包已验证。需要你明确选择准备安装。","APK verified. Choose explicitly to prepare installation."))
                    if(update.observed?.permissionAllowed==true)
                        UpdatePanelButton(I18n.s("准备安装","Prepare installation"),"settings.update.prepare",enabled){
                            if(current())controller.prepare(update)
                        }
                    else {
                        UpdatePanelText(I18n.s("请在系统设置的“安装未知应用”中选择是否允许库存盘点安装更新，返回后再手动准备安装。",
                            "Choose whether to allow InventoryLedger in system Install unknown apps settings. Return and prepare installation manually."))
                        if(update.observed?.permissionAllowed==false)
                            UpdatePanelButton(I18n.s("打开系统授权设置","Open system permission settings"),"settings.update.permission",enabled&&activity!=null&&routeLease!=null){
                                if(current()&&activity!=null&&routeLease!=null&&activity.ownsUpdateSettingsLease(routeLease))
                                    controller.openPermission(update,activity,routeLease)
                            }
                    }
                    UpdatePanelButton(I18n.s("取消","Cancel"),"settings.update.cancel",enabled){
                        if(current())controller.cancel(update)
                    }
                }
                is OriginalUpdateOwner.State.PreparingInstall->{
                    UpdatePanelText(I18n.s("正在准备系统安装会话…","Preparing system installation…"))
                    UpdatePanelButton(I18n.s("取消","Cancel"),"settings.update.cancel",enabled){if(current())controller.cancel(update)}
                }
                is OriginalUpdateOwner.State.InstallReady->{
                    UpdatePanelText(I18n.s("已准备完成。提交系统安装后仍需你的确认，不能保证撤销已提交的请求。",
                        "Ready. Submitting to the system still requires your confirmation; submitted requests cannot be guaranteed canceled."))
                    UpdatePanelButton(I18n.s("确认提交安装","Confirm installation request"),"settings.update.confirm",enabled){
                        if(current())controller.confirm(update)
                    }
                    UpdatePanelButton(I18n.s("取消","Cancel"),"settings.update.cancel",enabled){if(current())controller.cancel(update)}
                }
                is OriginalUpdateOwner.State.ConfirmingInstall->{
                    UpdatePanelText(I18n.s("正在确认系统安装请求…","Confirming the system installation request…"))
                    UpdatePanelButton(I18n.s("取消","Cancel"),"settings.update.cancel",enabled){if(current())controller.cancel(update)}
                }
                is OriginalUpdateOwner.State.CommitReserved->{
                    UpdatePanelText(I18n.s("安装请求正在由系统处理，尚未确认安装成功。可离开设置继续使用库存。",
                        "The system is processing the installation request; installation is not confirmed. You may leave Settings and use inventory."))
                    if(update.pending!=null)UpdatePanelButton(I18n.s("继续系统安装确认","Continue system confirmation"),
                        "settings.update.continue",enabled&&activity!=null&&routeLease!=null){
                        if(current()&&activity!=null&&routeLease!=null&&activity.ownsUpdateSettingsLease(routeLease))
                            controller.continueInstall(update,activity,routeLease)
                    }
                }
                is OriginalUpdateOwner.State.InstallReported->UpdatePanelText(
                    if(state.terminal==OriginalInstallerCallbackGate.Terminal.SUCCESS_REPORTED)
                        I18n.s("系统报告成功。尚需重新打开应用并核验实际版本。","The system reported success. Reopen the app to verify the installed version.")
                    else I18n.s("系统报告安装失败，未自动重试。","The system reported installation failure; no automatic retry."))
            }
            if(update.observed?.restartPending==true){
                UpdatePanelText(I18n.s("检测到上次安装的待核验记录。仅核验本机已安装版本及安全记录，不修改库存或同意设置。",
                    "A prior installation needs verification. Verify the local installed version and safety record only; inventory and consent are not changed."))
                UpdatePanelButton(I18n.s("核验已安装版本","Verify installed version"),"settings.update.reconcile",enabled){
                    if(current())controller.reconcile(update)
                }
            }else if(update.observed?.admission?.held==true&&update.state !is OriginalUpdateOwner.State.CommitReserved)
                UpdatePanelText(I18n.s("更新流程暂时保留，不会自动继续。请勿卸载原版或清除库存数据。",
                    "The update flow is held and will not resume automatically. Do not uninstall the original app or clear inventory data."))
            update.message?.let{message->
                UpdatePanelText(when(message){
                    OriginalUpdateUiState.Message.NOT_CONFIRMED->I18n.s("操作未确认。不会自动重试。","Action unconfirmed; no automatic retry.")
                    OriginalUpdateUiState.Message.PERMISSION_SETTINGS_OPENED->I18n.s("返回后请手动选择下一步。","After returning, choose the next step manually.")
                    OriginalUpdateUiState.Message.REOPEN_AFTER_VERIFICATION->I18n.s("核验通过。请重新打开应用以恢复正常更新检查。","Verification passed. Reopen the app for normal update checks.")
                    OriginalUpdateUiState.Message.RECONCILIATION_HELD->I18n.s("核验未通过，更新仍保留。","Verification unconfirmed; the update remains held.")
                })
            }
        }
    }
}

@Composable private fun UpdatePanelText(text:String){
    Text(text,modifier=Modifier.fillMaxWidth().padding(vertical=4.dp),fontSize=13.sp,
        color=MaterialTheme.colorScheme.onSurfaceVariant)
}
@Composable private fun UpdatePanelButton(text:String,tag:String,enabled:Boolean,onClick:()->Unit){
    TextButton(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){
        Text(text,modifier=Modifier.fillMaxWidth())
    }
}

/** 设置项的统一卡片外壳，保持与列表项一致的圆角与底色 */
@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
    ) {
        content()
    }
}
