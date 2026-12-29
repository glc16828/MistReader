@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import android.net.ConnectivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.math.roundToInt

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
                l.favorite()
            }
            if (b.local) Bubble(Icons.Rounded.DeleteOutline, "删除本地副本") { l.sheet = "local" }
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
                Glass(Modifier.fillMaxWidth(), radius = 15.dp, panel = true) {
                Row(
                    Modifier.fillMaxWidth().background(if (current) accent.copy(.12f) else Color.Transparent)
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
fun ReaderDialogs(l: Library) {
    val dismiss = { l.sheet = "" }
    val b = l.current
    when (l.sheet) {
        "reader", "reading-settings" -> Panel("阅读设置", dismiss) {
            Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState())) { ReadingSettings43(l) }
        }
        "reader-mode" -> Panel("横向翻页方向", dismiss) {
            val profile=readerState(l).profile
            Filters(listOf("左→右翻页","右→左翻页"),if(profile.horizontalMode==2)1 else 0){
                changeReaderProfile(l){ old ->
                    val mode=it+1
                    old.copy(mode=if(old.mode==0)0 else mode,horizontalMode=mode)
                }
                dismiss()
            }
        }
        "chapters" -> ReaderChapterSheet(l, dismiss)
        "seek" -> Panel("画页导航", dismiss) {
            var text by remember { mutableStateOf((l.pos + 1).toString()) }
            fun jump(i: Int) {
                if (i !in l.pages.indices) { l.notify("请输入有效页码"); return }
                readerFeedback(l)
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
            DisposableEffect(Unit) { onDispose { l.cancelAlternatives(); l.cancelAlternativeChapterChoice() } }
            Panel("选择其他图源", dismiss) {
                var target by remember(b.id) { mutableStateOf<Book?>(null) }
                val pendingBook=l.pendingAlternativeBook
                val chosen = target
                if(pendingBook!=null){
                    Hint("请选择来自 ${pendingBook.source} 的《${pendingBook.title}》中的对应章节。未确认同一作品时，不迁移旧进度。")
                    Link("返回候选列表") { if(!l.busy){l.cancelAlternativeChapterChoice();target=null} }
                    LazyColumn(Modifier.heightIn(max=390.dp)){
                        items(l.pendingAlternativeChapters){chapter->
                            Row(Modifier.fillMaxWidth().clip(rounded).clickable(enabled=!l.busy){
                                readerFeedback(l)
                                l.migrateTo(pendingBook,chapter,matchConfirmed=alternativeMatch(b,pendingBook)==AlternativeMatch.Confirmed)
                            }.padding(13.dp),verticalAlignment=Alignment.CenterVertically){
                                Text(chapter.name,Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
                                Icon(Icons.Rounded.ChevronRight,null,tint=mute)
                            }
                        }
                    }
                    if(l.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                }else if (chosen != null) {
                    val match=alternativeMatch(b,chosen)
                    Hint("切换至 ${chosen.source} 的《${chosen.title}》。")
                    when(match){
                        AlternativeMatch.Confirmed -> Hint("作品名及作者一致；章节唯一匹配时保留阅读进度。")
                        AlternativeMatch.Unverified -> Hint("可能是同一作品，名称或作者信息存在差异，请核对封面并选择对应章节。")
                        AlternativeMatch.Different -> Hint("其他搜索结果，不能确认是同一作品。将独立打开，不迁移原阅读进度。")
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Link("返回候选列表") { if (!l.busy) target = null }
                        Spacer(Modifier.weight(1f))
                        Button(onClick = { readerFeedback(l); l.migrateTo(chosen) }, enabled = !l.busy) {
                            Text(if (l.busy) "检查中…" else "确认换源")
                        }
                    }
                } else {
                    Hint("优先展示同一作品，其他结果可手动核对。仅确认作品及章节匹配时迁移进度。")
                    var lookup by remember(b.id){mutableStateOf("")}
                    Row(verticalAlignment=Alignment.CenterVertically){
                        OutlinedTextField(lookup,{lookup=it.take(120)},modifier=Modifier.weight(1f),singleLine=true,label={Text("尝试其他作品名")})
                        Link("查找"){if(!l.findingAlternatives){readerFeedback(l);l.findAlternatives(b,queryOverride=lookup.trim())}}
                    }

                    if(l.alternativeTotal>0)Small("已检查 ${l.alternativeDone}/${l.alternativeTotal} 个图源")
                    if (l.findingAlternatives) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        if (l.alternatives.isEmpty()) Hint("未找到其他候选作品。")
                        if(l.alternativeHasMore) Link("继续查找其他图源") { l.findAlternatives(b,more=true) }
                        else Link("重新查找") { l.findAlternatives(b) }
                    }
                    if(l.alternativeReports.isNotEmpty())Small(l.alternativeReports.takeLast(3).joinToString(" · "))
                    LazyColumn(Modifier.heightIn(max = 390.dp)) {
                        AlternativeMatch.values().forEach { match ->
                            val candidates=l.alternatives.filter { alternativeMatch(b,it)==match }
                            if(candidates.isNotEmpty()){
                                item { Small(when(match){
                                    AlternativeMatch.Confirmed->"确认匹配"
                                    AlternativeMatch.Unverified->"可能同一作品"
                                    AlternativeMatch.Different->"其他搜索结果"
                                }) }
                                items(candidates) { alternative ->
                                    Row(Modifier.fillMaxWidth().clip(rounded).clickable {readerFeedback(l);target=alternative}.padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Cover(l, alternative, Modifier.size(47.dp,64.dp).clip(rounded))
                                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                            Line(alternative.title, true)
                                            Small(alternative.source+" · "+when(match){
                                                AlternativeMatch.Confirmed->"标题与作者一致"
                                                AlternativeMatch.Unverified->"待核对"
                                                AlternativeMatch.Different->"不自动迁移进度"
                                            })
                                            if (alternative.author.isNotBlank()) Small(alternative.author)
                                        }
                                    }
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
                if (marks.isEmpty()) Hint("没有已保存的书签。")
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
                val current = if(l.screen==Screen.Reader)l.part else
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
                                    readerFeedback(l)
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

/** A chapter picker launched in-place; the underlying reader and scroll position stay intact. */
@Composable
private fun ReaderChapterSheet(l: Library, dismiss: () -> Unit) {
    val book = l.current
    val chapters = l.chapters
    val current = l.part
    val downloaded = remember(book.id, l.saved) {
        l.saved.filter { it.book.id == book.id }.map { chapterKey(it.chapter) }.toSet()
    }
    val read = l.bookMeta[book.id]?.read.orEmpty()
    var term by rememberSaveable(book.id) { mutableStateOf("") }
    var reverse by rememberSaveable(book.id) { mutableStateOf(false) }
    var downloadedOnly by rememberSaveable(book.id) { mutableStateOf(false) }
    val indices = remember(chapters, term, reverse, downloadedOnly, downloaded) {
        chapters.indices.filter { i ->
            chapters[i].name.contains(term.trim(), ignoreCase = true) &&
                (!downloadedOnly || chapterKey(chapters[i]) in downloaded)
        }.let { if (reverse) it.asReversed() else it }
    }
    val state = rememberLazyListState(indices.indexOf(current).coerceAtLeast(0))
    var reposition by remember { mutableIntStateOf(0) }

    Panel("章节列表 · ${chapters.size}", dismiss) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(rounded)
                    .background(accent.copy(alpha = .1f)).padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.AutoStories, null, tint = accent, modifier = Modifier.size(23.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("正在阅读 · ${(current + 1).coerceAtMost(chapters.size)} / ${chapters.size}",
                        color = accent, fontSize = 12.sp)
                    Text(chapters.getOrNull(current)?.name.orEmpty(), fontSize = 16.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (chapters.size > 4) Field(term, "搜索章节名称") { term = it }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Link(if (reverse) "倒序" else "正序") {
                    readerFeedback(l)
                    reverse = !reverse
                    reposition++
                }
                Link(if (downloadedOnly) "全部章节" else "已下载") {
                    readerFeedback(l)
                    downloadedOnly = !downloadedOnly
                }
                Spacer(Modifier.weight(1f))
                Link("定位当前") {
                    readerFeedback(l)
                    term = ""
                    downloadedOnly = false
                    reposition++
                }
            }
            Small("${indices.size} 话 · 已下载 ${downloaded.size} 话")
            if (indices.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    Small("没有符合条件的章节")
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    state = state,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(indices, key = { it }) { index ->
                        val chapter = chapters[index]
                        val key = chapterKey(chapter)
                        val selected = index == current
                        val saved = key in downloaded
                        val done = key in read
                        val accessible = !l.offlineOnly || selected || saved || book.local
                        Row(
                            Modifier.fillMaxWidth().clip(rounded)
                                .background(if (selected) accent.copy(alpha = .16f)
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .35f))
                                .clickable(enabled = accessible) {
                                    readerFeedback(l)
                                    dismiss()
                                    if (!selected) {
                                        l.read(index)
                                    }
                                }.padding(horizontal = 12.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(36.dp)) {
                                Text((index + 1).toString().padStart(2, '0'),
                                    color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp)
                            }
                            Text(chapter.name, Modifier.weight(1f),
                                color = if (selected) accent else LocalContentColor.current.copy(
                                    alpha = if (!accessible) .42f else if (done) .66f else 1f),
                                fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (saved) Icon(Icons.Rounded.OfflinePin, "已下载", Modifier.size(17.dp), tint = accent)
                            if (selected) Icon(Icons.Rounded.PlayArrow, "当前章节", Modifier.size(20.dp), tint = accent)
                            else if (done && !saved) Icon(Icons.Rounded.Check, "已读", Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(reposition, indices) {
        if (reposition > 0 && indices.isNotEmpty()) {
            state.scrollToItem(indices.indexOf(current).coerceAtLeast(0))
        }
    }
}

@Composable
fun Reader(l: Library) {
    val profile = readerState(l).profile.withGlobalReaderOptions(l.readerAutoCrop,l.readerVolumePaging,l.readerAlwaysOn)
    LaunchedEffect(l.readerShowStatusBar) { l.host.bars() }
    val foreground = rememberReaderForeground(l)
    val awake = readerShouldStayAwake(profile.stayAwake, foreground, l.pages.isNotEmpty(), l.sheet.isNotBlank())
    SideEffect {
        if (l.awake != awake) { l.awake = awake; l.host.bars() }
    }
    DisposableEffect(l.host) {
        onDispose { l.awake = false; l.host.bars() }
    }
    val background = when (profile.background) { 1 -> Color.White; else -> Color.Black }
    if (l.pages.isEmpty())
        SideEffect { l.host.setReaderBarsLight(background.luminance() > .5f) }
    Box(Modifier.fillMaxSize().background(background), contentAlignment = Alignment.Center) {
        if (l.busy && l.pages.isEmpty()) CircularProgressIndicator(color = if (profile.background == 1) Color.Black else Color.White)
        else if (l.error.isNotEmpty() && l.pages.isEmpty()) {
            val ink=if(profile.background==1)Color.Black else Color.White
            val colors=ButtonDefaults.textButtonColors(contentColor=ink)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(l.error, color = ink)
                TextButton(onClick={readerFeedback(l);l.read(l.part,l.pos,l.scrollOffset,refresh=true)},colors=colors){Text("重试")}
                if (l.current.sid.isNotBlank() && !l.offlineOnly) TextButton(onClick={readerFeedback(l);
                    l.sheet = "alternatives"
                    l.findAlternatives(l.current)
                },colors=colors){Text("换源")}
                TextButton(onClick={readerFeedback(l);l.sheet="chapters"},colors=colors){Text("章节列表")}
                TextButton(onClick={readerFeedback(l);l.back()},colors=colors){Text("返回")}
            }
        } else if (l.pages.isNotEmpty()) {
            val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
            key(l.requestId, profile.mode, readerUsesDouble(profile.mode, landscape), profile.coverSingle) {
                Reading(l, landscape, foreground)
            }
            if(l.busy) LinearProgressIndicator(
                Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                color=Color(0xffe5beac),trackColor=Color.Transparent)
        }
    }
}

@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
private fun Reading(l: Library, landscape: Boolean, foreground:Boolean) {
    var tools by remember { mutableStateOf(true) }
    val images = l.pages
    val chapter = l.chapters[l.part]
    val bookId = l.current.id
    val readRequest = l.requestId
    val refreshedPages = remember(readRequest) { mutableSetOf<String>() }
    val profile = readerState(l).profile.withGlobalReaderOptions(l.readerAutoCrop,l.readerVolumePaging,l.readerAlwaysOn)
    val single = profile.mode != 0
    val rtl = readerRtl(profile.mode)
    val double = readerUsesDouble(profile.mode, landscape)
    val spreads = remember(images.size, double, profile.coverSingle) {
        readerSpreads(images.size, double, profile.coverSingle)
    }
    val start = remember { l.pos.coerceIn(images.indices) }
    val startOffset = remember {
        if (single) 0 else readerState(l).stripAnchor
            ?.takeIf { it.request==readRequest && it.page==start }
            ?.offset ?: l.scrollOffset.coerceAtLeast(0)
    }
    val list = rememberLazyListState(start, startOffset)
    LaunchedEffect(readRequest, single) {
        if (!single) readerState(l).stripAnchor=null
    }
    val spreadStart = remember { spreads.indexOfFirst { start in it }.coerceAtLeast(0) }
    val pager = rememberPagerState(spreadStart) { spreads.size }
    val scope = rememberCoroutineScope()
    val palettes=remember(readRequest){mutableStateMapOf<Int,Color>()}
    val palette=palettes[l.pos] ?: Color(0xff17171c)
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
    val statusLuminance=palettes[l.pos]?.luminance() ?: when(profile.background){1->1f;else->0f}
    var statusLight by remember(readRequest){mutableStateOf(readerStatusUsesDarkIcons(statusLuminance))}
    LaunchedEffect(statusLuminance){
        // Hysteresis and a short settle avoid frame-by-frame icon flicker on a scroll.
        delay(110L)
        statusLight=readerStatusHysteresis(statusLuminance,statusLight)
    }
    SideEffect { l.host.setReaderBarsLight(statusLight) }
    val canPrefetch = rememberReaderPrefetchAllowed(l, profile.wifiPreload, foreground)
    var moving by remember { mutableStateOf<Job?>(null) }
    var sliding by remember { mutableStateOf<Float?>(null) }
    var seekGeneration by remember { mutableIntStateOf(0) }

    fun stripPosition(): Pair<Int, Int> =
        readerStripPosition(images.size, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)

    fun displayedLast(i: Int): Int =
        if (single) spreads.getOrNull(pager.settledPage)?.lastOrNull() ?: i
        else if (!list.canScrollForward && (list.firstVisibleItemIndex > start ||
                list.firstVisibleItemScrollOffset > startOffset)) images.lastIndex else i

    fun captureVisiblePosition(): Pair<Int, Int> {
        seekGeneration++
        moving?.cancel()
        sliding = null
        val (page, offset) = if (single) {
            val group = spreads[pager.settledPage.coerceIn(spreads.indices)]
            (l.pos.takeIf { it in group } ?: group.first()) to 0
        } else stripPosition()
        l.pos = page
        l.scrollOffset = offset
        storeReaderScrollFor(l, bookId, chapter, page, offset)
        l.saveHistory(displayedLast(page))
        l.flushHistory()
        flushReaderProgress(l)
        return page to offset
    }

    fun refreshCurrent() {
        val (page, offset) = captureVisiblePosition()
        l.read(l.part, page, offset, refresh = true)
    }

    fun switchSource() {
        captureVisiblePosition()
        l.sheet = "alternatives"
        l.findAlternatives(l.current)
    }

    var advancing by remember(readRequest) { mutableStateOf(false) }
    LaunchedEffect(l.busy) { if(!l.busy)advancing=false }
    fun advanceChapter():Boolean {
        if (advancing || l.busy || l.sheet.isNotBlank() || l.part >= l.chapters.lastIndex ||
            l.requestId != readRequest) return false
        advancing = true
        l.read(l.part + 1)
        return true
    }

    fun move(i: Int, onDone: () -> Unit = {}) {
        if (i !in images.indices) {
            if (profile.flip && i >= images.size && l.part < l.chapters.lastIndex) advanceChapter()
            else l.notify(if (i < 0) "已是第一页" else "已是最后一页")
            onDone()
            return
        }
        moving?.cancel()
        moving = scope.launch {
            try {
                if (single) {
                    val group = spreads.indexOfFirst { i in it }.coerceAtLeast(0)
                    if (l.reduce || profile.animation == 1) pager.scrollToPage(group)
                    else pager.animateScrollToPage(group)
                    l.pos = i
                    l.scrollOffset = 0
                    storeReaderScrollFor(l, bookId, chapter, i, 0)
                    l.saveHistory(spreads[group].last())
                } else {
                    list.scrollToItem(i)
                    val (page, offset) = stripPosition()
                    l.pos = page
                    l.scrollOffset = offset
                    storeReaderScrollFor(l, bookId, chapter, page, offset)
                    l.saveHistory(displayedLast(page))
                }
            } finally {
                onDone()
            }
        }
    }
    fun step(delta: Int) {
        seekGeneration++
        sliding = null
        if (!single) { move(l.pos + delta); return }
        val group = pager.currentPage + delta
        if (group in spreads.indices) move(spreads[group].first())
        else move(if (delta < 0) -1 else images.size)
    }
    fun toggleTools() {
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
            } else stripPosition()
        }.distinctUntilChanged().collect { (i, offset) ->
            val changed = l.pos != i
            l.pos = i
            l.scrollOffset = offset
            if (changed) l.saveHistory(displayedLast(i))
        }
    }
    LaunchedEffect(single, list, pager, foreground) {
        if (foreground) {
            snapshotFlow { Triple(l.pos, l.scrollOffset, displayedLast(l.pos)) }
                .distinctUntilChanged().debounce(350)
                .collect { (i, offset, last) ->
                    if (i in images.indices) {
                        storeReaderScrollFor(l, bookId, chapter, i, if (single) 0 else offset)
                        l.saveHistory(last)
                    }
                }
        }
    }
    DisposableEffect(bookId, chapter, single, list, pager) {
        onDispose {
            // Capture the old list/pager itself; Library may already have switched to another chapter.
            val switchedMode=l.screen==Screen.Reader && l.requestId==readRequest &&
                l.current.id==bookId && l.chapters.getOrNull(l.part)==chapter && readerState(l).profile.mode!=profile.mode
            if (switchedMode) {
                // The toolbar captured the exact visible position before changing the profile.
                // The disposed old pager/list must not overwrite the new mode's final offset.
            } else if (!single && (l.requestId == readRequest || l.current.id != bookId ||
                    l.chapters.getOrNull(l.part) != chapter)) {
                val (i, offset) = stripPosition()
                storeReaderScrollFor(l, bookId, chapter, i, offset)
                if (l.requestId == readRequest && l.current.id == bookId &&
                    l.chapters.getOrNull(l.part) == chapter && l.pages === images) {
                    l.pos = i
                    l.scrollOffset = offset
                    l.saveHistory(displayedLast(i))
                }
            } else if (single && l.requestId == readRequest && l.current.id == bookId &&
                l.chapters.getOrNull(l.part) == chapter && l.pages === images) {
                val group = spreads[pager.settledPage.coerceIn(spreads.indices)]
                val i = l.pos.takeIf { it in group } ?: group.first()
                storeReaderScrollFor(l, bookId, chapter, i, 0)
                l.pos = i
                l.scrollOffset = 0
                l.saveHistory(group.last())
            }
            flushReaderProgress(l)
        }
    }
    DisposableEffect(l.host, single, list, pager, bookId, chapter) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && l.requestId == readRequest &&
                l.current.id == bookId && l.chapters.getOrNull(l.part) == chapter && l.pages === images) {
                val group = spreads[pager.settledPage.coerceIn(spreads.indices)]
                val i = if (single) l.pos.takeIf { it in group } ?: group.first()
                else stripPosition().first
                val offset = if (single) 0 else stripPosition().second
                l.pos = i
                l.scrollOffset = offset
                storeReaderScrollFor(l, bookId, chapter, i, offset)
                l.saveHistory(displayedLast(i))
                l.flushHistory()
                flushReaderProgress(l)
            }
        }
        l.host.lifecycle.addObserver(observer)
        onDispose { l.host.lifecycle.removeObserver(observer) }
    }
    val latestStep by rememberUpdatedState<(Int) -> Unit> { step(it) }
    LaunchedEffect(foreground) {
        if (foreground) l.host.keys.collect { latestStep(it) }
    }
    // Only a real scrolling session at the trailing boundary can open the next chapter.
    // A short chapter fitting on screen, metadata refresh, or seek-to-last-page does not.
    val latestAdvance by rememberUpdatedState<()->Boolean> { advanceChapter() }
    LaunchedEffect(readRequest, single, foreground, profile.flip, l.sheet) {
        if (!single && foreground && profile.flip && l.sheet.isEmpty()) {
            var userMoved = false
            snapshotFlow {
                Triple(list.isScrollInProgress, list.canScrollForward,
                    list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
            }.distinctUntilChanged().collect { (scrolling, forward, position) ->
                if (scrolling && moving?.isActive != true && sliding == null &&
                    position != (start to startOffset)) userMoved = true
                if (!scrolling) {
                    if (userMoved && !forward && moving?.isActive != true && sliding == null)
                        latestAdvance()
                    userMoved = false
                }
            }
        }
    }
    // Small, cancellable look-ahead. Do not request pages from a mobile network when Wi-Fi only is set.
    LaunchedEffect(l.pos, profile.preload, profile.wifiPreload, profile.crop, profile.wide, single, foreground, canPrefetch, l.incognito) {
        if (foreground && !l.incognito && l.readerRefreshRequestId != readRequest &&
            profile.preload > 0 && canPrefetch) {
            delay(220)
            val last = if (single) spreads.getOrNull(pager.settledPage)?.last() ?: l.pos else l.pos
            for (i in last + 1..minOf(images.lastIndex, last + profile.preload)) {
                if (!isActive || !readerPrefetchAllowed(l,profile.wifiPreload)) break
                if (!l.offlineOnly && images[i].startsWith("/img?"))
                    l.host.images.execute(readerImageRequest(l, images[i], profile, single, prefetch = true))
            }
        }
    }
    // Chapter-level warming is keyed to chapter/request, not each page. Reading chapter N warms
    // N+1 and N+2; moving to N+1 cancels the old job and reuses existing files while warming N+3.
    val fingerprint = remember(l.current.sid, l.providers) { l.chapterCacheSourceFingerprint(l.current) }
    val nextChapters = remember(l.chapters, l.part, l.saved, bookId) {
        upcomingChapters(l.chapters.size, l.part).map { l.chapters[it] }.filter { next ->
            l.saved.none { it.book.id == bookId && chapterKey(it.chapter) == chapterKey(next) }
        }
    }
    LaunchedEffect(readRequest, fingerprint, nextChapters, profile.chapterPreload, profile.wifiPreload,
        foreground, canPrefetch, l.incognito, l.cacheLimitMb) {
        if (foreground && !l.incognito && !l.offlineOnly && profile.chapterPreload &&
            fingerprint != null && nextChapters.isNotEmpty() && canPrefetch) {
            val currentBook = l.current
            delay(700) // let the visible reader image request get a head start
            if (readerPrefetchAllowed(l,profile.wifiPreload)) {
                rollingChapterCache(l).prefetch(
                    currentBook, nextChapters, fingerprint, images,
                    rollingChapterBudgetMb(l.cacheLimitMb),
                    allowNetwork = { readerPrefetchAllowed(l,profile.wifiPreload) },
                ) { next -> l.fetchChapterForCache(currentBook, next) }
            }
        }
    }
    @Composable fun Spread(index: Int) {
        val pages = spreads[index].let { if (rtl && it.size > 1) it.asReversed() else it }
        Row(Modifier.fillMaxSize()) {
            pages.forEachIndexed { pane, i ->
                ReaderPage(
                    l, images[i], profile, true,
                    Modifier.weight(1f).fillMaxHeight(), foreground = foreground,
                    forceRefresh = l.readerRefreshRequestId == readRequest && images[i] !in refreshedPages,
                    onFresh = { refreshedPages += images[i] },
                    onTap = { x,y -> tapPage((pane + x) / pages.size, y) },
                    onSwitchSource = { switchSource() },
                    onEndSwipe = if (profile.flip && i == images.lastIndex) ({ advanceChapter(); Unit }) else null,
                    onPalette = { palettes[i]=it }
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
                        ReaderPage(l, images[i], profile, false, foreground = foreground,
                            forceRefresh = l.readerRefreshRequestId == readRequest && images[i] !in refreshedPages,
                            onFresh = { refreshedPages += images[i] },
                            onTap = { _,_ -> toggleTools() },
                            onSwitchSource = { switchSource() },
                            onEndSwipe = if (profile.flip && i==images.lastIndex) ({ if(!list.canScrollForward)advanceChapter(); Unit }) else null,
                            onPalette = { palettes[i]=it })
                    }
                    item {
                        Box(
                            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 164.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (l.part < l.chapters.lastIndex) Link("下一话") { advanceChapter() }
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
                    AnimatedVisibility(
                        tools,
                        Modifier.align(Alignment.TopCenter),
                        enter = if (l.reduce) EnterTransition.None else fadeIn(tween(180)) + slideInVertically(spring(dampingRatio = 1f, stiffness = 550f)) { -it / 3 },
                        exit = if (l.reduce) ExitTransition.None else fadeOut(tween(135)) + slideOutVertically(tween(160)) { -it / 3 },
                    ) {
                        Glass(Modifier.widthIn(max = 600.dp).fillMaxWidth(), true, 24.dp) {
                            Row(
                                Modifier.fillMaxWidth().padding(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Tool(Icons.Rounded.ArrowBack, "返回") { readerFeedback(l); captureVisiblePosition(); l.back() }
                                Column(Modifier.weight(1f).padding(start = 2.dp, end = 4.dp)) {
                                    Text(l.current.title, fontSize = 16.sp,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${l.part + 1}/${l.chapters.size} · ${chapter.name}",
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = Color.White.copy(.84f),
                                    )
                                }
                                ReaderTopAction(Icons.Rounded.Download, "下载",
                                    enabled=l.current.sid.isNotBlank()&&!l.offlineOnly&&!l.busy){
                                        readerFeedback(l);captureVisiblePosition();l.sheet="download"
                                }
                                ReaderTopAction(Icons.Rounded.SwapHoriz, "换源",
                                    enabled = l.current.sid.isNotBlank() && !l.offlineOnly && !l.busy) { readerFeedback(l);switchSource() }
                                ReaderTopAction(Icons.Rounded.Refresh, "刷新",enabled=!l.busy) { readerFeedback(l);refreshCurrent() }
                            }
                        }
                    }
                    AnimatedVisibility(
                        tools,
                        Modifier.align(Alignment.BottomCenter),
                        enter = if (l.reduce) EnterTransition.None else fadeIn(tween(180)) + slideInVertically(spring(dampingRatio = 1f, stiffness = 550f)) { it / 3 },
                        exit = if (l.reduce) ExitTransition.None else fadeOut(tween(135)) + slideOutVertically(tween(160)) { it / 3 },
                    ) {
                        Glass(Modifier.widthIn(max = 580.dp).fillMaxWidth(), true, 28.dp) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
                                ReaderBrightnessControl(l, profile) { captureVisiblePosition();changeReaderProfile(l){it.cycleReaderOrientation()} }
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Tool(
                                        Icons.Rounded.SkipPrevious,
                                        "上一话",
                                        color = Color.White.copy(if (l.part == 0) .42f else 1f),
                                    ) {
                                        if (l.part > 0) {readerFeedback(l);l.read(l.part - 1)}
                                    }
                                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                        ReaderProgressRail(
                                            value = sliding ?: l.pos.toFloat(),
                                            pageCount = images.size,
                                            modifier = Modifier.weight(1f),
                                            reduced = l.reduce,
                                            accent=l.host.appearance.readerAccent(l.current.id),
                                            preview = { seekGeneration++; moving?.cancel(); sliding = it },
                                            commit = { target ->
                                                readerFeedback(l)
                                                val page = target.roundToInt().coerceIn(images.indices)
                                                sliding = page.toFloat()
                                                val generation = seekGeneration
                                                move(page) { if (seekGeneration == generation) sliding = null }
                                            },
                                            cancel = { seekGeneration++; sliding = null },
                                        )
                                        Row(
                                            Modifier.clip(RoundedCornerShape(14.dp))
                                                .clickable { readerFeedback(l);l.sheet = "seek" }
                                                .padding(horizontal = 5.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text("${(sliding?.roundToInt() ?: l.pos) + 1} / ${images.size}",
                                                color = Color.White.copy(.9f), fontSize = 12.sp, maxLines = 1)
                                            Icon(Icons.Rounded.GridView, "画页导航", Modifier.padding(start = 4.dp).size(14.dp),
                                                tint = Color.White.copy(.75f))
                                        }
                                    }
                                    Tool(
                                        Icons.Rounded.SkipNext,
                                        "下一话",
                                        color =
                                            Color.White.copy(
                                                if (l.part == l.chapters.lastIndex) .42f else 1f
                                            ),
                                    ) {
                                        if (l.part < l.chapters.lastIndex) {readerFeedback(l);l.read(l.part + 1)}
                                    }
                                }
                                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                                    .height(1.dp).background(Color.White.copy(.12f)))
                                Row(
                                    Modifier.fillMaxWidth().padding(4.dp),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    val options=listOf("章节","方式","背景","设置")
                                    options.forEachIndexed { i, label ->
                                        Column(
                                            Modifier.weight(1f).heightIn(min = 48.dp)
                                                .clip(RoundedCornerShape(18.dp))
                                                .background(if (i == 0) Color.White.copy(.08f) else Color.Transparent)
                                                .combinedClickable(
                                                    role=Role.Button,
                                                    onLongClick=if(i==1) {{
                                                        readerFeedback(l)
                                                        captureVisiblePosition()
                                                        l.sheet="reader-mode"
                                                    }} else null,
                                                    onLongClickLabel=if(i==1)"选择横向翻页方向" else null,
                                                    onClick={
                                                        readerFeedback(l)
                                                        when (i) {
                                                            0 -> { captureVisiblePosition(); l.sheet = "chapters" }
                                                            2 -> changeReaderProfile(l){it.cycleReaderBackground()}
                                                            1 -> {
                                                                val (page,offset)=captureVisiblePosition()
                                                                if(!single)readerState(l).stripAnchor=ReaderStripAnchor(readRequest,page,offset)
                                                                changeReaderProfile(l){it.toggledReadingMode()}
                                                            }
                                                            3 -> { captureVisiblePosition();l.sheet="reading-settings" }
                                                        }
                                                    }
                                                )
                                                .semantics {
                                                    contentDescription=when(i){1->"阅读方式";2->"阅读背景";3->"阅读设置";else->label}
                                                    stateDescription=when(i){
                                                        2->when(profile.background){0->"纯黑";1->"纯白";else->"自动"}
                                                        1->if(single)"左右翻页" else "上下滚动"
                                                        else->label
                                                    }
                                                }
                                                .padding(vertical = 6.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center,
                                        ) {
                                            val tint = if (i == 0) l.host.appearance.readerAccent(l.current.id) else Color.White
                                            when(i){
                                                0->Icon(Icons.Rounded.List,null,Modifier.size(22.dp),tint=tint)
                                                1->ReaderModeSymbol(single,tint)
                                                2->ReaderBackgroundSymbol(profile.background,tint)
                                                else->ReaderSettingsSymbol(tint)
                                            }
                                            Text(label, color = tint, fontSize = 11.sp, lineHeight = 15.sp, maxLines=1, overflow=TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!tools && l.showPage)
                        Text(
                            if (double && spreads.getOrNull(pager.settledPage)?.size == 2) {
                                val group = spreads[pager.settledPage]
                                "${group.first()+1}–${group.last()+1} / ${images.size}"
                            } else "${l.pos+1} / ${images.size}",
                            Modifier.align(Alignment.BottomEnd)
                                .background(if (fadeText == Color.Black) Color.White.copy(.8f) else Color.Black.copy(.55f), CircleShape)
                                .padding(10.dp, 4.dp),
                            color = fadeText, fontSize = 12.sp,
                        )
                }
            }
        },
    )
}


private fun readerFeedback(l:Library){
    if(l.touch) l.host.window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
}

internal fun readerStatusUsesDarkIcons(luminance:Float):Boolean =
    luminance.isFinite() && luminance >= .18f

internal fun readerStatusHysteresis(luminance:Float,previous:Boolean):Boolean = when {
    !luminance.isFinite()->previous
    luminance>=.21f->true
    luminance<=.15f->false
    else->previous
}

@Composable
private fun ReaderModeSymbol(horizontal:Boolean,tint:Color){
    Canvas(Modifier.size(22.dp)){
        val u=size.minDimension/24f
        val pen=1.65f*u
        val stroke=Stroke(pen,cap=StrokeCap.Round,join=StrokeJoin.Round)
        if(horizontal){
            drawRoundRect(tint,Offset(2*u,5*u),Size(9*u,14*u),CornerRadius(2*u),style=stroke)
            drawRoundRect(tint,Offset(13*u,5*u),Size(9*u,14*u),CornerRadius(2*u),style=stroke)
            drawLine(tint,Offset(5*u,9*u),Offset(8*u,9*u),pen,StrokeCap.Round)
            drawLine(tint,Offset(16*u,9*u),Offset(19*u,9*u),pen,StrokeCap.Round)
        }else{
            drawRoundRect(tint,Offset(5*u,2*u),Size(14*u,9*u),CornerRadius(2*u),style=stroke)
            drawRoundRect(tint,Offset(5*u,13*u),Size(14*u,9*u),CornerRadius(2*u),style=stroke)
            drawLine(tint,Offset(9*u,5.9f*u),Offset(15*u,5.9f*u),pen,StrokeCap.Round)
            drawLine(tint,Offset(9*u,16.9f*u),Offset(15*u,16.9f*u),pen,StrokeCap.Round)
        }
    }
}

@Composable
private fun ReaderBackgroundSymbol(background:Int,tint:Color){
    Canvas(Modifier.size(22.dp)){
        val u=size.minDimension/24f
        val pen=1.65f*u
        drawRoundRect(tint,Offset(3*u,3*u),Size(18*u,18*u),CornerRadius(5*u),
            style=Stroke(pen,cap=StrokeCap.Round,join=StrokeJoin.Round))
        val r=5.2f*u
        val origin=Offset(center.x-r,center.y-r)
        if(background==1)drawCircle(tint,r)
        else if(background!=0)drawArc(tint,90f,180f,true,topLeft=origin,size=Size(r*2,r*2))
        drawCircle(tint,r,style=Stroke(pen))
    }
}

@Composable
private fun ReaderSettingsSymbol(tint:Color){
    Canvas(Modifier.size(22.dp)){
        val u=size.minDimension/24f
        val pen=1.65f*u
        listOf(7f to 9f,17f to 15f).forEach{(y,knob)->
            drawLine(tint,Offset(3*u,y*u),Offset((knob-2.6f)*u,y*u),pen,StrokeCap.Round)
            drawCircle(tint,2.6f*u,Offset(knob*u,y*u),style=Stroke(pen))
            drawLine(tint,Offset((knob+2.6f)*u,y*u),Offset(21*u,y*u),pen,StrokeCap.Round)
        }
    }
}

@Composable
private fun ReaderOrientationSymbol(orientation:Int,tint:Color){
    Canvas(Modifier.size(24.dp)){
        val u=size.minDimension/24f
        val pen=1.65f*u
        val style=Stroke(pen,cap=StrokeCap.Round,join=StrokeJoin.Round)
        val landscape=orientation==2
        val w=(if(landscape)18f else 11f)*u
        val h=(if(landscape)11f else 18f)*u
        if(orientation==0){
            // A single centered device with an open rotation cue, not two competing glyphs.
            drawArc(tint,205f,110f,false,topLeft=Offset(1.5f*u,1.5f*u),size=Size(21*u,21*u),style=style)
            drawLine(tint,Offset(20.0f*u,5.1f*u),Offset(20.8f*u,9*u),pen,StrokeCap.Round)
            drawLine(tint,Offset(20.8f*u,9*u),Offset(17f*u,7.7f*u),pen,StrokeCap.Round)
            drawRoundRect(tint,Offset(8*u,7*u),Size(8*u,13*u),CornerRadius(2.2f*u),style=style)
            drawLine(tint,Offset(11*u,17.5f*u),Offset(13*u,17.5f*u),pen,StrokeCap.Round)
        }else{
            drawRoundRect(tint,Offset(center.x-w/2,center.y-h/2),Size(w,h),CornerRadius(2.9f*u),style=style)
            if(landscape)drawLine(tint,Offset(center.x-w/2+2.6f*u,center.y-u),Offset(center.x-w/2+2.6f*u,center.y+u),pen,StrokeCap.Round)
            else drawLine(tint,Offset(center.x-u,center.y+h/2-2.6f*u),Offset(center.x+u,center.y+h/2-2.6f*u),pen,StrokeCap.Round)
        }
    }
}

@Composable
private fun ReaderBrightnessSymbol(auto:Boolean,tint:Color){
    Canvas(Modifier.size(24.dp)){
        val u=size.minDimension/24f
        val pen=1.65f*u
        drawCircle(tint,5.6f*u,style=Stroke(pen))
        for(i in 0..7){
            val rad=i*Math.PI/4.0
            val direction=Offset(kotlin.math.cos(rad).toFloat(),kotlin.math.sin(rad).toFloat())
            drawLine(tint,center+direction*(8.2f*u),center+direction*(10.2f*u),pen,StrokeCap.Round)
        }
        if(auto){
            // Small A indicates automatic brightness without a native filled icon.
            drawLine(tint,Offset(9.9f*u,14.6f*u),Offset(12*u,9.6f*u),1.15f*u,StrokeCap.Round)
            drawLine(tint,Offset(12*u,9.6f*u),Offset(14.1f*u,14.6f*u),1.15f*u,StrokeCap.Round)
            drawLine(tint,Offset(10.8f*u,12.8f*u),Offset(13.2f*u,12.8f*u),1.15f*u,StrokeCap.Round)
        }
    }
}

/** Manual brightness uses one continuous rail. Auto mode never writes a manual level. */
@Composable
private fun ReaderBrightnessControl(l:Library,profile:ReaderProfile,onOrientation:()->Unit){
    val auto=profile.light!=2
    var value by remember(profile.manual){mutableFloatStateOf(profile.manual)}
    val enabledTint=l.host.appearance.readerAccent(l.current.id)
    Row(Modifier.fillMaxWidth().padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(16.dp)).clickable(role=Role.Button){readerFeedback(l);onOrientation()}
            .semantics{contentDescription="屏幕方向";stateDescription=listOf("跟随系统","固定竖屏","固定横屏")[profile.orientation]},contentAlignment=Alignment.Center){
            ReaderOrientationSymbol(profile.orientation,Color.White.copy(.92f))
        }
        ReaderBrightnessRail(value,!auto,enabledTint,Modifier.weight(1f),
            preview={value=it;l.manual=it},
            commit={readerFeedback(l);value=it;changeReaderProfile(l){old->old.copy(manual=it)}},
            cancel={value=it;l.manual=it})
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(16.dp)).clickable(role=Role.Button){
            readerFeedback(l)
            changeReaderProfile(l){it.copy(light=if(auto)2 else 1,manual=value)}
        }.semantics{contentDescription=if(auto)"亮度跟随系统，点击手动调节" else "手动亮度，点击跟随系统"},
            contentAlignment=Alignment.Center){
            ReaderBrightnessSymbol(auto,if(auto)enabledTint else Color.White)
        }
    }
}

internal fun readerBrightnessValue(x:Float,width:Float,inset:Float):Float {
    if(!x.isFinite()||!width.isFinite()||width<=0f)return .65f
    val side=inset.takeIf{it.isFinite()}?.coerceIn(0f,width/2f)?:0f
    val usable=width-2*side
    return if(usable<=0f).65f else (.025f+.975f*((x-side)/usable).coerceIn(0f,1f))
}

@Composable
private fun ReaderBrightnessRail(value:Float,enabled:Boolean,tint:Color,modifier:Modifier,
    preview:(Float)->Unit,commit:(Float)->Unit,cancel:(Float)->Unit){
    val current=value.takeIf{it.isFinite()}?.coerceIn(.025f,1f)?:.65f
    val currentValue by rememberUpdatedState(current)
    val onPreview by rememberUpdatedState(preview)
    val onCommit by rememberUpdatedState(commit)
    val onCancel by rememberUpdatedState(cancel)
    val side=with(androidx.compose.ui.platform.LocalDensity.current){8.dp.toPx()}
    var dragging by remember{mutableStateOf(false)}
    fun setLevel(next:Float):Boolean {
        if(!enabled||!next.isFinite())return false
        onPreview(next.coerceIn(.025f,1f));onCommit(next.coerceIn(.025f,1f));return true
    }
    Box(modifier.height(44.dp).semantics{
        contentDescription="阅读亮度"
        stateDescription=if(enabled)"${(current*100).roundToInt()}%" else "跟随系统"
        progressBarRangeInfo=ProgressBarRangeInfo(current,.025f..1f,0)
        if(enabled)setProgress{setLevel(it)}else disabled()
    }.onKeyEvent{e->
        if(!enabled||e.type!=KeyEventType.KeyDown)false else when(e.key){
            Key.DirectionLeft,Key.DirectionDown->setLevel(currentValue-.05f)
            Key.DirectionRight,Key.DirectionUp->setLevel(currentValue+.05f)
            else->false
        }
    }.focusable(enabled).then(if(!enabled)Modifier else Modifier.pointerInput(side){
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false)
            val start=currentValue
            var completed=false
            dragging=true
            try {
                down.consume();onPreview(readerBrightnessValue(down.position.x,size.width.toFloat(),side))
                while(true){
                    val event=awaitPointerEvent()
                    val change=event.changes.firstOrNull{it.id==down.id}?:break
                    if(change.isConsumed||event.changes.count{it.pressed}>1)break
                    val level=readerBrightnessValue(change.position.x,size.width.toFloat(),side)
                    onPreview(level);change.consume()
                    if(!change.pressed){completed=true;onCommit(level);break}
                }
            }finally{dragging=false;if(!completed)onCancel(start)}
        }
    }),contentAlignment=Alignment.Center){
        Canvas(Modifier.fillMaxSize()){
            val left=side.coerceAtMost(size.width/2)
            val right=(size.width-left).coerceAtLeast(left)
            val x=left+(right-left)*((current-.025f)/.975f)
            drawLine(Color.White.copy(if(enabled).23f else .16f),Offset(left,center.y),Offset(right,center.y),strokeWidth=5.dp.toPx(),cap=StrokeCap.Round)
            if(enabled){
                if(x>left)drawLine(tint,Offset(left,center.y),Offset(x,center.y),strokeWidth=5.dp.toPx(),cap=StrokeCap.Round)
                if(dragging)drawCircle(tint.copy(.15f),10.dp.toPx(),Offset(x,center.y))
                drawCircle(tint,5.5.dp.toPx(),Offset(x,center.y))
            }
        }
        if(enabled&&dragging)Text("${(current*100).roundToInt()}%",Modifier.align(Alignment.TopCenter),color=Color.White.copy(.85f),fontSize=10.sp,lineHeight=11.sp)
    }
}

/** A 44 dp accessible target containing only a slender, continuous warm-white rail. */
@Composable
private fun ReaderProgressRail(
    value: Float, pageCount: Int, modifier: Modifier = Modifier, reduced: Boolean,
    accent:Color=Color(0xfff6e6dd),
    preview: (Float) -> Unit, commit: (Float) -> Unit, cancel: () -> Unit,
) {
    val enabled = pageCount > 1
    val end = (pageCount - 1).coerceAtLeast(0).toFloat()
    val target = value.takeIf { it.isFinite() }?.coerceIn(0f, end) ?: 0f
    var touching by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var drawn by remember { mutableFloatStateOf(target) }
    val onPreview by rememberUpdatedState(preview)
    val onCommit by rememberUpdatedState(commit)
    val onCancel by rememberUpdatedState(cancel)
    val current by rememberUpdatedState(target)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val insetPx = with(density) { 8.dp.toPx() }
    val thumb by animateFloatAsState(if (touching) 4.5f else 3.2f,
        if (reduced) snap() else spring(dampingRatio = 1f, stiffness = 650f), label = "阅读进度触点")
    LaunchedEffect(target, touching, reduced) {
        if (touching || reduced) drawn = target
        else animate(drawn, target, animationSpec = spring(dampingRatio = 1f, stiffness = 680f)) { next, _ ->
            if (!touching) drawn = next.coerceIn(0f, end)
        }
    }
    fun select(next: Float): Boolean {
        if (!enabled || !next.isFinite()) return false
        val clamped = next.coerceIn(0f, end)
        onPreview(clamped)
        onCommit(clamped)
        return true
    }
    Box(
        modifier.height(44.dp)
            .semantics {
                contentDescription = "阅读进度"
                stateDescription = "第 ${target.roundToInt() + 1} 页，共 ${pageCount.coerceAtLeast(1)} 页"
                progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..end.coerceAtLeast(1f),
                    steps = (pageCount-2).coerceAtLeast(0))
                if (enabled) setProgress { select(it) } else disabled()
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || !enabled) false
                else when (event.key) {
                    Key.DirectionLeft, Key.DirectionDown -> select(current.roundToInt().toFloat() - 1f)
                    Key.DirectionRight, Key.DirectionUp -> select(current.roundToInt().toFloat() + 1f)
                    else -> false
                }
            }
            .onFocusChanged { focused = it.isFocused }
            .focusable(enabled)
            .then(if (!enabled) Modifier else Modifier.pointerInput(pageCount, insetPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var committed = false
                    fun track(change: PointerInputChange): Float {
                        val v = readerProgressValue(change.position.x, size.width.toFloat(), insetPx, pageCount)
                        drawn = v
                        onPreview(v)
                        return v
                    }
                    touching = true
                    try {
                        down.consume()
                        track(down)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed || event.changes.count { it.pressed } > 1) break
                            val next = track(change)
                            change.consume()
                            if (!change.pressed) {
                                committed = true
                                onCommit(next)
                                break
                            }
                        }
                    } finally {
                        touching = false
                        if (!committed) onCancel()
                    }
                }
            }),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val left = insetPx.coerceAtMost(size.width / 2f)
            val right = (size.width - left).coerceAtLeast(left)
            val y = center.y
            val x = left + (right-left) * if (end > 0f) (drawn/end).coerceIn(0f,1f) else 0f
            val active = accent
            drawLine(Color.White.copy(alpha = .21f), Offset(left,y), Offset(right,y),
                strokeWidth = 2.8.dp.toPx(), cap = StrokeCap.Round)
            if (enabled) {
                if (x > left) drawLine(active, Offset(left,y), Offset(x,y),
                    strokeWidth = 2.8.dp.toPx(), cap = StrokeCap.Round)
                if ((touching && !reduced) || focused)
                    drawCircle(active.copy(alpha = if (focused) .23f else .13f), 8.dp.toPx(), Offset(x,y))
                drawCircle(active, thumb.dp.toPx(), Offset(x,y))
            }
        }
    }
}

@Composable
private fun ReaderTopAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector, label: String,
    enabled: Boolean = true, action: () -> Unit,
) {
    val tint = Color.White.copy(alpha = if (enabled) .95f else .32f)
    Column(
        Modifier.size(46.dp).clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = action)
            .semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(21.dp), tint = tint)
        Spacer(Modifier.height(1.dp))
        Text(label, color = tint, fontSize = 10.sp, lineHeight = 12.sp)
    }
}

internal fun readerProgressValue(x: Float, width: Float, inset: Float, pageCount: Int): Float {
    if (pageCount <= 1 || !x.isFinite() || !width.isFinite() || width <= 0f) return 0f
    val side = inset.takeIf { it.isFinite() }?.coerceIn(0f, width/2f) ?: 0f
    val span = width - side*2f
    if (span <= 0f) return 0f
    return ((x-side)/span).coerceIn(0f,1f) * (pageCount-1).toFloat()
}

@Composable
private fun rememberReaderForeground(l: Library): Boolean {
    var foreground by remember(l.host) {
        mutableStateOf(l.host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(l.host) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> foreground = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    foreground = false
                    flushReaderProgress(l)
                }
                else -> Unit
            }
        }
        l.host.lifecycle.addObserver(observer)
        onDispose { l.host.lifecycle.removeObserver(observer) }
    }
    return foreground
}

/** Cancel background cache warming when network policy changes, including system Data Saver. */
@Composable
private fun rememberReaderPrefetchAllowed(l: Library, wifiOnly: Boolean, enabled: Boolean): Boolean {
    var allowed by remember(l.host,wifiOnly,enabled) { mutableStateOf(enabled && readerPrefetchAllowed(l,wifiOnly)) }
    DisposableEffect(l.host, wifiOnly, enabled) {
        allowed = enabled && readerPrefetchAllowed(l,wifiOnly)
        val manager = l.host.getSystemService(ConnectivityManager::class.java)
        val handler = Handler(Looper.getMainLooper())
        var alive = true
        fun refresh() { handler.post { if (alive) allowed = enabled && readerPrefetchAllowed(l,wifiOnly) } }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) = refresh()
            override fun onLost(network: android.net.Network) = refresh()
            override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) = refresh()
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context:Context, intent:Intent) = refresh()
        }
        val registered = if (enabled && manager != null)
            runCatching { manager.registerDefaultNetworkCallback(callback); true }.getOrDefault(false)
        else false
        val receiverRegistered = enabled && runCatching {
            l.host.registerReceiver(receiver,IntentFilter(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED),Context.RECEIVER_NOT_EXPORTED)
            true
        }.getOrDefault(false)
        onDispose {
            alive = false
            if (registered) runCatching { manager?.unregisterNetworkCallback(callback) }
            if(receiverRegistered) runCatching { l.host.unregisterReceiver(receiver) }
        }
    }
    return allowed
}
