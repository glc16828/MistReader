@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Source management is a list first. Selection is contextual, never a second navigation page. */
@Composable
fun Sources(l: Library) {
    // The predictive-back underlay has no pickers, modal dialogs, state observers or back handlers.
    if (LocalNavigationPreview.current) {
        SourcesPreview(l)
        return
    }
    val providers = l.providers
    val reasons = l.sourceReasons
    val failed = l.failedSourceIds
    val health = l.sourceInfo
    val allIds = remember(providers) { providers.map { it.id }.toSet() }
    val compatibleIds = remember(providers, reasons) {
        providers.filter { reasons.containsKey(it.id) && reasons[it.id] == null }.map { it.id }.toSet()
    }
    val pendingIds = remember(health, allIds) {
        health.filterValues { it.status == "待检查" }.keys.intersect(allIds)
    }
    val enabledCount = remember(providers) { providers.count { it.active } }
    var filter by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableIntStateOf(0) }
    var order by rememberSaveable { mutableIntStateOf(0) }
    var keyword by rememberSaveable { mutableStateOf("") }
    var manualSelection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var excludedFailures by remember { mutableStateOf<Set<String>>(emptySet()) }
    var autoSelectFailures by rememberSaveable { mutableStateOf(true) }
    var detailId by remember { mutableStateOf<String?>(null) }
    var deleteConfirm by remember { mutableStateOf<Set<String>?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showTools by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var exportIds by remember { mutableStateOf<Set<String>?>(null) }

    val selected = remember(manualSelection, excludedFailures, autoSelectFailures, failed, allIds) {
        (manualSelection + if (autoSelectFailures) failed - excludedFailures else emptySet()).intersect(allIds)
    }
    val selecting = selected.isNotEmpty()
    val view = remember(providers, compatibleIds, failed, pendingIds, filter, category, order, health) {
        (when (category) {
            1 -> providers.filter { it.active }
            2 -> providers.filter { it.id in failed }
            3 -> providers.filter { it.id in pendingIds }
            4 -> providers.filter { it.id in compatibleIds }
            else -> providers
        }).filter {
            "${it.name} ${it.host} ${it["bookSourceGroup"]}".contains(filter.trim(), true)
        }.let { list ->
            when (order) {
                1 -> list.sortedBy { natural(it.name) }
                2 -> list.sortedBy { it["bookSourceGroup"] + "-" + natural(it.name) }
                3 -> list.sortedBy { health[it.id]?.ms?.takeIf { ms -> ms > 0 } ?: Long.MAX_VALUE }
                else -> list
            }
        }
    }
    val visibleIds = remember(view) { view.map { it.id }.toSet() }
    val visibleCompatible = remember(visibleIds, compatibleIds) { visibleIds.intersect(compatibleIds) }
    val mutableSources = !l.importing && l.ready

    fun clearSelection() {
        manualSelection = emptySet()
        excludedFailures = emptySet()
        autoSelectFailures = false
    }
    fun autoFailures() {
        excludedFailures = emptySet()
        autoSelectFailures = true
    }
    fun addSelection(ids: Set<String>) {
        manualSelection = manualSelection + ids
        excludedFailures = excludedFailures - ids
    }
    // Explicit menu choices select exactly their advertised scope. Hidden auto-selected
    // failures must not unexpectedly be included when the user selects a filtered list.
    fun selectOnly(ids: Set<String>) {
        manualSelection = ids
        autoSelectFailures = false
        excludedFailures = emptySet()
    }
    fun selectFailures() {
        manualSelection = emptySet()
        autoFailures()
    }
    fun toggleSelection(id: String) {
        if (id in selected) {
            manualSelection = manualSelection - id
            excludedFailures = excludedFailures + id
        } else addSelection(setOf(id))
    }
    fun detect(items: List<Provider>) {
        if (items.isNotEmpty() && !l.testingSources) {
            autoFailures()
            l.testSources(items, keyword)
        }
    }
    fun exitPage() {
        when {
            showMenu -> showMenu = false
            selecting -> clearSelection()
            else -> l.back()
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            autoFailures()
            l.prepareSourceImport(it)
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let {
            val ids = exportIds
            l.exportSources(it, if (ids == null) l.providers else l.providers.filter { p -> p.id in ids })
        }
        exportIds = null
    }
    BackHandler(enabled = selecting && l.screen == Screen.Sources && !showImport && !showTools &&
        detailId == null && deleteConfirm == null && l.previewSources.isEmpty()) { clearSelection() }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Bubble(if (selecting) Icons.Rounded.Close else Icons.Rounded.ArrowBack,
                if (selecting) "退出选择" else "返回", ::exitPage)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(if (selecting) "已选 ${selected.size} 个图源" else "图源",
                    fontSize = if (selecting) 22.sp else 30.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (selecting) {
                    Text("轻触继续选择", color = mute, fontSize = 11.sp)
                } else {
                    Text(if (providers.isEmpty()) "添加自己的漫画来源" else "${providers.size} 个来源 · ${enabledCount} 个已启用",
                        color = mute, fontSize = 11.sp)
                }
            }
            if (!selecting) Bubble(Icons.Rounded.Add, "导入图源") { showImport = true }
            Box {
                Bubble(Icons.Rounded.MoreVert, "图源管理菜单") { showMenu = true }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(text = { Text("选择当前列表") },
                        leadingIcon = { Icon(Icons.Rounded.Checklist, null) },
                        enabled = visibleIds.isNotEmpty(), onClick = { selectOnly(visibleIds); showMenu = false })
                    DropdownMenuItem(text = { Text("选择全部图源") },
                        leadingIcon = { Icon(Icons.Rounded.SelectAll, null) },
                        enabled = allIds.isNotEmpty(), onClick = { selectOnly(allIds); showMenu = false })
                    DropdownMenuItem(text = { Text("选择失败图源") },
                        leadingIcon = { Icon(Icons.Rounded.ErrorOutline, null) },
                        enabled = failed.isNotEmpty(), onClick = { selectFailures(); showMenu = false })
                    if (selecting) DropdownMenuItem(text = { Text("取消选择") },
                        onClick = { clearSelection(); showMenu = false })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("启用当前列表") }, enabled = mutableSources && visibleCompatible.isNotEmpty(),
                        onClick = { l.setSourceEnabled(visibleCompatible, true); showMenu = false })
                    DropdownMenuItem(text = { Text("停用当前列表") }, enabled = mutableSources && visibleIds.isNotEmpty(),
                        onClick = { l.setSourceEnabled(visibleIds, false); showMenu = false })
                    DropdownMenuItem(text = { Text(if (l.testingSources) "停止检测" else "检测当前列表") },
                        leadingIcon = { Icon(Icons.Rounded.FactCheck, null) },
                        enabled = l.testingSources || visibleIds.isNotEmpty(), onClick = {
                            if (l.testingSources) l.cancelSourceTests() else detect(view)
                            showMenu = false
                        })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("更多管理选项") },
                        leadingIcon = { Icon(Icons.Rounded.Tune, null) },
                        onClick = { showMenu = false; showTools = true })
                    DropdownMenuItem(text = { Text("去搜索漫画") },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        onClick = { showMenu = false; clearSelection(); l.go(Screen.Search) })
                }
            }
        }

        if (providers.isNotEmpty()) {
            Column(Modifier.padding(horizontal = 17.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SourceSearchField(filter) { filter = it }
                SourceFilterChips(listOf(
                    "全部 ${providers.size}", "启用 $enabledCount", "失败 ${failed.size}",
                    "待检查 ${pendingIds.size}", "兼容 ${compatibleIds.size}"
                ), category) { category = it }
                Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (category == 3) "网络故障或暂无搜索结果，可重新检测" else
                        if (selecting) "${selected.count { it in failed }} 个检测失败 · 已选 ${selected.count { it in visibleIds }} 个在当前列表"
                        else "共 ${view.size} 个 · 长按任一图源开始选择",
                        color = mute, fontSize = 11.sp, modifier = Modifier.weight(1f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!selecting && failed.isNotEmpty()) TextButton(
                        onClick = { selectFailures(); category = 2 },
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) { Text("清理失败", fontSize = 12.sp) }
                }
            }
        }
        if (l.importing || l.sourcesSaving || l.testingSources) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
                if (l.testingSources) {
                    LinearProgressIndicator(
                        progress = { (l.sourceTestDone.toFloat() / l.sourceTestTotal.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("检测 ${l.sourceTestDone} / ${l.sourceTestTotal}", color = mute,
                            fontSize = 11.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = l::cancelSourceTests,
                            contentPadding = PaddingValues(horizontal = 6.dp)) { Text("停止检测", fontSize = 12.sp) }
                    }
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(if (l.importing) "读取图源…" else "后台保存修改…", fontSize = 11.sp, color = mute,
                        modifier = Modifier.padding(top = 3.dp))
                }
            }
        }

        if (providers.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Glass(Modifier.fillMaxWidth(), radius = 26.dp, panel = true) {
                    Column(Modifier.padding(22.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Rounded.Layers, null, tint = accent, modifier = Modifier.size(40.dp))
                        Text("还没有图源", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        Text("从链接或 JSON 文件导入，兼容来源将自动启用并检测。",
                            color = mute, fontSize = 13.sp)
                        Button(onClick = { showImport = true }, enabled = mutableSources && !l.sourcesSaving) {
                            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(5.dp))
                            Text("导入图源")
                        }
                    }
                }
            }
        } else if (view.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("没有符合条件的图源", color = mute)
                    TextButton(onClick = { category = 0; filter = "" }) { Text("清除筛选") }
                }
            }
        } else {
            Glass(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                radius = 23.dp, panel = true) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 3.dp)) {
                    itemsIndexed(view, key = { _, p -> p.id }) { index, p ->
                        SourceListRow(
                            p, reasons[p.id], health[p.id], p.id in compatibleIds, p.id in failed,
                            selecting, p.id in selected, mutableSources,
                            onTap = { if (selecting) toggleSelection(p.id) else detailId = p.id },
                            onLongPress = { toggleSelection(p.id) },
                            onToggle = { l.setSourceEnabled(setOf(p.id), it) }
                        )
                        if (index < view.lastIndex) HorizontalDivider(
                            Modifier.padding(start = if (selecting) 50.dp else 14.dp, end = 14.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                    }
                }
            }
        }
        if (selecting) {
            Glass(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                radius = 22.dp, lifted = true) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(modifier = Modifier.weight(1f),
                        onClick = { l.setSourceEnabled(selected, true) },
                        enabled = mutableSources && selected.any { it in compatibleIds }) {
                        Text("启用所选", maxLines = 1)
                    }
                    TextButton(modifier = Modifier.weight(1f),
                        onClick = { l.setSourceEnabled(selected, false) }, enabled = mutableSources) {
                        Text("停用所选", maxLines = 1)
                    }
                    Button(onClick = { deleteConfirm = selected }, modifier = Modifier.weight(1f),
                        enabled = mutableSources, contentPadding = PaddingValues(horizontal = 5.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                        Text("删除所选", maxLines = 1)
                    }
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }
    }

    if (showImport) Panel("导入图源", { showImport = false }) {
        Hint("支持分享链接或本地 JSON 文件；兼容图源默认启用，保存后自动检测。")
        Field(l.sourceText, "粘贴图源链接") { l.sourceText = it }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                autoFailures(); showImport = false; l.prepareSourceImport()
            }, modifier = Modifier.weight(1f),
                enabled = mutableSources && !l.sourcesSaving && l.sourceText.isNotBlank()) {
                Text("链接导入")
            }
            OutlinedButton(onClick = {
                showImport = false; pick.launch(arrayOf("*/*"))
            }, modifier = Modifier.weight(1f), enabled = mutableSources && !l.sourcesSaving) {
                Text("文件导入")
            }
        }
        if (l.importSummary.isNotBlank()) Hint(l.importSummary)
    }

    if (showTools) Panel("更多管理选项", { showTools = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Small("排序")
            Filters(listOf("导入顺序", "名称", "分组", "测速"), order) { order = it }
            Field(keyword, "检测关键词（留空自动尝试）") { keyword = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { detect(providers); showTools = false },
                    modifier = Modifier.weight(1f), enabled = !l.testingSources && providers.isNotEmpty()) {
                    Text("检测全部")
                }
                OutlinedButton(onClick = {
                    detect(providers.filter { it.id in selected }); showTools = false
                }, modifier = Modifier.weight(1f), enabled = !l.testingSources && selecting) {
                    Text("检测所选")
                }
            }
            TextButton(onClick = { l.enableHealthySources(); showTools = false },
                enabled = mutableSources && health.values.any { it.status == "正常" }) { Text("启用检测正常的图源") }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    exportIds = null; showTools = false; export.launch("雾漫画源.json")
                }, modifier = Modifier.weight(1f), enabled = providers.isNotEmpty()) { Text("导出全部") }
                OutlinedButton(onClick = {
                    exportIds = selected; showTools = false; export.launch("雾漫所选图源.json")
                }, modifier = Modifier.weight(1f), enabled = selecting) { Text("导出所选") }
            }
            TextButton(onClick = { showTools = false; deleteConfirm = allIds },
                enabled = mutableSources && allIds.isNotEmpty()) {
                Text("清空图源", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (deleteConfirm != null) {
        val removing = deleteConfirm.orEmpty().intersect(allIds)
        AlertDialog(onDismissRequest = { deleteConfirm = null },
            title = { Text("删除 ${removing.size} 个图源？") },
            text = { Text("仅移除所选图源规则。已缓存或下载的漫画章节和阅读记录将保留。") },
            confirmButton = {
                TextButton(onClick = {
                    l.deleteSources(removing)
                    manualSelection = manualSelection - removing
                    excludedFailures = excludedFailures + removing
                    deleteConfirm = null
                    detailId = null
                }, enabled = removing.isNotEmpty() && mutableSources) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteConfirm = null }) { Text("取消") } }
        )
    }
    if (l.previewSources.isNotEmpty()) Panel("导入图源预览", l::cancelSourceImport) {
        Hint(l.importSummary)
        Hint("兼容规则默认启用，保存成功后自动检测。失败图源会自动选中，删除前仍需确认。暂时网络故障或无结果不算失败。")
        Button(onClick = { autoFailures(); l.confirmSourceImport() },
            enabled = !l.importing && !l.sourcesSaving, modifier = Modifier.fillMaxWidth()) { Text("保存并检测") }
        Link("取消") { l.cancelSourceImport() }
    }
    providers.find { it.id == detailId }?.let { p ->
        SourceDetail(l, p, keyword, { keyword = it }, { detailId = null },
            onTest = {
                autoFailures()
                l.testSources(listOf(p), keyword)
            }, onDelete = { detailId = null; deleteConfirm = setOf(p.id) })
    }
}

@Composable
private fun SourceSearchField(value: String, changed: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value, changed, modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("搜索图源、分组或网址", fontSize = 13.sp) },
        leadingIcon = { Icon(Icons.Rounded.Search, null, tint = mute) },
        trailingIcon = if (value.isNotEmpty()) ({ Tool(Icons.Rounded.Close, "清除筛选") { changed("") } }) else null,
        singleLine = true, shape = RoundedCornerShape(19.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(.52f),
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(.42f),
            focusedBorderColor = accent.copy(.38f), unfocusedBorderColor = Color.Transparent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
}

@Composable
private fun SourceFilterChips(labels: List<String>, category: Int, changed: (Int) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        itemsIndexed(labels) { i, label ->
            FilterChip(selected = category == i, onClick = { changed(i) },
                label = { Text(label, fontSize = 12.sp, maxLines = 1) },
                shape = RoundedCornerShape(13.dp))
        }
    }
}

@Composable
private fun SourceListRow(
    p: Provider, reason: String?, health: SourceHealth?, compatible: Boolean, failed: Boolean,
    selecting: Boolean, checked: Boolean, mutableSources: Boolean,
    onTap: () -> Unit, onLongPress: () -> Unit, onToggle: (Boolean) -> Unit,
    interactive: Boolean = true
) {
    val status = reason?.let { "不兼容 · $it" } ?: health?.let { "${it.status} · ${it.detail}" }
    val caption = status ?: listOf(p.host, p["bookSourceGroup"]).filter { it.isNotBlank() }.joinToString(" · ")
    val captionColor = when {
        failed -> MaterialTheme.colorScheme.error
        health?.status == "正常" -> accent
        health?.status == "待检查" -> MaterialTheme.colorScheme.tertiary
        else -> mute
    }
    Row(
        Modifier.fillMaxWidth()
            .background(if (checked) accent.copy(.10f) else Color.Transparent)
            .testTag("source-row:${p.id}")
            .combinedClickable(enabled = interactive, role = Role.Button,
                onClickLabel = if (selecting) "切换选择" else "管理图源",
                onLongClickLabel = "选择图源", onClick = onTap, onLongClick = onLongPress)
            .semantics { if (selecting) selected = checked }
            .heightIn(min = 62.dp).padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (selecting) Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.size(25.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(p.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (caption.isNotBlank()) Text(caption, color = captionColor, fontSize = 11.sp,
                maxLines = 2, lineHeight = 15.sp, overflow = TextOverflow.Ellipsis)
        }
        if (!selecting) {
            LiquidSwitch(p.active, onToggle, enabled = compatible && mutableSources, interactive = interactive)
        }
    }
}

@Composable
private fun SourceDetail(l: Library, p: Provider, keyword: String, changeKeyword: (String) -> Unit,
                         close: () -> Unit, onTest: () -> Unit, onDelete: () -> Unit) {
    var edit by remember(p.id) { mutableStateOf(false) }
    var group by remember(p.id) { mutableStateOf(p["bookSourceGroup"]) }
    var ruleKey by remember(p.id) { mutableIntStateOf(0) }
    val keys = listOf("ruleSearchList","ruleSearchName","ruleSearchNoteUrl","ruleChapterList","ruleContentUrl","ruleBookContent")
    var drafts by remember(p.id) { mutableStateOf(keys.associateWith { p[it] }) }
    val warnings by produceState<List<String>>(emptyList(), p.rules) {
        value = withContext(Dispatchers.IO) { runCatching { p.compatibilityWarnings }.getOrDefault(emptyList()) }
    }
    val compatible = l.sourceReasons.containsKey(p.id) && l.sourceReasons[p.id] == null
    Panel(p.name, close) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Hint(listOf(p.host,p["bookSourceGroup"]).filter { it.isNotBlank() }.joinToString(" · "))
            Hint(l.sourceReasons[p.id] ?: if (compatible) "声明式兼容" else "规则尚未检测")
            if (warnings.isNotEmpty()) Hint(warnings.joinToString("；", prefix = "部分规则被忽略："))
            l.sourceInfo[p.id]?.let { Hint("${it.status} · ${it.detail} · ${it.ms}ms") }
            Field(keyword,"检测关键词（留空自动尝试）",edit = changeKeyword)
            TextButton(onClick = onTest, enabled = !l.testingSources && compatible) {
                Text("检测搜索、目录和图片")
            }
            Link(if(edit) "取消编辑" else "编辑分组和解析规则") { edit = !edit }
            if (edit) {
                Field(group, "图源分组") { group = it }
                Filters(listOf("搜索列表","标题","链接","章节","章节链接","图片"),ruleKey) { ruleKey = it }
                val key = keys[ruleKey]
                OutlinedTextField(drafts[key].orEmpty(), { drafts = drafts + (key to it) },
                    modifier = Modifier.fillMaxWidth(), label = { Text(key) }, minLines = 3, maxLines = 6, shape = rounded)
                Button(onClick = {
                    val updated = p.copy(rules = p.rules + drafts + ("bookSourceGroup" to group))
                    l.persistSources(l.providers.map { if (it.id == p.id) updated else it })
                    edit = false; close()
                }, enabled = !l.importing, modifier = Modifier.fillMaxWidth()) { Text("保存规则") }
            }
            TextButton(onClick = onDelete, enabled = !l.importing) {
                Text("删除此图源", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** Read-only underlay for predictive back. No activity result registration, modal or source operations. */
@Composable
private fun SourcesPreview(l: Library) {
    val providers = l.providers
    val failed = l.failedSourceIds
    Column(Modifier.fillMaxSize().padding(horizontal = 17.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("图源", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text("${providers.size} 个来源 · ${providers.count { it.active }} 个已启用", color = mute, fontSize = 12.sp)
        if (providers.isNotEmpty()) Glass(Modifier.weight(1f).fillMaxWidth(), radius = 23.dp, panel = true) {
            LazyColumn(Modifier.fillMaxSize()) {
                items(providers, key = { it.id }) { p ->
                    SourceListRow(p,l.sourceReasons[p.id],l.sourceInfo[p.id],
                        l.sourceReasons.containsKey(p.id) && l.sourceReasons[p.id] == null,
                        p.id in failed,false,false,false,{}, {}, {},interactive = false)
                }
            }
        } else Text("还没有图源", color = mute)
    }
}
