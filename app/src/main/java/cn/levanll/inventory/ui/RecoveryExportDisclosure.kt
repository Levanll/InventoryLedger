package cn.levanll.inventory.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cn.levanll.inventory.i18n.I18n

/** A separate in-page mode; the primary action follows the disclosure in the scroll. */
@Composable
internal fun RecoveryExportDisclosure(
    displayed: RecoveryExportUiState,
    allowed: Boolean,
    onChoose: () -> Unit,
    onConfirm: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().testTag("recovery.export.list"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(I18n.s("保存恢复文档", "Save recovery document"),
                    modifier = Modifier.fillMaxWidth().testTag("recovery.export.title"),
                    style = MaterialTheme.typography.titleLarge)
            }
            item {
                ExportText(I18n.s(
                    "保存当前库存逻辑数据：商品、全部出入库流水、备注、保留的零库存与已删除记录、分类、规则、表单及条码备忘和编号序列。图片位置引用可能也会包含；不含实际图片、应用设置或独立凭据存储。",
                    "This saves current logical inventory data: items, all stock history, notes, retained zero-stock and deleted records, categories, rules, form and barcode memos, and ID sequences. Image location references may be included; actual images, app preferences and separate credential stores are not included."
                ), "scope")
            }
            item {
                ExportText(I18n.s(
                    "文件未加密、未脱敏，记录文字可能含私密或类似凭据的信息。请选择可信位置，妥善保管；所选文件提供方可能上传至云端，能访问文件的人可阅读。",
                    "The file is unencrypted and unredacted. Record text may contain sensitive or credential-like information. Choose a trusted location and keep it private; the selected document provider may upload it to the cloud, and anyone with access can read it."
                ), "privacy")
            }
            item {
                ExportText(I18n.s(
                    "选定位置并返回本页后，还需要再次确认才会读取快照并写入。上限 8 MiB、10 万行、每个文字字段 64 KiB，超限或无效时不会截断导出。",
                    "After choosing a location, return here and confirm again before capturing or writing the snapshot. Limits: 8 MiB, 100,000 rows, 64 KiB per text field. Invalid or oversized data is not silently truncated."
                ), "limits")
            }
            item {
                ExportText(I18n.s(
                    "仅用于保存数据，目前不支持导入或恢复。这不是可恢复备份的证明，不能迁移旧版。请保留旧版及数据。",
                    "For preservation only. Import and restore are not supported yet. This is not proof of a restorable backup and cannot migrate the old edition. Keep the old app and its data."
                ), "restore")
            }
            item {
                ExportText(I18n.s(
                    "取消、离开或失败可能留下空文件、未完成文件。仅在本次写入及回读校验成功后，才能视为已完成的导出；仍不能证明长期保存或可安全恢复。",
                    "Cancelling, leaving or failure may leave an empty or partial file. Treat the export as completed only after this attempt reports successful write and readback; that does not prove durable storage or safe restoration."
                ), "partial")
            }
            when (displayed) {
                is RecoveryExportUiState.Disclosure -> item {
                    TextButton(onClick = onChoose, enabled = allowed,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("recovery.export.choose"),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        Text(I18n.s("选择文件位置", "Choose document location"),
                            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                    }
                    if (!allowed) ExportText(I18n.s("暂不可导出，请等待当前操作结束。",
                        "Export temporarily unavailable. Wait for the current operation."), "blocked")
                }
                is RecoveryExportUiState.Picking, is RecoveryExportUiState.WaitingResume -> item {
                    ExportText(I18n.s("等待选择位置…", "Waiting for document selection…"), "picking")
                }
                is RecoveryExportUiState.ConfirmSelection -> item {
                    ExportText(I18n.s(
                        "已返回所选位置，尚未为本次导出读取或写入库存数据。系统可能已创建空文件。只有再次点击下方按钮，才会向本次选择的文档写入未加密数据。",
                        "Location selected. Inventory data has not been read or written for this export. The picker may have created an empty document. Only the button below writes unencrypted data to this selected document."
                    ), "confirm.notice")
                    TextButton(onClick = onConfirm, enabled = allowed,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("recovery.export.confirm"),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        Text(I18n.s("现在写入所选文档", "Write selected document now"),
                            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                            onTextLayout = {})
                    }
                }
                is RecoveryExportUiState.Writing -> item {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CircularProgressIndicator()
                        ExportText(I18n.s("正在读取、保存及回读校验…", "Capturing, saving and checking readback…"), "writing")
                    }
                }
                is RecoveryExportUiState.Terminal -> {
                    item { ExportText(exportResultText(displayed), "result") }
                    if (displayed.status == RecoveryExportStatus.VERIFIED && displayed.hasBlockers) item {
                        ExportText(I18n.s("本次数据包含恢复合约阻断发现；不代表可以安全恢复。",
                            "This data contains recovery contract blockers. It is not safe-restore evidence."), "blockers")
                    }
                }
                is RecoveryExportUiState.Closed -> Unit
            }
        }
        TextButton(onClick = onClose,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("recovery.export.close"),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            Text(if (displayed is RecoveryExportUiState.Terminal) I18n.s("返回检查", "Back to review")
                else I18n.s("取消", "Cancel"), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ExportText(text: String, tag: String) =
    Text(text, modifier = Modifier.fillMaxWidth().testTag("recovery.export.$tag"),
        style = MaterialTheme.typography.bodyMedium)

private fun exportResultText(state: RecoveryExportUiState.Terminal): String = when (state.status) {
    RecoveryExportStatus.VERIFIED -> I18n.s(
        "已写入并完成本次回读校验（${state.bytes} 字节）。请妥善保管文件；尚不能导入或恢复。",
        "Written and read back successfully (${state.bytes} bytes). Keep the file private; import and restore are not supported yet."
    )
    RecoveryExportStatus.CANCELLED -> I18n.s("已取消，不会写入数据；系统可能留下空文件。",
        "Cancelled without writing data; the picker may have left an empty document.")
    RecoveryExportStatus.PICKER_FAILED -> I18n.s("未能完成位置选择；没有写入数据，可能留下空文件。",
        "Could not complete location selection. No data was written; an empty document may remain.")
    RecoveryExportStatus.SELECTION_UNAVAILABLE -> I18n.s("所选文档不可访问，未读取或写入库存数据。",
        "The selected document is unavailable. No inventory data was read or written.")
    RecoveryExportStatus.CAPTURE_UNAVAILABLE -> I18n.s("无法取得完整数据；未打开文档写入，可能留下空文件。",
        "Complete capture unavailable. The document was not opened for writing; an empty document may remain.")
    RecoveryExportStatus.UNVERIFIED -> I18n.s("无法确认导出完整性，文件可能不完整或已改变。请勿将其视为已校验文件。",
        "The export could not be verified. The document may be incomplete or changed; do not treat it as verified.")
}
