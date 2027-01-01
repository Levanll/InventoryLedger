package cn.levanll.inventory.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.CategoryNames
import cn.levanll.inventory.data.dao.CategoryPick

/**
 * 分类管理页。
 *
 * 系统预置分类与用户自建分类能力完全平等：都能改名、删除、在下面新建子类。
 * 唯一约束是三级上限，避免分类树无限膨胀。
 */
@Composable
fun CategoryManageScreen(vm: MainViewModel, onClose: () -> Unit) {
    val st by vm.catManage.collectAsState()
    var pendingDelete by remember { mutableStateOf<CategoryPick?>(null) }

    LaunchedEffect(Unit) { vm.loadCategoryManage() }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val title = I18n.s("分类管理", "Category management")
        val rootLabel = I18n.s("＋ 一级", "+ Level 1")
        val titleStyle = LocalTextStyle.current.copy(fontSize = 17.sp, fontWeight = FontWeight.Medium)
        val rootStyle = LocalTextStyle.current.copy(fontSize = 13.sp)
        val target = 48.dp
        val gap = 4.dp
        val inlineRoot = with(density) {
            // Actual text metrics respect Android's nonlinear font scaling.
            val available = if (maxWidth.value.isFinite())
                (maxWidth.roundToPx() - 8.dp.roundToPx() - 10.dp.roundToPx()).coerceAtLeast(0)
            else 0
            categoryManageHeaderInline(
                available,
                measurer.measure(AnnotatedString(title), titleStyle, softWrap = false, maxLines = 1).size.width,
                measurer.measure(AnnotatedString(rootLabel), rootStyle, softWrap = false, maxLines = 1).size.width,
                target.roundToPx(), gap.roundToPx(), 8.dp.roundToPx()
            )
        }
        val openRoot: () -> Unit = { vm.openCreateCategory(null, "") }
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .padding(start = 8.dp, end = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(target)
                        .testTag("category-manage.back")
                ) {
                    Icon(Icons.Default.ArrowBack, contentDescription = I18n.s("返回", "Back"))
                }
                Text(
                    title,
                    style = titleStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag("category-manage.title"),
                    onTextLayout = {}
                )
                if (inlineRoot) CategoryRootAction(rootLabel, rootStyle, openRoot)
            }
            // When the title row cannot fit the root action, move it into
            // the scrolling list; the help also uses that list's space.
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("category-manage.list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!inlineRoot) item(key = "category-manage.root-action") {
                    CategoryRootAction(rootLabel, rootStyle, openRoot, Modifier.fillMaxWidth())
                }
                item(key = "category-manage.hint") {
                    Text(
                        I18n.s("点分类可重命名；＋ 新建子分类；垃圾桶图标打开删除确认",
                            "Tap a category to rename; + adds a child; the bin opens delete confirmation"),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }
                items(st.cats, key = { "${it.id}_${it.name}" }) { c ->
                    CatRow(
                        c = c,
                        onRename = { vm.openRenameCategory(c.id, c.name) },
                        onCreateChild = { vm.openCreateCategory(c.id, c.pathName) },
                        onDelete = { pendingDelete = c }
                    )
                }
            }
        }
    }

    // 新建/重命名弹窗
    if (st.editing) {
        AlertDialog(
            onDismissRequest = { vm.closeCategoryEditor() },
            title = {
                Text(
                    when {
                        st.editingId != null -> I18n.s("重命名分类", "Rename category")
                        st.parentPath.isEmpty() -> I18n.s("新建一级分类", "New level-1 category")
                        else -> {
                            val path = CategoryNames.ofPath(st.parentPath)
                            I18n.s("在「$path」下新建", "New under $path")
                        }
                    },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = st.inputName,
                        onValueChange = { vm.setCategoryInput(it) },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(I18n.s("分类名称", "Category name"), fontSize = 14.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        isError = st.error != null
                    )
                    val err = st.error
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

    // 删除确认
    val del = pendingDelete
    if (del != null) {
        val targetPath = CategoryNames.ofPath(del.pathName)
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(I18n.s("删除「$targetPath」？", "Delete $targetPath?"), fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                Text(
                    I18n.s("如果该分类下还有商品或子分类，删除会被拒绝，需先迁移。", "Deletion is refused while items or children remain. Migrate first."),
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteCategory(del.id)
                    pendingDelete = null
                }) { Text(I18n.s("删除", "Delete"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(I18n.s("取消", "Cancel")) }
            }
        )
    }
}

@Composable
private fun CategoryRootAction(
    label: String,
    style: TextStyle,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
            .testTag("category-manage.add-root")
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, style = style, color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center, onTextLayout = {})
    }
}

@Composable
private fun CatRow(
    c: CategoryPick,
    onRename: () -> Unit,
    onCreateChild: () -> Unit,
    onDelete: () -> Unit
) {
    val name = CategoryNames.of(c.name)
    val path = CategoryNames.ofPath(c.pathName)
    val nameStyle = LocalTextStyle.current.copy(
        fontSize = if (c.depth == 1) 15.sp else 14.sp,
        fontWeight = if (c.depth == 1) FontWeight.Medium else FontWeight.Normal
    )
    val nameColor = when (c.depth) {
        1 -> MaterialTheme.colorScheme.onSurface
        2 -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val renameLabel = I18n.s("重命名「$path」", "Rename $path")
    val addLabel = I18n.s("在「$path」下添加子分类", "Add subcategory under $path")
    val deleteLabel = I18n.s("删除「$path」", "Delete $path")
    val target = 48.dp
    val gap = 4.dp
    val namePadding = 8.dp
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // The card itself is not clickable: rename, add and delete each own one
    // distinct button target, avoiding automatic hit-area expansion into a peer.
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().testTag("category-manage.card.${c.id}")
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 12.dp, end = 6.dp)
    ) {
        val requestedIndent = ((c.depth - 1).coerceIn(0, 2) * 18).dp
        val indent = if (maxWidth.value.isFinite())
            minOf(requestedIndent, (maxWidth - target).coerceAtLeast(0.dp))
        else 0.dp
        val layout = with(density) {
            val available = if (maxWidth.value.isFinite())
                (maxWidth.roundToPx() - indent.roundToPx()).coerceAtLeast(0)
            else 0
            categoryManageRowLayout(
                available,
                measurer.measure(AnnotatedString(name), nameStyle, softWrap = false, maxLines = 1).size.width,
                target.roundToPx(), gap.roundToPx(), namePadding.roundToPx(),
                if (c.depth < 3) 2 else 1
            )
        }
        val rename: @Composable (Modifier) -> Unit = { modifier ->
            Box(
                modifier = modifier.widthIn(min = target).heightIn(min = target)
                    .testTag("category-manage.rename.${c.id}")
                    .clickable(role = Role.Button, onClickLabel = renameLabel, onClick = onRename)
                    .padding(horizontal = namePadding, vertical = 6.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                // No single-line limit or ellipsis: the same name can wrap
                // without reducing the user's preferred font size.
                Text(name, style = nameStyle, color = nameColor,
                    modifier = Modifier.fillMaxWidth().testTag("category-manage.name.${c.id}"),
                    onTextLayout = {})
            }
        }
        val actions: @Composable () -> Unit = {
            // Existing third-level limit and callbacks are unchanged.
            if (c.depth < 3) {
                IconButton(
                    onClick = onCreateChild,
                    modifier = Modifier.size(target)
                        .testTag("category-manage.add-child.${c.id}")
                ) {
                    Icon(Icons.Default.Add, contentDescription = addLabel,
                        tint = MaterialTheme.colorScheme.primary)
                }
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(target)
                    .testTag("category-manage.delete.${c.id}")
            ) {
                Icon(Icons.Default.Delete, contentDescription = deleteLabel,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (layout == CategoryManageRowLayout.INLINE) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = indent),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                rename(Modifier.weight(1f))
                actions()
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = indent, top = 4.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(gap)
            ) {
                rename(Modifier.fillMaxWidth())
                if (layout == CategoryManageRowLayout.ACTIONS_WRAPPED) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(gap, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) { actions() }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(gap)
                    ) { actions() }
                }
            }
        }
    }
}
