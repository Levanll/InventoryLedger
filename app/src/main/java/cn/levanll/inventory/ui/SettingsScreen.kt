package cn.levanll.inventory.ui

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
        is RemovedSettingsPage.Removed -> {
            key(displayedPage) {
                RemovedItemReviewScreen(vm = vm, route = displayedPage, isCurrent = ::pageCurrent,
                    onClose = { if (pageCurrent()) routes.close(displayedPage) })
            }
            return
        }
        is RemovedSettingsPage.Root -> Unit
    }
    val st by vm.settings.collectAsState()
    val updateLabel = I18n.s("检查更新", "Check for updates")
    val unavailableState = I18n.s("更新渠道未配置", "Update channel unavailable")
    val canCheckManually = st.updateChannelAvailable && st.updateCheckEnabled == true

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

            // ---- 检查更新开关 ----
            SectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            updateLabel,
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            if (st.updateChannelAvailable) I18n.s(
                                "检查已配置的更新渠道，可随时关闭",
                                "Checks the configured update channel; can be turned off"
                            ) else I18n.s(
                                "当前版本仅支持手动更新；不会发送更新请求。",
                                "This version requires manual updates; no update requests are sent."
                            ),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        modifier = Modifier
                            .testTag("settings.update.switch")
                            .semantics {
                                contentDescription = updateLabel
                                if (!st.updateChannelAvailable) stateDescription = unavailableState
                            },
                        checked = st.updateChannelAvailable && st.updateCheckEnabled == true,
                        enabled = st.updateChannelAvailable,
                        onCheckedChange = { if (rootCurrent()) vm.setUpdateCheckEnabled(it) }
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // ---- 版本 ----
            SectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings.version")
                        .then(
                            if (canCheckManually) Modifier.clickable { if (rootCurrent()) vm.checkForUpdateManually() }
                            else Modifier.semantics(mergeDescendants = true) { }
                        )
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            I18n.s("当前版本", "App version"),
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (canCheckManually) {
                            Text(
                                if (st.checking) I18n.s("正在检查更新…", "Checking for updates…")
                                else I18n.s("点按检查更新", "Tap to check for updates"),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (st.checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                    }

                    // 有新版时显式标出，用户不用点进去才知道
                    val hasNew = st.updateChannelAvailable && st.newVersion != null
                    Text(
                        buildString {
                            append("v${st.currentVersion}")
                            if (hasNew) append(I18n.s(" (有更新)", " (update available)"))
                        },
                        fontSize = 14.sp,
                        fontWeight = if (hasNew) FontWeight.Medium else FontWeight.Normal,
                        color = if (hasNew) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ---- 手动检查的一次性提示 ----
            val msg = st.lastCheckMessage
            if (msg != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    msg,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }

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

            Spacer(Modifier.height(20.dp))

            // ---- 隐私说明（简短，避免占太多空间）----
            Text(
                I18n.s(
                    "当前应用内更新渠道未配置，不会联网检查更新。请仅手动安装已验证的原包名正式签名更新。",
                    "The in-app update channel is not configured, so no update requests are sent. Install only verified, officially signed updates for the original package manually."
                ),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            Spacer(Modifier.height(10.dp))

            Text(
                I18n.s(
                    "这是库存盘点（cn.levanll.inventory），使用原版的应用私有数据。同包名、同签名正常覆盖升级旨在保留原版数据，不会读取或自动迁移其他应用的数据。若已安装独立 Next，请保留它及其数据。" +
                        "当前不支持备份、导出或恢复。请不要先卸载原应用或清除数据；更换手机时也不要假定数据会保留。",
                    "This is InventoryLedger (cn.levanll.inventory), using the original application's private data. A normal update with the same package and signer is intended to retain original data; it does not read or automatically migrate data from another app. If you installed the separate Next edition, keep it and its data. " +
                        "Backup, export and restore are not supported currently. Do not uninstall the original app or clear its data first; do not assume data will be retained when switching phones."
                ),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            )

            Spacer(Modifier.height(32.dp))
        }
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
