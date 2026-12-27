@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable
fun Detail(l: Library) {
    val b = l.current
    val has = l.shelf.any { it.id == b.id }
    val r = l.history.find { it.book.id == b.id }
    val chapters = l.chapters
    var reverse by rememberSaveable(b.id) { mutableStateOf(false) }
    var term by rememberSaveable(b.id) { mutableStateOf("") }
    var chapterFilter by rememberSaveable(b.id) { mutableIntStateOf(0) }
    var chapterMenu by remember(b.id) { mutableStateOf<Int?>(null) }
    val read = l.bookMeta[b.id]?.read.orEmpty()
    val downloads = l.saved.filter { it.book.id == b.id }.map { chapterKey(it.chapter) }.toSet()
    val indices =
        remember(chapters, term, reverse, chapterFilter, read, downloads) {
            chapters.indices.filter { index ->
                val chapter = chapters[index]
                val key = chapterKey(chapter)
                chapter.name.contains(term, true) && when (chapterFilter) {
                    1 -> key !in read
                    2 -> key in read
                    3 -> key in downloads
                    else -> true
                }
            }.let { if (reverse) it.asReversed() else it }
        }
    val state = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    Column {
        Row(
            inset.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Bubble(Icons.Rounded.ArrowBack, "返回") { l.back() }
            Spacer(Modifier.weight(1f))
            Bubble(Icons.Rounded.Bookmarks, "书签") { l.sheet = "marks" }
            Bubble(
                if (has) Icons.Rounded.Check else Icons.Rounded.Add,
                if (has) "移出书架" else "加入书架",
            ) {
                if (has && b.local) l.sheet = "local" else l.favorite()
            }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(103.dp),
            state = state,
            contentPadding = PaddingValues(18.dp, 4.dp, 18.dp, 38.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Cover(l, b, Modifier.size(144.dp, 193.dp).shadow(9.dp, rounded).clip(rounded),LocalCoverRoute.current?.detailKey(b))
                    Spacer(Modifier.height(18.dp))
                    Heading(b.title)
                    Small(
                        listOfNotNull(
                                b.author.takeIf { it.isNotBlank() },
                                b.source,
                                b.pages?.let { "${it.size} 页" },
                            )
                            .joinToString(" · ")
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 13.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { l.resumeFrom() },
                            enabled = chapters.isNotEmpty(),
                            modifier = Modifier.weight(1f).height(49.dp),
                        ) {
                            Line(
                                if (r != null && chapters.any { it.url == r.chapter.url })
                                    "继续阅读 · 第 ${r.page+1} 页"
                                else "开始阅读",
                                true,
                            )
                        }
                        if (b.sid.isNotEmpty())
                            Bubble(Icons.Rounded.Download, "下载章节") {
                                if (l.offlineOnly) l.go(Screen.Downloads) else l.sheet = "download"
                            }
                    }
                    if (b.sid.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Small(b.source.ifBlank { "在线图源" })
                        Spacer(Modifier.weight(1f))
                        Link("换源") { if (!l.busy) { l.sheet = "alternatives"; l.findAlternatives(b) } }
                    }
                    if (l.progress.isNotEmpty()) Link(l.progress) { l.go(Screen.Downloads) }
                    if (l.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (l.error.isNotBlank()) {
                        Hint(l.error)
                        Link("重试") { l.open(b) }
                    }
                    if (b.intro.isNotBlank()) Hint(b.intro)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Heading("目录 · ${chapters.size}", Modifier.weight(1f))
                        if (chapters.size > 1) {
                            if (r != null)
                                Link("定位") {
                                    term = ""
                                    chapterFilter = 0
                                    scope.launch {
                                        delay(65)
                                        val i = chapters.indexOfFirst { it.url == r.chapter.url }
                                        if (i >= 0)
                                            state.scrollToItem(
                                                if (reverse) chapters.size - i else i + 1
                                            )
                                    }
                                }
                            Link(if (reverse) "正序" else "倒序") { reverse = !reverse }
                        }
                    }
                    if (chapters.size > 5) Field(term, "按章节名筛选") { term = it }
                    if (chapters.size > 1) {
                        Filters(listOf("全部", "未读", "已读", "已下载"), chapterFilter) { chapterFilter = it }
                        Small("未读 ${chapters.count { chapterKey(it) !in read }} 话 · 长按章节更多操作")
                        Row {
                            Link("全部标已读") { chapterMenu = -1 }
                            Link("全部标未读") { chapterMenu = -2 }
                        }
                    }
                }
            }
            items(indices) { i ->
                val c = chapters[i]
                val current = c.url == r?.chapter?.url
                val saved = chapterKey(c) in downloads
                val finished = chapterKey(c) in read
                Row(
                    Modifier.clip(RoundedCornerShape(15.dp))
                        .background(if (current) accent.copy(.12f) else card)
                        .combinedClickable(
                            onClick = {
                                val page = if (current) r?.page ?: 0 else 0
                                l.read(i, page, if (current) readerScrollFor(l, c, page) else 0)
                            },
                            onLongClick = { chapterMenu = i },
                        )
                        .padding(12.dp, 15.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        c.name,
                        Modifier.weight(1f),
                        color = if (current) accent else LocalContentColor.current.copy(alpha = if (finished) .58f else 1f),
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (saved)
                        Icon(Icons.Rounded.OfflinePin, "已下载", Modifier.size(16.dp), tint = accent)
                    else if (finished)
                        Icon(Icons.Rounded.Check, "已读", Modifier.size(15.dp), tint = LocalContentColor.current.copy(.55f))
                }
            }
        }
    }
    chapterMenu?.let { selected ->
        val c = chapters.getOrNull(selected)
        val all = selected < 0
        val markRead = if (all) selected == -1 else c?.let { chapterKey(it) !in read } == true
        AlertDialog(
            onDismissRequest = { chapterMenu = null },
            title = { Text(if (all) "目录阅读状态" else c?.name.orEmpty()) },
            text = {
                Column {
                    Text(if (all) "将全部 ${chapters.size} 话标记为${if (markRead) "已读" else "未读"}？"
                        else "更新此话阅读状态")
                    if (!all && c != null && chapterKey(c) !in downloads && b.sid.isNotBlank())
                        Link("下载此话") { l.download(listOf(selected)); chapterMenu = null }
                }
            },
            confirmButton = {
                Link(if (markRead) "标记已读" else "标记未读") {
                    l.markChapters(b, if (all) chapters else listOfNotNull(c), markRead)
                    chapterMenu = null
                }
            },
            dismissButton = { Link("取消") { chapterMenu = null } }
        )
    }
}

@Composable
fun ReaderOptions(l: Library, perBook: Boolean = false) {
    val state = readerState(l)
    val p = state.profile
    if (perBook) {
        Option("此作品独立设置", state.independent, "阅读方式、亮度及手势独立保存") {
            enableIndependentReaderProfile(l, it)
        }
    }
    Small("阅读预设")
    Filters(listOf("漫画", "条漫", "横屏双页"), -1) { i ->
        changeReaderProfile(l) { p ->
            when (i) {
                0 -> p.copy(mode = 2, fit = 0, crop = true, wide = 0)
                1 -> p.copy(mode = 0, fit = 1, crop = false, gap = false, wide = 0)
                else -> p.copy(mode = 4, fit = 0, coverSingle = true, crop = false, wide = 0)
            }
        }
    }
    Small("阅读方式")
    Filters(listOf("条漫", "向左翻", "向右翻", "自动双页·左", "自动双页·右", "双页·左", "双页·右", "纵向分页"), p.mode) {
        changeReaderProfile(l) { old -> old.copy(mode = it) }
    }
    if (p.mode in 3..6) Option("封面独立显示", p.coverSingle, "双页阅读时首张封面占一屏") {
        changeReaderProfile(l) { old -> old.copy(coverSingle = it) }
    }
    if (p.mode != 0) {
        Small("页面缩放")
        Filters(listOf("适应屏幕", "适应宽度", "适应高度", "填充屏幕"), p.fit) {
            changeReaderProfile(l) { old -> old.copy(fit = it) }
        }
        Small("横向宽图")
        Filters(listOf("原样显示", "自动旋转", "分左右半页"), p.wide) {
            changeReaderProfile(l) { old -> old.copy(wide = it) }
        }
    }
    Option("智能裁白边", p.crop, "仅裁切连续纯色边缘，保留画面内容") {
        changeReaderProfile(l) { old -> old.copy(crop = it) }
    }
    Small("触控翻页")
    Filters(listOf("左右边缘", "上下边缘", "仅滑动"), p.tapZones) {
        changeReaderProfile(l) { old -> old.copy(tapZones = it) }
    }
    Option("双击缩放", p.doubleTap, "再次双击恢复原大小") {
        changeReaderProfile(l) { old -> old.copy(doubleTap = it) }
    }
    Small("屏幕方向")
    Filters(listOf("跟随系统", "固定竖屏", "固定横屏"), p.orientation) {
        changeReaderProfile(l) { old -> old.copy(orientation = it) }
    }
    Small("翻页动画")
    Filters(listOf("平滑滑动", "立即跳转"), p.animation) {
        changeReaderProfile(l) { old -> old.copy(animation = it) }
    }
    Small("阅读背景")
    Filters(listOf("纯黑", "纯白", "跟随画面", "暖灰"), p.background) {
        changeReaderProfile(l) { old -> old.copy(background = it) }
    }
    Small("画面滤镜")
    Filters(listOf("原色", "暖色护眼", "灰阶", "黑白增强"), p.filter) {
        changeReaderProfile(l) { old -> old.copy(filter = it) }
    }
    Small("阅读亮度")
    Filters(listOf("自动感光", "跟随系统", "手动"), p.light) {
        changeReaderProfile(l) { old -> old.copy(light = it) }
    }
    if (p.light == 2) {
        var manual by remember(p.manual) { mutableFloatStateOf(p.manual) }
        LiquidSlider(manual, { manual = it; l.manual = it }, valueRange = .025f..1f,
            onValueChangeFinished = { changeReaderProfile(l) { old -> old.copy(manual = manual) } })
    }
    if (p.light == 0) Small("根据环境光调整，无传感器时跟随系统")
    Option("音量键翻页", p.volume, "音量减前进，音量加后退") {
        changeReaderProfile(l) { old -> old.copy(volume = it) }
    }
    Option("隐藏工具栏时显示页码", p.showPage) {
        changeReaderProfile(l) { old -> old.copy(showPage = it) }
    }
    Option("条漫页间留白", p.gap) {
        changeReaderProfile(l) { old -> old.copy(gap = it) }
    }
    Option("翻到末页后衔接下一话", p.flip) {
        changeReaderProfile(l) { old -> old.copy(flip = it) }
    }
    Small("预加载画页")
    Filters(listOf("关闭", "1 页", "2 页", "3 页"), p.preload) {
        changeReaderProfile(l) { old -> old.copy(preload = it) }
    }
    Option("仅 Wi-Fi 预加载", p.wifiPreload, "移动数据下只加载当前阅读内容") {
        changeReaderProfile(l) { old -> old.copy(wifiPreload = it) }
    }
}

@Composable
fun ReaderDialogs(l: Library) {
    val dismiss = { l.sheet = "" }
    val b = l.current
    when (l.sheet) {
        "reader" ->
            Panel("阅读设置", dismiss) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (l.mode == 0) {
                        Small("自动滚动")
                        Filters(listOf("关闭", "慢速", "中速", "快速"), l.autoScroll) {
                            l.autoScroll = it
                            if (it > 0) dismiss()
                        }
                    }
                    ReaderOptions(l, true)
                    if (b.sid.isNotBlank() && !l.offlineOnly) Link("下载章节") { l.sheet = "download" }
                }
            }
        "seek" -> Panel("画页导航", dismiss) {
            var text by remember { mutableStateOf((l.pos + 1).toString()) }
            fun jump(i: Int) {
                if (i !in l.pages.indices) { l.notify("请输入有效页码"); return }
                l.pos = i
                l.scrollOffset = 0
                storeReaderScroll(l, l.chapters[l.part], i, 0)
                l.requestId++
                dismiss()
                l.saveHistory()
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    text, { text = it.filter { c -> c.isDigit() }.take(7) },
                    modifier = Modifier.weight(1f), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text("页码 1–${l.pages.size}") }
                )
                Link("跳转") { jump((text.toIntOrNull() ?: 0) - 1) }
            }
            Spacer(Modifier.height(9.dp))
            val thumbnails = rememberLazyGridState(l.pos.coerceIn(0, (l.pages.size - 1).coerceAtLeast(0)))
            LazyVerticalGrid(
                columns = GridCells.Adaptive(82.dp),
                state = thumbnails,
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(l.pages.size) { index ->
                    val current = index == l.pos
                    Column(
                        Modifier.clip(rounded)
                            .background(if (current) accent.copy(.17f) else card)
                            .clickable { jump(index) }.padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        AsyncImage(
                            remember(l.pages[index]) {
                                request(l, l.pages[index]).newBuilder().size(180, 270).build()
                            }, "第 ${index + 1} 页", imageLoader = l.host.images,
                            modifier = Modifier.fillMaxWidth().aspectRatio(.7f),
                            contentScale = ContentScale.Fit
                        )
                        Text("${index + 1}", color = if (current) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp, modifier = Modifier.padding(3.dp))
                    }
                }
            }
        }
        "alternatives" -> {
            DisposableEffect(Unit) { onDispose { l.cancelAlternatives() } }
            Panel("选择其他图源", dismiss) {
                var target by remember(b.id) { mutableStateOf<Book?>(null) }
                val chosen = target
                if (chosen != null) {
                    Hint("将《${b.title}》的进度迁移至来自 ${chosen.source} 的《${chosen.title}》。仅迁移名称唯一匹配的章节；原收藏、书签和已下载内容均保留。")
                    Row {
                        Link("返回候选列表") { if (!l.busy) target = null }
                        Button(onClick = { l.migrateTo(chosen) }, enabled = !l.busy) {
                            Text(if (l.busy) "迁移中…" else "确认换源")
                        }
                    }
                } else {
                    Hint("在已启用的其他图源中查找同名作品。请核对封面、标题与来源。")
                    if (l.findingAlternatives) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (l.alternatives.isEmpty()) {
                        Hint("未找到其他同名作品，可启用更多图源再试。")
                        Link("重试") { l.findAlternatives(b) }
                    }
                    LazyColumn(Modifier.heightIn(max = 390.dp)) {
                        items(l.alternatives) { alternative ->
                            Row(
                                Modifier.fillMaxWidth().clip(rounded).clickable { target = alternative }.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Cover(l, alternative, Modifier.size(47.dp,64.dp).clip(rounded))
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Line(alternative.title, true)
                                    Small(alternative.source)
                                    if (alternative.author.isNotBlank()) Small(alternative.author)
                                }
                            }
                        }
                    }
                }
            }
        }
        "marks" ->
            Panel("我的书签", dismiss) {
                val marks = l.marks.filter { it.book.id == b.id }
                if (marks.isEmpty()) Hint("点击阅读页右上角的书签，保存当前页。")
                LazyColumn {
                    items(marks) { s ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.weight(1f)
                                    .clickable {
                                        dismiss()
                                        l.resumeFrom(s)
                                    }
                                    .padding(vertical = 16.dp)
                            ) {
                                Line("${s.chapter.name} · 第 ${s.page+1} 页")
                            }
                            Tool(Icons.Rounded.DeleteOutline, "删除书签") {
                                l.marks = l.marks - s
                                l.keep("marks", l.marks)
                            }
                        }
                    }
                }
            }
        "download" ->
            Panel("离线阅读", dismiss) {
                val available =
                    l.chapters.indices.filter { i ->
                        val key = chapterKey(l.chapters[i])
                        l.saved.none { it.book.id == b.id && chapterKey(it.chapter) == key } &&
                            l.queue.none { it.book.id == b.id && chapterKey(it.chapter) == key }
                    }
                val current =
                    l.chapters.indexOfFirst { c ->
                        c.url == l.history.find { it.book.id == b.id }?.chapter?.url
                    }
                var chosen by remember {
                    mutableStateOf(
                        setOfNotNull(current.takeIf { it in available } ?: available.firstOrNull())
                    )
                }
                if (l.progress.isNotEmpty()) {
                    Small(l.progress)
                    Link("暂停队列") { l.pauseDownloads() }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Link("已下载") { l.go(Screen.Downloads) }
                    Link(if (chosen.size == available.size) "全不选" else "全选") {
                        chosen =
                            if (chosen.size == available.size) emptySet() else available.toSet()
                    }
                    Button(
                        onClick = {
                            l.download(chosen.sorted())
                            dismiss()
                        },
                        enabled = chosen.isNotEmpty(),
                    ) {
                        Text("下载 ${chosen.size} 话")
                    }
                }
                Small("仅下载有权保存的内容，请保持应用开启")
                LazyColumn {
                    items(l.chapters.size) { i ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(enabled = i in available) {
                                    chosen = if (i in chosen) chosen - i else chosen + i
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.weight(1f)) { Line(l.chapters[i].name) }
                            if (i in available) Checkbox(i in chosen, null)
                            else Small(if (l.queue.any { it.book.id == b.id && chapterKey(it.chapter) == chapterKey(l.chapters[i]) }) "已加入队列" else "已保存")
                        }
                    }
                }
            }
    }
}

@Composable
fun Reader(l: Library) {
    val profile = readerState(l).profile
    val background = when (profile.background) { 1 -> Color.White; 3 -> Color(0xff39322d); else -> Color.Black }
    Box(Modifier.fillMaxSize().background(background), contentAlignment = Alignment.Center) {
        if (l.busy) CircularProgressIndicator(color = if (profile.background == 1) Color.Black else Color.White)
        else if (l.error.isNotEmpty()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(l.error, color = if (profile.background == 1) Color.Black else Color.White)
                Link("重试") { l.read(l.part) }
                Link("返回目录") { l.back() }
            }
        } else if (l.pages.isNotEmpty()) {
            val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
            key(l.requestId, profile.mode, readerUsesDouble(profile.mode, landscape), profile.coverSingle) {
                Reading(l, landscape)
            }
        }
    }
}

@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
private fun Reading(l: Library, landscape: Boolean) {
    var tools by remember { mutableStateOf(true) }
    val images = l.pages
    val chapter = l.chapters[l.part]
    val bookId = l.current.id
    val readRequest = l.requestId
    val profile = readerState(l).profile
    val single = profile.mode != 0
    val rtl = readerRtl(profile.mode)
    val double = readerUsesDouble(profile.mode, landscape)
    val spreads = remember(images.size, double, profile.coverSingle) {
        readerSpreads(images.size, double, profile.coverSingle)
    }
    val start = remember { l.pos.coerceIn(images.indices) }
    val startOffset = remember { if (single) 0 else l.scrollOffset.coerceAtLeast(0) }
    val list = rememberLazyListState(start, startOffset)
    val spreadStart = remember { spreads.indexOfFirst { start in it }.coerceAtLeast(0) }
    val pager = rememberPagerState(spreadStart) { spreads.size }
    val scope = rememberCoroutineScope()
    var palette by remember { mutableStateOf(Color(0xff17171c)) }
    val backColor by animateColorAsState(
        targetValue = when (profile.background) {
            1 -> Color.White
            2 -> palette
            3 -> Color(0xff39322d)
            else -> Color.Black
        },
        animationSpec = if (l.reduce) snap() else tween(280),
        label = "阅读背景颜色"
    )
    val fadeText = if (backColor.luminance() > .5f) Color.Black else Color.White

    fun move(i: Int) {
        if (i !in images.indices) {
            if (profile.flip && i >= images.size && l.part < l.chapters.lastIndex) l.read(l.part + 1)
            else l.notify(if (i < 0) "已是第一页" else "已是最后一页")
            return
        }
        scope.launch {
            if (single) {
                val group = spreads.indexOfFirst { i in it }.coerceAtLeast(0)
                if (l.reduce || profile.animation == 1) pager.scrollToPage(group)
                else pager.animateScrollToPage(group)
                l.pos = i
                l.scrollOffset = 0
                storeReaderScrollFor(l, bookId, chapter, i, 0)
                l.saveHistory()
            } else {
                list.scrollToItem(i)
            }
        }
    }
    fun step(delta: Int) {
        if (!single) { move(l.pos + delta); return }
        val group = pager.currentPage + delta
        if (group in spreads.indices) move(spreads[group].first())
        else move(if (delta < 0) -1 else images.size)
    }
    fun toggleTools() {
        if (l.autoScroll > 0) l.autoScroll = 0
        tools = !tools
    }
    fun tapPage(x: Float, y: Float) {
        if (!single || profile.tapZones == 2) { toggleTools(); return }
        if (profile.tapZones == 1) when {
            y < .25f -> step(-1)
            y > .75f -> step(1)
            else -> toggleTools()
        }
        else when {
            x < .28f -> step(if (rtl) 1 else -1)
            x > .72f -> step(if (rtl) -1 else 1)
            else -> toggleTools()
        }
    }
    // Update visible page immediately, but persist exact scroll offsets after scrolling settles.
    // A short strip fitting entirely within the viewport does not become "last page" on open.
    LaunchedEffect(single, list, pager, spreads) {
        snapshotFlow {
            if (single) {
                val group = spreads[pager.settledPage.coerceIn(spreads.indices)]
                (l.pos.takeIf { it in group } ?: group.first()) to 0
            } else list.firstVisibleItemIndex.coerceIn(images.indices) to list.firstVisibleItemScrollOffset
        }.distinctUntilChanged().collect { (i, offset) ->
            val changed = l.pos != i
            l.pos = i
            l.scrollOffset = offset
            if (changed) l.saveHistory()
        }
    }
    LaunchedEffect(single, list, pager) {
        snapshotFlow { l.pos to l.scrollOffset }.distinctUntilChanged().debounce(350)
            .collect { (i, offset) ->
                if (i in images.indices) {
                    storeReaderScrollFor(l, bookId, chapter, i, if (single) 0 else offset)
                    l.saveHistory()
                }
            }
    }
    DisposableEffect(bookId, chapter, single, list, pager) {
        onDispose {
            // Capture the old list/pager itself; Library may already have switched to another chapter.
            if (!single && (l.requestId == readRequest || l.current.id != bookId ||
                    l.chapters.getOrNull(l.part) != chapter)) {
                val i = list.firstVisibleItemIndex.coerceIn(images.indices)
                val offset = list.firstVisibleItemScrollOffset
                storeReaderScrollFor(l, bookId, chapter, i, offset)
                if (l.requestId == readRequest && l.current.id == bookId &&
                    l.chapters.getOrNull(l.part) == chapter && l.pages === images) {
                    l.pos = i
                    l.scrollOffset = offset
                    l.saveHistory()
                }
            }
        }
    }
    val latestStep by rememberUpdatedState<(Int) -> Unit> { step(it) }
    LaunchedEffect(Unit) { l.host.keys.collect { latestStep(it) } }
    LaunchedEffect(l.autoScroll, l.sheet, single) {
        if (l.autoScroll > 0 && l.sheet.isEmpty() && !single) {
            tools = false
            val rate = listOf(0f, 25f, 48f, 85f)[l.autoScroll.coerceIn(0,3)] *
                l.host.resources.displayMetrics.density
            var t = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                if (!list.isScrollInProgress)
                    list.scrollBy(rate * ((now - t) / 1e9f).coerceAtMost(.06f))
                t = now
                if (!list.canScrollForward) {
                    l.autoScroll = 0
                    break
                }
            }
        }
    }
    // Small, cancellable look-ahead. Do not request pages from a mobile network when Wi-Fi only is set.
    LaunchedEffect(l.pos, profile.preload, profile.wifiPreload, profile.crop, profile.wide, single) {
        if (profile.preload > 0 && (!profile.wifiPreload || readerWifiConnected(l))) {
            delay(220)
            val last = if (single) spreads.getOrNull(pager.settledPage)?.last() ?: l.pos else l.pos
            for (i in last + 1..minOf(images.lastIndex, last + profile.preload)) {
                if (!isActive || (profile.wifiPreload && !readerWifiConnected(l))) break
                if (!l.offlineOnly || !images[i].startsWith("/img?"))
                    l.host.images.execute(readerImageRequest(l, images[i], profile, single))
            }
        }
    }
    @Composable fun Spread(index: Int) {
        val pages = spreads[index].let { if (rtl && it.size > 1) it.asReversed() else it }
        Row(Modifier.fillMaxSize()) {
            pages.forEachIndexed { pane, i ->
                ReaderPage(
                    l, images[i], profile, true,
                    Modifier.weight(1f).fillMaxHeight(),
                    onTap = { x,y -> tapPage((pane + x) / pages.size, y) },
                    onPalette = { if (i == l.pos) palette = it }
                )
            }
        }
    }

    Layered(
        l,
        body = {
            Box(Modifier.fillMaxSize().background(backColor)) {
                if (single) {
                    if (profile.mode == 7)
                        VerticalPager(state = pager, modifier = Modifier.fillMaxSize()) { Spread(it) }
                    else HorizontalPager(
                        state = pager, reverseLayout = rtl, modifier = Modifier.fillMaxSize()
                    ) { Spread(it) }
                } else LazyColumn(
                    state = list, verticalArrangement = Arrangement.spacedBy(if (profile.gap) 8.dp else 0.dp)
                ) {
                    items(images.size) { i ->
                        ReaderPage(l, images[i], profile, false,
                            onTap = { _,_ -> toggleTools() },
                            onPalette = { if (i == l.pos) palette = it })
                    }
                    item {
                        Box(
                            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 164.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (l.part < l.chapters.lastIndex) Link("下一话") { l.read(l.part + 1) }
                            else Link("已读完 · 返回目录") { l.back() }
                        }
                    }
                }
            }
        },
        overlay = {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                Box(
                    Modifier.fillMaxSize()
                        .windowInsetsPadding(
                            WindowInsets.displayCutout.union(WindowInsets.systemBars)
                        )
                        .padding(horizontal = 13.dp, vertical = 9.dp)
                ) {
                    val marked =
                        l.marks.any {
                            it.book.id == l.current.id &&
                                it.chapter.url == chapter.url &&
                                it.page == l.pos
                        }
                    AnimatedVisibility(
                        tools,
                        Modifier.align(Alignment.TopCenter),
                        enter = fadeIn() + slideInVertically { -it / 2 },
                        exit = fadeOut() + slideOutVertically { -it / 2 },
                    ) {
                        Glass(Modifier.widthIn(max = 600.dp).fillMaxWidth(), true, 24.dp) {
                            Row(
                                Modifier.fillMaxWidth().padding(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Tool(Icons.Rounded.ArrowBack, "返回目录") { l.back() }
                                Column(Modifier.weight(1f)) {
                                    Line(l.current.title, true)
                                    Text(
                                        chapter.name,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = Color.White.copy(.84f),
                                    )
                                }
                                Tool(Icons.Rounded.Bookmarks, "查看书签") { l.sheet = "marks" }
                                Tool(
                                    if (marked) Icons.Rounded.Bookmark
                                    else Icons.Rounded.BookmarkBorder,
                                    "书签",
                                    color = if (marked) Color(0xffff7e99) else Color.White,
                                ) {
                                    l.mark()
                                }
                            }
                        }
                    }
                    AnimatedVisibility(
                        tools,
                        Modifier.align(Alignment.BottomCenter),
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                    ) {
                        Column(
                            Modifier.widthIn(max = 580.dp).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Glass(Modifier.fillMaxWidth(), true, 25.dp) {
                                var sliding by remember { mutableStateOf<Float?>(null) }
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Tool(
                                        Icons.Rounded.SkipPrevious,
                                        "上一话",
                                        color = Color.White.copy(if (l.part == 0) .42f else 1f),
                                    ) {
                                        l.read(l.part - 1)
                                    }
                                    LiquidSlider(
                                        sliding ?: l.pos.toFloat(),
                                        { sliding = it },
                                        Modifier.weight(1f),
                                        enabled = images.size > 1,
                                        valueRange = 0f..maxOf(1, images.lastIndex).toFloat(),
                                        onValueChangeFinished = {
                                            sliding?.let { move(it.toInt()) }
                                            sliding = null
                                        },
                                    )
                                    Text(
                                        "${(sliding?.toInt()?:l.pos)+1} / ${images.size}",
                                        Modifier.clickable { l.sheet = "seek" }.padding(8.dp),
                                        fontSize = 13.sp,
                                    )
                                    Tool(
                                        Icons.Rounded.SkipNext,
                                        "下一话",
                                        color =
                                            Color.White.copy(
                                                if (l.part == l.chapters.lastIndex) .42f else 1f
                                            ),
                                    ) {
                                        l.read(l.part + 1)
                                    }
                                }
                            }
                            Glass(Modifier.fillMaxWidth(), true, 29.dp) {
                                Row(
                                    Modifier.fillMaxWidth().padding(4.dp),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    val options =
                                        listOf(
                                            Icons.Rounded.List to "目录",
                                            Icons.Rounded.ChevronLeft to "上一页",
                                            Icons.Rounded.AutoStories to if (single) "条漫" else "单页",
                                            Icons.Rounded.ChevronRight to "下一页",
                                            Icons.Rounded.Tune to "设置",
                                        )
                                    options.forEachIndexed { i, (icon, label) ->
                                        Column(
                                            Modifier.weight(1f)
                                                .clip(CircleShape)
                                                .clickable {
                                                    when (i) {
                                                        0 -> l.back()
                                                        1 -> step(-1)
                                                        2 -> changeReaderProfile(l) { it.copy(mode = if (single) 0 else 1) }
                                                        3 -> step(1)
                                                        4 -> l.sheet = "reader"
                                                    }
                                                }
                                                .padding(vertical = 5.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Icon(icon, null, Modifier.size(22.dp))
                                            Text(label, fontSize = 11.sp, lineHeight = 16.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!tools && l.showPage)
                        Text(
                            "${l.pos+1} / ${images.size}",
                            Modifier.align(Alignment.BottomEnd)
                                .background(Color.Black.copy(.4f), CircleShape)
                                .padding(10.dp, 4.dp),
                            fontSize = 12.sp,
                        )
                }
            }
        },
    )
}
