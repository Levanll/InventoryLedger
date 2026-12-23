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
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.domain.recovery.ExportPhase
import cn.levanll.inventory.domain.recovery.ExportSnapshotState

/**
 * 设置面板。
 *
 * 只放与「应用本身」相关的开关，不放库存数据相关的操作 ——
 * 那些已经各自有入口，集中到这里会让用户找不到。
 */
@Composable
fun SettingsScreen(
    vm: MainViewModel,
    onClose: () -> Unit,
    canChooseExportDestination: Boolean,
    onChooseExportDestination: () -> Unit
) {
    val st by vm.settings.collectAsState()
    val exportState by vm.exportSnapshotState.collectAsState()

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
                    .clickable { onClose() }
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
                            I18n.s("检查更新", "Check for updates"),
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            I18n.s(
                                "启动时向 GitHub 查询版本号，可随时关闭",
                                "Asks GitHub for the latest version on launch; can be turned off"
                            ),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = st.updateCheckEnabled == true,
                        onCheckedChange = { vm.setUpdateCheckEnabled(it) }
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // ---- 版本 ----
            SectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = st.updateCheckEnabled == true) {
                            vm.checkForUpdateManually()
                        }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            I18n.s("版本", "Version"),
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (st.updateCheckEnabled == true) {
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
                    val hasNew = st.newVersion != null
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
                                .clickable { I18n.toggle() }
                                .padding(vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            ExportSnapshotCard(
                state = exportState,
                canChoose = canChooseExportDestination,
                onPrepare = vm::prepareExportSnapshot,
                onDiscard = vm::discardExportSnapshot,
                onChoose = onChooseExportDestination
            )

            Spacer(Modifier.height(20.dp))

            // ---- 隐私说明（简短，避免占太多空间）----
            Text(
                I18n.s(
                    "更新检查只发送一个版本查询请求，不含任何库存或个人信息。",
                    "Update checks send a single version query and contain no inventory or personal data."
                ),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            Spacer(Modifier.height(10.dp))

            Text(
                I18n.s(
                    "库存数据保存在此设备上。可主动导出逻辑快照，但应用尚不支持从文件恢复。" +
                        "清除应用数据、卸载或更换手机时，请不要假定数据会保留。",
                    "Inventory data is stored on this device. You can explicitly export a logical snapshot, but the app cannot restore from a file yet. " +
                        "Do not assume your data will be kept if you clear app data, uninstall the app, or switch phones."
                ),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            )

            Spacer(Modifier.height(32.dp))
        }
    }
}

/** No background or automatic export: every document write follows a picker result. */
@Composable
private fun ExportSnapshotCard(
    state: ExportSnapshotState,
    canChoose: Boolean,
    onPrepare: () -> Unit,
    onDiscard: () -> Unit,
    onChoose: () -> Unit
) {
    SectionCard {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(I18n.s("导出库存快照", "Export inventory snapshot"),
                fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            Text(I18n.s(
                "快照为未加密 JSON，包含库存、历史流水、备注和条码等私密信息。" +
                    "所选文件服务可能同步到云端；请只保存到可信位置。当前应用不能从快照恢复数据。" +
                    "系统创建文件、写入中断或进程退出可能留下空文件或不完整文件；只信任核验成功的结果，应用不会自动删除。",
                "This unencrypted JSON snapshot contains private inventory, history, notes and barcodes. " +
                    "Your chosen file provider may sync it to the cloud; save only to a trusted location. " +
                    "The app cannot restore from this snapshot yet. Creation, interrupted writing or process loss may leave an empty or incomplete " +
                    "file. Trust only verified success; the app never deletes it automatically."
            ), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            val message = when (state.phase) {
                ExportPhase.IDLE -> null
                ExportPhase.PREPARING -> I18n.s("正在准备本地快照…", "Preparing local snapshot…")
                ExportPhase.READY -> I18n.s(
                    "已准备 ${state.bytes} 字节；尚未写入文件。", "${state.bytes} bytes ready; no file written.")
                ExportPhase.PICKER -> I18n.s("请选择保存位置，或取消。", "Choose a destination or cancel.")
                ExportPhase.WRITING -> I18n.s("正在写入并读回核验，请保持应用打开…", "Writing and verifying; keep the app open…")
                ExportPhase.VERIFIED -> I18n.s(
                    "快照已导出，读回时内容一致；这不是持久保存保证。尚不支持恢复。", "Snapshot exported; readback matched. This does not guarantee durable storage. Restore is not supported yet.")
                ExportPhase.CANCELLED -> I18n.s(
                    "本次已取消，应用未写入快照。文件选择器可能留下空文件；请勿依赖未核验文件。", "Cancelled; the app did not write a snapshot. The picker may leave an empty file; do not rely on unverified files.")
                ExportPhase.PREPARE_FAILED -> I18n.s(
                    "无法准备完整快照，未创建或写入文件。", "Could not prepare a complete snapshot; no file created or written.")
                ExportPhase.PICKER_FAILED -> I18n.s(
                    "无法完成文件选择，已丢弃待导出数据。", "Could not complete file selection; the draft was discarded.")
                ExportPhase.REFUSED -> I18n.s(
                    "保存位置不是有效系统文档、不可读或非空，未尝试写入。请检查文件后重试。", "Destination is not a valid system document, is unreadable or nonempty; no write attempted. Check it before retrying.")
                ExportPhase.UNVERIFIED -> I18n.s(
                    "无法核验导出结果；文件可能不完整。请勿依赖该文件，必要时手动删除后重试。", "Export could not be verified; the file may be incomplete. Do not rely on it; remove it manually if needed and retry.")
            }
            if (message != null) {
                Text(message, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("recovery.export.status"))
                Spacer(Modifier.height(8.dp))
            }
            when (state.phase) {
                ExportPhase.PREPARING -> OutlinedButton(onClick = onDiscard,
                    modifier = Modifier.testTag("recovery.export.discard")) {
                    Text(I18n.s("取消准备", "Cancel preparation"))
                }
                ExportPhase.READY -> {
                    Button(onClick = onChoose, enabled = canChoose,
                        modifier = Modifier.testTag("recovery.export.choose")) {
                        Text(I18n.s("选择保存位置", "Choose destination"))
                    }
                    if (!canChoose) {
                        Text(I18n.s("另一个文件选择器仍未结束，请先返回或取消。如果选择器已中断，请关闭此应用任务后重新打开。", "Another document picker is pending; return or cancel it first. If interrupted, close this app task and reopen it."),
                            fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = onDiscard, modifier = Modifier.testTag("recovery.export.discard")) {
                        Text(I18n.s("丢弃快照", "Discard snapshot"))
                    }
                }
                ExportPhase.PICKER, ExportPhase.WRITING -> Unit
                else -> Button(onClick = onPrepare, modifier = Modifier.testTag("recovery.export.prepare")) {
                    Text(I18n.s("准备导出快照", "Prepare snapshot"))
                }
            }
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
