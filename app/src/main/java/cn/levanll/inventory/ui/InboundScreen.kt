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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.UnitNames
import cn.levanll.inventory.i18n.CategoryNames
import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.domain.localDateToPickerMillis
import cn.levanll.inventory.domain.pickerMillisToLocalDate
import cn.levanll.inventory.domain.startOfDay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val inboundQuantityPattern = Regex("[0-9]{1,6}(?:[.,][0-9]{1,2})?")

internal fun parseInboundQuantity(raw: String): Double? {
    val text = raw.trim()
    if (!inboundQuantityPattern.matches(text)) return null
    return text.replace(',', '.').toDoubleOrNull()?.takeIf { it in 1.0..Constants.QTY_MAX }
}

/**
 * 入库页
 *
 * 能力：
 *   1. 顶部扫码入口（相机权限运行时申请）
 *   2. 保质期区块（默认关闭，开启后填生产日期 + 保质期天数）
 *   3. 三级分类选择器（显示完整路径，缩进表达层级，可新建）
 *   4. 条码改名冲突的三选项（沿用原名 / 改为新名 / 新建条目）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InboundScreen(
    vm: MainViewModel,
    onSaved: (InboundSaveCompletion) -> Unit,
    onClose: () -> Unit
) {
    val s by vm.inbound.collectAsState()
    if (s.initializing || s.openError != null) {
        val message = when (s.openError) {
            InboundOpenError.PRESET_UNAVAILABLE -> I18n.s(
                "这个商品已不可用。请返回后重新选择。", "This item is no longer available. Go back and select it again."
            )
            InboundOpenError.BARCODE_REOPEN_REQUIRED -> I18n.s(
                "原商品状态需要重新确认。请返回库存，重新选择原商品。",
                "The original item needs to be checked again. Return to inventory and select it again."
            )
            InboundOpenError.READ_FAILED -> I18n.s(
                "无法打开入库表单。请返回后重试。", "Could not open stock entry. Go back and try again."
            )
            null -> I18n.s("正在载入入库表单…", "Loading stock entry…")
        }
        AlertDialog(
            onDismissRequest = onClose,
            properties = DialogProperties(dismissOnClickOutside = false),
            title = { Text(I18n.s("入库", "Stock entry")) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = onClose) { Text(I18n.s("返回", "Back")) } }
        )
        return
    }
    val thresholdValid = s.existingItemId != null || parseLowThresholdDraft(s.lowThresholdText) != null
    val productionDateMissing = s.expiryEnabled && s.productionDate == null
    val shelfLifeInvalid = s.expiryEnabled && (s.shelfLifeDays ?: 0) <= 0
    val cmState by vm.catManage.collectAsState()
    var showUnitPicker by remember { mutableStateOf(false) }
    var showCatPicker by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var exactQuantityDraft by remember { mutableStateOf<String?>(null) }

    // 扫码全屏覆盖
    if (s.showScanner) {
        ScanScreen(
            onScanned = { code -> vm.onBarcodeScanned(code) },
            onClose = { vm.closeScanner() }
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 标题栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(start = 4.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.size(48.dp).clickable { onClose() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.ArrowBack, I18n.s("返回", "Back"),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Text(
                    I18n.s("入库", "Add Stock"),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                val valid = s.name.trim().isNotEmpty() && s.qty > 0 && !s.saving && !s.selectingSuggestion &&
                    thresholdValid && !productionDateMissing && !shelfLifeInvalid &&
                    s.nameConflict == null && s.dupPayload == null && !s.expiryBatchConflict &&
                    (s.blockedConflictBarcodes.isEmpty() || !s.lookingUp)
                Box(
                    modifier = Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = valid) {
                            vm.inboundSave(false, onSaved)
                        }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        when {
                            s.saving -> I18n.s("保存中…", "Saving…")
                            s.selectingSuggestion -> I18n.s("正在选择…", "Selecting item…")
                            else -> I18n.s("保存", "Save")
                        },
                        fontSize = 15.sp,
                        color = if (valid) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // ---- 扫码入口 ----
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable { vm.openScanner() }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.QrCodeScanner, I18n.s("扫码", "Scan"),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            I18n.s("扫码入库", "Scan to add"),
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (s.barcode != null) {
                            Text(
                                I18n.s("条码 ${s.barcode}", "Barcode ${s.barcode}"),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Text("›", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                if (s.blockedConflictBarcodes.isNotEmpty() && s.barcode == null) {
                    Text(
                        I18n.s(
                            "此草稿不使用原条码；旧物品条码保留。暂不支持转移，可扫描其他条码。",
                            "This draft does not use the original barcode. The old item keeps its barcode. Moving it is not supported yet. You may scan a different barcode."
                        ),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().testTag("inbound.barcode.unlinked.notice")
                    )
                }

                // ---- 扫码查到的商品建议 ----
                val sug = s.scanSuggestion
                if (s.lookingUp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            I18n.s("正在查询商品信息…", "Looking up product…"),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else if (sug != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            I18n.s("查到商品信息", "Product found"),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            if (sug.brand != null) "${sug.brand} ${sug.name}" else sug.name,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (sug.spec != null) {
                            Text(
                                I18n.s("规格 ${sug.spec}", "Spec ${sug.spec}"),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (sug.categoryHint != null) {
                            Text(
                                I18n.s("参考分类 ${sug.categoryHint}", "Suggested ${CategoryNames.ofPath(sug.categoryHint)}"),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(19.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                                    .clickable { vm.applyScanSuggestion() },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(I18n.s("采用", "Use"), fontSize = 14.sp, color = Color.White)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(19.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { vm.dismissScanSuggestion() },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    I18n.s("手动填写", "Enter manually"),
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        Text(
                            I18n.s("商品库数据可能不准确，采用后可继续修改", "Product data may be inaccurate; you can edit after using"),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // 名称
                Column {
                    SectionLabel(I18n.s("名称", "Name"), required = true)
                    OutlinedTextField(
                        value = s.name,
                        onValueChange = { vm.inboundNameChanged(it) },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(I18n.s("例如：牛奶", "e.g. Milk"), fontSize = 15.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        trailingIcon = {
                            if (s.name.isNotEmpty()) {
                                Text(
                                    "✕",
                                    fontSize = 14.sp,
                                    modifier = Modifier
                                        .clickable { vm.inboundNameChanged("") }
                                        .padding(8.dp)
                                )
                            }
                        }
                    )
                }

                // 联想面板
                if (s.suggests.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                    ) {
                        s.suggests.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                                    .clickable { vm.inboundUseSuggestion(item) }
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        item.name, fontSize = 15.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        CategoryNames.ofPath(item.categoryPath()),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    I18n.s("已存 ${fmtQty(item.quantity)}", "In stock ${fmtQty(item.quantity)}"),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                // Capture the displayed attachment, not the delegated latest state
                // at click time (a later form may look identical).
                val displayedAttachment = s
                // 追加模式提示
                if (displayedAttachment.existingItemId != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0x1A007DFF), RoundedCornerShape(8.dp))
                            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            I18n.s("追加到已有商品；改名会提示确认", "Appending to an existing item; renaming asks for confirmation"),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            if (displayedAttachment.barcode.isNullOrBlank()) I18n.s("改为新建", "Create new instead")
                            else I18n.s("另建商品（保留原条码归属）", "Create new instead (keep old barcode)"),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clickable(enabled = canExitAppendMode(displayedAttachment)) { vm.exitAppendMode(displayedAttachment) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                // 规格
                Column {
                    SectionLabel(I18n.s("规格", "Spec"))
                    OutlinedTextField(
                        value = s.spec,
                        onValueChange = { vm.inboundSpecChanged(it) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = s.existingItemId == null,
                        placeholder = { Text(I18n.s("例如：全脂 250ml", "e.g. Whole 250ml"), fontSize = 15.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                // 单位
                Column {
                    SectionLabel(I18n.s("单位", "Unit"))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable { if (s.existingItemId == null) showUnitPicker = true }
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(UnitNames.of(s.unit), fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text("▾", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                // 数量
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            SectionLabel(I18n.s("数量", "Quantity"), required = true)
                        }
                        TextButton(
                            enabled = !s.saving,
                            onClick = { exactQuantityDraft = fmtQty(s.qty) }
                        ) { Text(I18n.s("输入精确数量", "Enter exact quantity")) }
                    }
                    QtyStepper(
                        qty = s.qty,
                        unit = s.unit,
                        min = 1.0,
                        max = Constants.QTY_MAX,
                        onChange = { vm.inboundQtyChanged(it) }
                    )
                }

                // 分类
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            I18n.s("分类", "Category"), fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        if (s.needConfirm && s.categoryId != null) {
                            Text(I18n.s("请确认", "Please confirm"), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        } else if (s.categoryId == null) {
                            Text(
                                I18n.s("未自动识别", "Not detected"), fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            I18n.s("修改 ›", "Change ›"), fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable { showCatPicker = true }
                                .padding(start = 8.dp)
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    if (s.categoryId != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                s.categoryPath.ifEmpty { I18n.s("未分类", "Uncategorized") },
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                // ---- 保质期 ----
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                I18n.s("启用保质期", "Track expiry"),
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                if (s.expiryEnabled) I18n.s("到期后会在列表中提醒", "Will alert in the list when expiring")
                                else I18n.s("默认关闭，需要时打开", "Off by default, turn on when needed"),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            modifier = Modifier.testTag("inbound.expiry.switch"),
                            checked = s.expiryEnabled,
                            onCheckedChange = { vm.setExpiryEnabled(it) }
                        )
                    }

                    if (s.expiryEnabled) {
                        Spacer(Modifier.height(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            // 生产日期
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .testTag("inbound.production-date")
                                    .clickable { showDatePicker = true }
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    I18n.s("生产日期", "Production date"),
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(72.dp)
                                )
                                Text(
                                    s.productionDate?.let { fmtDate(it) } ?: I18n.s("未设置", "Not set"),
                                    fontSize = 14.sp,
                                    color = if (s.productionDate == null)
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f).testTag("inbound.production-date.value")
                                )
                                Icon(
                                    Icons.Default.DateRange, I18n.s("选择日期", "Select date"),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            if (productionDateMissing) {
                                Text(
                                    I18n.s("请选择生产日期", "Choose a production date"),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }

                            // 保质期天数
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .padding(horizontal = 14.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    I18n.s("保质期", "Shelf life"),
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(72.dp)
                                )
                                OutlinedTextField(
                                    value = s.shelfLifeDays?.toString() ?: "",
                                    onValueChange = { v -> vm.setShelfLifeDays(v.toIntOrNull()) },
                                    modifier = Modifier.weight(1f),
                                    placeholder = { Text(I18n.s("天数", "days"), fontSize = 14.sp) },
                                    isError = shelfLifeInvalid,
                                    supportingText = if (shelfLifeInvalid) {
                                        { Text(I18n.s("请输入正整数天数", "Enter a positive whole number of days")) }
                                    } else null,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    I18n.s("天", "days"),
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            // 快捷预设
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(7, 30, 90, 180, 365).forEach { d ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable { vm.setShelfLifeDays(d) }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            I18n.s("$d 天", "$d d"),
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }

                            val prod = s.productionDate
                            val days = s.shelfLifeDays
                            if (prod != null && days != null && days > 0) {
                                val expiry = prod + days.toLong() * 86400000L
                                val now = System.currentTimeMillis()
                                val preview = editorExpiryPreview(expiry, now, startOfDay(now))
                                val n = preview.days
                                val date = fmtDate(expiry)
                                Text(
                                    when {
                                        !preview.expired -> I18n.s(
                                            "预计 ${date} 到期（还剩 $n 天）",
                                            "Expires $date ($n ${if (n == 1) "day" else "days"} left)"
                                        )
                                        n == 0 -> I18n.s(
                                            "预计 ${date} 到期（已过期不到 1 天）",
                                            "Expires $date (expired less than 1 day)"
                                        )
                                        else -> I18n.s(
                                            "预计 ${date} 到期（已过期 $n 天）",
                                            "Expires $date (expired $n ${if (n == 1) "day" else "days"})"
                                        )
                                    },
                                    fontSize = 12.sp,
                                    color = if (preview.warn) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // 追加到指定商品时保留其原阈值；只有新件流程使用表单阈值。
                if (s.existingItemId == null) Column {
                    SectionLabel(I18n.s("低库存提醒（可选）", "Low stock alert (optional)"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            I18n.s("低于", "Below"), fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(
                            value = s.lowThresholdText,
                            onValueChange = vm::inboundThresholdChanged,
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            isError = !thresholdValid,
                            supportingText = if (!thresholdValid) {
                                { Text(I18n.s("请输入有效的非负数", "Enter a valid non-negative number")) }
                            } else null,
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            UnitNames.of(s.unit), fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(Modifier.height(48.dp))
            }
        }

        exactQuantityDraft?.let { draft ->
            val quantity = parseInboundQuantity(draft)
            val unit = UnitNames.of(s.unit)
            AlertDialog(
                onDismissRequest = { exactQuantityDraft = null },
                title = { Text(I18n.s("输入精确数量", "Enter exact quantity")) },
                text = {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { exactQuantityDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(I18n.s("数量（$unit）", "Quantity ($unit)")) },
                        supportingText = {
                            Text(I18n.s(
                                "1–999999，最多两位小数。不使用千位分隔符。",
                                "1–999999, up to two decimal places. No thousands separators."
                            ))
                        },
                        isError = quantity == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = quantity != null && !s.saving,
                        onClick = {
                            if (quantity != null) vm.inboundQtyChanged(quantity)
                            exactQuantityDraft = null
                        }
                    ) { Text(I18n.s("应用", "Apply")) }
                },
                dismissButton = {
                    TextButton(onClick = { exactQuantityDraft = null }) { Text(I18n.s("取消", "Cancel")) }
                }
            )
        }

        // ---- 单位选择器 ----
        if (showUnitPicker) {
            AlertDialog(
                onDismissRequest = { showUnitPicker = false },
                title = { Text(I18n.s("选择单位", "Select unit"), fontSize = 16.sp) },
                text = {
                    Column {
                        Constants.UNITS.chunked(3).forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                row.forEach { u ->
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(38.dp)
                                            .clip(RoundedCornerShape(19.dp))
                                            .background(
                                                if (u == s.unit) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.surfaceVariant
                                            )
                                            .clickable {
                                                vm.inboundUnitChanged(u)
                                                showUnitPicker = false
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            UnitNames.of(u), fontSize = 14.sp,
                                            color = if (u == s.unit) Color.White
                                            else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                },
                confirmButton = {}
            )
        }

        // ---- 三级分类选择器 ----
        if (showCatPicker) {
            AlertDialog(
                onDismissRequest = { showCatPicker = false },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(I18n.s("选择分类", "Select category"), fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Text(
                            I18n.s("＋ 新建", "+ New"),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clickable {
                                    showCatPicker = false
                                    vm.openCreateCategory(null, "")
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        s.allCats.forEach { c ->
                            val indent = (c.depth - 1) * 16
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp)
                                    .clickable {
                                        vm.inboundPickCategory(c.id)
                                        showCatPicker = false
                                    }
                                    .padding(start = indent.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    CategoryNames.of(c.name),
                                    fontSize = if (c.depth == 1) 15.sp else 14.sp,
                                    fontWeight = if (c.depth == 1) FontWeight.Medium
                                    else FontWeight.Normal,
                                    color = when (c.depth) {
                                        1 -> MaterialTheme.colorScheme.onSurface
                                        2 -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                // 二级分类右侧提供「在此下新建三级」
                                if (c.depth == 2) {
                                    Text(
                                        "＋",
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clickable {
                                                showCatPicker = false
                                                vm.openCreateCategory(c.id, c.pathName)
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                                if (c.id == s.categoryId) {
                                    Text(
                                        "✓",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {}
            )
        }

        // ---- 条码改名冲突：三选项 ----
        val conflict = s.nameConflict
        if (conflict != null) {
            AlertDialog(
                onDismissRequest = { vm.dismissNameConflict(conflict) },
                properties = DialogProperties(dismissOnBackPress = !s.saving, dismissOnClickOutside = !s.saving),
                title = { Text(I18n.s("该条码已有记录", "This barcode already exists"), fontSize = 16.sp, fontWeight = FontWeight.Medium) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            I18n.s("条码 ${conflict.barcode}", "Barcode ${conflict.barcode}"),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            I18n.s(
                                "已有商品：${conflict.oldName}\n你改为：${conflict.newName}\n\n",
                                "Existing item: ${conflict.oldName}\nYou changed it to: ${conflict.newName}\n\n"
                            ) +
                                I18n.s(
                                    "请选择如何继续。新建另一件商品时，原条码仍关联旧商品。",
                                    "Choose how to continue. A different new item will not take the original barcode."
                                ),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                confirmButton = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TextButton(
                            onClick = { vm.resolveConflictUseNew(conflict) },
                            enabled = ownsBarcodeConflict(s, conflict),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                I18n.s("改为新名称（旧条目同步改名）", "Use new name (rename the old item too)"),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        TextButton(
                            onClick = { vm.resolveConflictAsNewItem(conflict) },
                            enabled = ownsBarcodeConflict(s, conflict),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(I18n.s("新建另一件商品（不转移条码）", "Create different item (keep old barcode)"), color = MaterialTheme.colorScheme.primary)
                        }
                        TextButton(
                            onClick = { vm.resolveConflictKeepOld(conflict) },
                            enabled = ownsBarcodeConflict(s, conflict),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(I18n.s("沿用原名", "Keep the old name"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            )
        }

        // ---- 生产日期选择 ----
        if (showDatePicker) {
            val pickerState = rememberDatePickerState(
                initialSelectedDateMillis = localDateToPickerMillis(
                    s.productionDate ?: System.currentTimeMillis()
                )
            )
            DatePickerDialog(
                onDismissRequest = { showDatePicker = false },
                confirmButton = {
                    TextButton(onClick = {
                        pickerState.selectedDateMillis?.let { vm.setProductionDate(pickerMillisToLocalDate(it)) }
                        showDatePicker = false
                    }) { Text(I18n.s("确定", "OK")) }
                },
                dismissButton = {
                    TextButton(onClick = { showDatePicker = false }) { Text(I18n.s("取消", "Cancel")) }
                }
            ) {
                DatePicker(state = pickerState, modifier = Modifier.testTag("inbound.material-date-picker"))
            }
        }

        // ---- 分类新建/重命名弹窗 ----
        if (cmState.editing) {
            AlertDialog(
                onDismissRequest = { vm.closeCategoryEditor() },
                title = {
                    Text(
                        if (cmState.editingId == null) {
                            if (cmState.parentPath.isEmpty()) I18n.s("新建一级分类", "New level-1 category")
                            else I18n.s("在「${cmState.parentPath}」下新建", "New under ${cmState.parentPath}")
                        } else I18n.s("重命名分类", "Rename category"),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = cmState.inputName,
                            onValueChange = { vm.setCategoryInput(it) },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(I18n.s("分类名称", "Category name"), fontSize = 14.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            isError = cmState.error != null
                        )
                        val err = cmState.error
                        if (err != null) {
                            Text(err, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { vm.submitCategoryEdit() }) { Text(I18n.s("保存", "Save")) }
                },
                dismissButton = {
                    TextButton(onClick = { vm.closeCategoryEditor() }) { Text(I18n.s("取消", "Cancel")) }
                }
            )
        }

        if (s.expiryBatchConflict) {
            AlertDialog(
                onDismissRequest = { vm.inboundDismissExpiryBatchConflict() },
                title = { Text(I18n.s("不能合并保质期不同的批次", "Expiry details do not match")) },
                text = { Text(I18n.s(
                    "已有库存与本次入库的到期日或保质期设置不一致，或旧记录缺少保质期资料。本次未保存，已有库存未变。可返回修改；如需另建批次，请先记下本次内容，再退出并从库存页手动入库，填写不同规格，不要扫描原条码。",
                    "The expiry date or tracking setting differs, or the existing expiry details are incomplete. Nothing was saved or changed. Return to edit, or note these details and start a new manual stock entry with a different spec. Do not scan the original barcode."
                )) },
                confirmButton = {
                    TextButton(onClick = { vm.inboundDismissExpiryBatchConflict() }) {
                        Text(I18n.s("返回当前表单", "Back to this form"))
                    }
                }
            )
        }

        // ---- 同名同规格冲突 ----
        val dup = s.dupPayload
        if (dup != null && s.nameConflict == null && !s.expiryBatchConflict && !s.showScanner && !s.lookingUp) {
            val validDecision = canResolveDuplicate(s, dup.generation, dup.revision, dup)
            val stockAmount = "${inboundDuplicateQuantityLabel(dup.existingQty)} ${UnitNames.of(dup.stockUnit)}"
            val draftAmount = "${inboundDuplicateQuantityLabel(dup.submitted.qty)} ${UnitNames.of(dup.submitted.unit)}"
            AlertDialog(
                onDismissRequest = { vm.inboundDismissDup(dup) },
                title = { Text(I18n.s("已存在同规格商品", "An item with the same spec exists"), fontSize = 16.sp) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(I18n.s("当前库存：$stockAmount", "Current stock: $stockAmount"))
                        Text(I18n.s("本次填写：$draftAmount", "Your entry: $draftAmount"))
                        if (!dup.canAppend) Text(I18n.s(
                            "单位不同，未入库。不会自动换算；请返回修改单位并重新核对数量，或另建规格。",
                            "The units differ. Nothing was added. No automatic conversion is made. Return to edit the unit and check the quantity again, or create a separate spec."
                        ))
                    }
                },
                confirmButton = {
                    Column(Modifier.fillMaxWidth()) {
                        TextButton(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("inbound.duplicate.append"),
                            enabled = validDecision && dup.canAppend,
                            onClick = { vm.inboundResolveDuplicate(dup, InboundDuplicateChoice.APPEND, onSaved) }
                        ) { Text(I18n.s("追加数量", "Add quantity")) }
                        TextButton(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("inbound.duplicate.separate"),
                            enabled = validDecision,
                            onClick = { vm.inboundResolveDuplicate(dup, InboundDuplicateChoice.SEPARATE, onSaved) }
                        ) { Text(I18n.s("另建规格", "Create separate spec")) }
                        TextButton(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("inbound.duplicate.edit"),
                            onClick = { vm.inboundDismissDup(dup) }
                        ) { Text(I18n.s("返回修改", "Return to edit")) }
                    }
                }
            )
        }
    }
}

private fun inboundDuplicateQuantityLabel(qty: Double): String {
    if (qty < -Constants.QTY_MAX || qty > Constants.QTY_MAX) return qty.toString()
    val ordinary = fmtQty(qty)
    return if (ordinary.toDoubleOrNull() == qty) ordinary else qty.toString()
}

private fun fmtDate(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ms))
