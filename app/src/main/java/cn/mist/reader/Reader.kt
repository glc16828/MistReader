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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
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
    val indices =
        remember(chapters, term, reverse) {
            chapters.indices
                .filter { chapters[it].name.contains(term, true) }
                .let { if (reverse) it.asReversed() else it }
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
                    Cover(l, b, Modifier.size(144.dp, 193.dp).shadow(9.dp, rounded).clip(rounded))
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
                }
            }
            items(indices) { i ->
                val c = chapters[i]
                val current = c.url == r?.chapter?.url
                val saved = l.saved.any { it.book.id == b.id && it.chapter.url == c.url }
                Row(
                    Modifier.clip(RoundedCornerShape(15.dp))
                        .background(if (current) accent.copy(.12f) else card)
                        .clickable { l.read(i, if (current) r?.page ?: 0 else 0) }
                        .padding(12.dp, 15.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        c.name,
                        Modifier.weight(1f),
                        color = if (current) accent else LocalContentColor.current,
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (saved)
                        Icon(Icons.Rounded.OfflinePin, "已下载", Modifier.size(16.dp), tint = accent)
                }
            }
        }
    }
}

@Composable
fun ReaderOptions(l: Library) {
    Small("阅读方式")
    Filters(listOf("条漫", "向左翻", "向右翻"), l.mode) {
        l.mode = it
        l.prefs.edit().putInt("mode", it).apply()
        l.autoScroll = 0
    }
    Small("阅读亮度")
    Filters(listOf("自动感光", "跟随系统", "手动"), l.light) {
        l.light = it
        l.prefs.edit().putInt("light", it).apply()
    }
    if (l.light == 2)
        Slider(
            l.manual,
            { l.manual = it },
            valueRange = .025f..1f,
            onValueChangeFinished = { l.prefs.edit().putFloat("manual", l.manual).apply() },
        )
    if (l.light == 0) Small("根据环境光调整，无传感器时跟随系统")
    Option("音量键翻页", l.volume, "音量减前进，音量加后退") {
        l.volume = it
        l.toggle("volume", it)
    }
    Option("隐藏工具栏时显示页码", l.showPage) {
        l.showPage = it
        l.toggle("showPage", it)
    }
    Option("条漫页间留白", l.gap) {
        l.gap = it
        l.toggle("gap", it)
    }
    Option("翻到末页后衔接下一话", l.flip) {
        l.flip = it
        l.toggle("flip", it)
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
                    ReaderOptions(l)
                    if (b.sid.isNotBlank() && !l.offlineOnly) Link("下载章节") { l.sheet = "download" }
                }
            }
        "seek" -> {
            var text by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("跳转至第几页？") },
                text = {
                    OutlinedTextField(
                        text,
                        { text = it.filter { c -> c.isDigit() }.take(7) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        placeholder = { Text("1 – ${l.pages.size}") },
                    )
                },
                confirmButton = {
                    Link("跳转") {
                        val i = (text.toIntOrNull() ?: 0) - 1
                        if (i in l.pages.indices) {
                            l.pos = i
                            l.requestId++
                            dismiss()
                            l.saveHistory()
                        } else l.notify("请输入有效页码")
                    }
                },
                dismissButton = { Link("取消", dismiss) },
            )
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
                        l.saved.none { it.book.id == b.id && it.chapter.url == l.chapters[i].url }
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
                    Link("取消下载") { l.transfer?.cancel() }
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
                        enabled = l.progress.isEmpty() && chosen.isNotEmpty(),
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
                            if (i in available) Checkbox(i in chosen, null) else Small("已保存")
                        }
                    }
                }
            }
    }
}

@Composable
fun Picture(l: Library, path: String, mod: Modifier, single: Boolean) {
    var retry by remember(path) { mutableIntStateOf(0) }
    var failed by remember(path) { mutableStateOf(false) }
    var ratio by remember(path) { mutableFloatStateOf(.73f) }
    val model =
        remember(path, retry) {
            request(l, path)
                .newBuilder()
                .apply { if (single) size(1800, 3000) else size(1500, 9000) }
                .build()
        }
    Box(
        mod.then(
            if (single) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(ratio)
        ),
        contentAlignment = Alignment.Center,
    ) {
        if (failed)
            TextButton(
                onClick = {
                    retry++
                    failed = false
                }
            ) {
                Text("加载失败 · 点击重试", color = Color.White)
            }
        else
            AsyncImage(
                model,
                null,
                imageLoader = l.host.images,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                onSuccess = {
                    val d = it.result.drawable
                    if (d.intrinsicHeight > 0 && d.intrinsicWidth > 0)
                        ratio = d.intrinsicWidth.toFloat() / d.intrinsicHeight
                },
                onError = { failed = true },
            )
    }
}

@Composable
fun ZoomPage(l: Library, path: String, single: Boolean = true) {
    var zoom by remember(path) { mutableFloatStateOf(1f) }
    var offset by remember(path) { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        (if (single) Modifier.fillMaxSize() else Modifier.fillMaxWidth()).clipToBounds()
    ) {
        val w = constraints.maxWidth
        val h = if (single) constraints.maxHeight else w * 2
        val transform = rememberTransformableState { z, pan, _ ->
            zoom = (zoom * z).coerceIn(1f, 4f)
            val dx = w * (zoom - 1) / 2
            val dy = h * (zoom - 1) / 2
            offset =
                Offset((offset.x + pan.x).coerceIn(-dx, dx), (offset.y + pan.y).coerceIn(-dy, dy))
        }
        Picture(
            l,
            path,
            Modifier.graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = offset.x
                    translationY = offset.y
                }
                .transformable(transform, canPan = { zoom > 1f }),
            single,
        )
    }
}

@Composable
fun Reader(l: Library) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        if (l.busy) CircularProgressIndicator(color = Color.White)
        else if (l.error.isNotEmpty()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(l.error, color = Color.White)
                Link("重试") { l.read(l.part) }
                Link("返回目录") { l.back() }
            }
        } else if (l.pages.isNotEmpty()) key(l.requestId, l.mode) { Reading(l) }
    }
}

@Composable
private fun Reading(l: Library) {
    var tools by remember { mutableStateOf(true) }
    val images = l.pages
    val chapter = l.chapters[l.part]
    val start = remember { l.pos }
    val list = rememberLazyListState(start)
    val pager = rememberPagerState(start) { images.size }
    val single = l.mode != 0
    val scope = rememberCoroutineScope()
    fun move(i: Int) {
        if (i !in images.indices) {
            if (l.flip && i >= images.size && l.part < l.chapters.lastIndex) l.read(l.part + 1)
            else l.notify(if (i < 0) "已是第一页" else "已是最后一页")
            return
        }
        scope.launch {
            if (single) {
                if (l.reduce) pager.scrollToPage(i) else pager.animateScrollToPage(i)
            } else list.scrollToItem(i)
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow {
                if (single) pager.settledPage
                else if (list.layoutInfo.totalItemsCount > 0 && !list.canScrollForward)
                    images.lastIndex
                else list.firstVisibleItemIndex.coerceIn(images.indices)
            }
            .distinctUntilChanged()
            .collect { i ->
                if (l.pos != i) {
                    l.pos = i
                    l.saveHistory()
                }
            }
    }
    LaunchedEffect(Unit) { l.host.keys.collect { move(l.pos + it) } }
    LaunchedEffect(l.autoScroll, l.sheet) {
        if (l.autoScroll > 0 && l.sheet.isEmpty() && !single) {
            tools = false
            val rate =
                listOf(0f, 25f, 48f, 85f)[l.autoScroll] * l.host.resources.displayMetrics.density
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
    Layered(
        l,
        body = {
            Box(
                Modifier.fillMaxSize().background(Color.Black).pointerInput(single, l.mode) {
                    detectTapGestures { point ->
                        val direction = if (l.mode == 2) -1 else 1
                        when {
                            single && point.x < size.width * .28f -> move(l.pos - direction)
                            single && point.x > size.width * .72f -> move(l.pos + direction)
                            else -> {
                                if (l.autoScroll > 0) l.autoScroll = 0
                                tools = !tools
                            }
                        }
                    }
                }
            ) {
                if (single)
                    HorizontalPager(
                        state = pager,
                        reverseLayout = l.mode == 2,
                        modifier = Modifier.fillMaxSize(),
                    ) { i ->
                        ZoomPage(l, images[i])
                    }
                else
                    LazyColumn(
                        state = list,
                        verticalArrangement = Arrangement.spacedBy(if (l.gap) 8.dp else 0.dp),
                    ) {
                        items(images.size) { i -> ZoomPage(l, images[i], false) }
                        item {
                            Box(
                                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 164.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (l.part < l.chapters.lastIndex)
                                    Link("下一话") { l.read(l.part + 1) }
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
                                    Slider(
                                        sliding ?: l.pos.toFloat(),
                                        { sliding = it },
                                        Modifier.weight(1f),
                                        enabled = images.size > 1,
                                        valueRange = 0f..maxOf(1, images.lastIndex).toFloat(),
                                        onValueChangeFinished = {
                                            sliding?.let { move(it.toInt()) }
                                            sliding = null
                                        },
                                        colors =
                                            SliderDefaults.colors(
                                                thumbColor = Color.White,
                                                activeTrackColor = Color(0xffff647e),
                                                inactiveTrackColor = Color.White.copy(.26f),
                                            ),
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
                                                        1 -> move(l.pos - 1)
                                                        2 -> {
                                                            l.mode = if (single) 0 else 1
                                                            l.prefs
                                                                .edit()
                                                                .putInt("mode", l.mode)
                                                                .apply()
                                                            l.autoScroll = 0
                                                        }
                                                        3 -> move(l.pos + 1)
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
