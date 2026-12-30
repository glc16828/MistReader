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
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.channels.Channel
import kotlin.math.roundToInt

/** The reader owns a neutral, dark glass palette independently from the app
 * theme and cover-derived accent. Detached dialogs cannot sample a RenderNode. */
private val ReaderChromeInk = Color(0xfff0f0f2)
private val ReaderChromeMuted = Color(0xffbfc0c5)
private val ReaderChromeSurface = Color(0xff17171c)

@Composable
private fun readerChromeScheme() = remember {
    darkColorScheme(
        primary=ReaderChromeInk,onPrimary=Color(0xff17171c),
        primaryContainer=Color(0xff414147),onPrimaryContainer=ReaderChromeInk,
        secondary=ReaderChromeMuted,onSecondary=ReaderChromeSurface,
        secondaryContainer=Color(0xff38383e),onSecondaryContainer=ReaderChromeInk,
        surface=ReaderChromeSurface,onSurface=ReaderChromeInk,
        surfaceVariant=Color(0xff323238),onSurfaceVariant=ReaderChromeMuted,
        background=ReaderChromeSurface,onBackground=ReaderChromeInk,
        outline=Color(0xff85858a),outlineVariant=Color(0xff46464c),
        surfaceContainerLowest=ReaderChromeSurface,surfaceContainerLow=ReaderChromeSurface,
        surfaceContainer=ReaderChromeSurface,surfaceContainerHigh=Color(0xff323238),
        surfaceContainerHighest=Color(0xff414147),surfaceTint=Color.Transparent,
    )
}

@Composable
private fun ReaderPanel(l:Library,title:String,close:()->Unit,scrollBody:Boolean=true,
    body:@Composable ColumnScope.()->Unit) {
    if (l.screen != Screen.Reader) {
        Panel(title,close,scrollBody=scrollBody,body=body)
        return
    }
    Panel(title,close,containerColor=ReaderChromeSurface.copy(alpha=if(l.lens).90f else 1f),
        contentColor=ReaderChromeInk,colorScheme=readerChromeScheme(),scrollBody=scrollBody,body=body)
}

@Composable
private fun ReaderChoices(labels:List<String>,selectedIndex:Int,change:(Int)->Unit) {
    val view=androidx.compose.ui.platform.LocalView.current
    val feedback=FeedbackEnabled.current
    Row(Modifier.fillMaxWidth().selectableGroup(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { index,label ->
            val active=index==selectedIndex
            Box(Modifier.weight(1f).heightIn(min=48.dp).clip(RoundedCornerShape(15.dp))
                .background(if(active) accent.copy(.18f) else MaterialTheme.colorScheme.surfaceVariant.copy(.56f))
                .then(if(active)Modifier.border(1.dp,accent.copy(.5f),RoundedCornerShape(15.dp))else Modifier)
                .clickable(role=Role.RadioButton) {
                    if(!active){
                        haptic(view,feedback)
                        change(index)
                    }
                }.semantics { selected=active }.padding(horizontal=4.dp,vertical=9.dp),
                contentAlignment=Alignment.Center) {
                Text(label,color=if(active)accent else MaterialTheme.colorScheme.onSurface,
                    fontSize=13.sp,maxLines=2,textAlign=androidx.compose.ui.text.style.TextAlign.Center,
                    fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun ReaderPictureControls(l:Library, profile:ReaderProfile, beforeModeChange:()->Unit) {
    MaterialTheme(colorScheme=readerChromeScheme()) {
        Column(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),
            verticalArrangement=Arrangement.spacedBy(7.dp)) {
            Text("阅读背景",fontWeight=FontWeight.Medium,fontSize=12.sp,color=ReaderChromeMuted)
            ReaderChoices(listOf("自动","纯黑","纯白"),when(profile.background){0->1;1->2;else->0}) { choice->
                val selected=when(choice){1->0;2->1;else->2}
                if(profile.background!=selected)changeReaderProfile(l){it.copy(background=selected)}
            }
            Text("阅读方式",fontWeight=FontWeight.Medium,fontSize=12.sp,color=ReaderChromeMuted)
            ReaderChoices(listOf("上下滚动","左→右翻页","右→左翻页"),readerModeChoice(profile.mode)) { choice->
                val mode=readerModeFromChoice(choice)
                if(mode!=profile.mode) {
                    beforeModeChange()
                    changeReaderProfile(l){it.copy(mode=mode)}
                }
            }
        }
    }
}

@Composable
fun ReaderDialogs(l: Library) {
    val dismiss = { l.sheet = "" }
    val b = l.current
    when (l.sheet) {
        "reader", "reader-mode", "reading-settings" -> ReaderPanel(l,"阅读设置", dismiss) {
            ReadingSettings43(l)
        }
        "chapters" -> ReaderChapterSheet(l, dismiss)
        "seek" -> ReaderPanel(l,"画页导航", dismiss,scrollBody=false) {
            var text by remember { mutableStateOf((l.pos + 1).toString()) }
            fun jump(i: Int,feedback:Boolean=true) {
                if (i !in l.pages.indices) { l.notify("请输入有效页码"); return }
                if(feedback)readerFeedback(l)
                l.seekReaderPage(i)
                dismiss()
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    text, { text = it.filter { c -> c.isDigit() }.take(7) },
                    modifier = Modifier.weight(1f), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text("页码 1–${l.pages.size}") }
                )
                Link("跳转") { jump((text.toIntOrNull() ?: 0) - 1,feedback=false) }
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
                            remember(l.pages[index],l.incognito) {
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
            ReaderPanel(l,"选择其他图源", dismiss,scrollBody=false) {
                var target by remember(b.id) { mutableStateOf<Book?>(null) }
                val pendingBook=l.pendingAlternativeBook
                val chosen = target
                if(pendingBook!=null){
                    Hint("请选择来自 ${pendingBook.source} 的《${pendingBook.title}》中的对应章节。确认同一作品并匹配章节名时按进度定位，旧阅读记录仍会保留。")
                    Link("返回候选列表") { if(!l.busy){l.cancelAlternativeChapterChoice();target=null} }
                    LazyColumn(Modifier.heightIn(max=390.dp)){
                        items(l.pendingAlternativeChapters){chapter->
                            Row(Modifier.fillMaxWidth().clip(rounded).clickable(enabled=!l.busy){
                                readerFeedback(l)
                                l.migrateTo(pendingBook,chapter,matchConfirmed=l.pendingAlternativeSameWork49,allowMerge=l.pendingAlternativeSameWork49)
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
                        AlternativeMatch.Unverified -> Hint("可能是同一作品，名称或作者信息存在差异。请核对下方封面和作者，仅确认是同一作品时才合并收藏。")
                        AlternativeMatch.Different -> Hint("其他搜索结果，不能确认是同一作品。将独立打开，不迁移原阅读进度。")
                    }
                    if(match==AlternativeMatch.Unverified)Row(verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        Cover(l,b,Modifier.size(45.dp,60.dp).clip(rounded))
                        Column(Modifier.weight(1f)){Small(b.title);Small(b.author.ifBlank{"作者未知"})}
                        Cover(l,chosen,Modifier.size(45.dp,60.dp).clip(rounded))
                        Column(Modifier.weight(1f)){Small(chosen.title);Small(chosen.author.ifBlank{"作者未知"})}
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Link("返回") { if (!l.busy) target = null }
                        if(match==AlternativeMatch.Unverified)Link("仅打开"){if(!l.busy)l.migrateTo(chosen,allowMerge=false)}
                        Spacer(Modifier.weight(1f))
                        Button(onClick = { readerFeedback(l); l.migrateTo(chosen,matchConfirmed=match==AlternativeMatch.Unverified) }, enabled = !l.busy) {
                            Text(if (l.busy) "检查中…" else if(match==AlternativeMatch.Unverified)"确认同一作品" else "确认换源")
                        }
                    }
                } else {
                    Hint("优先展示同一作品，其他结果可手动核对。仅确认作品及章节匹配时迁移进度。")
                    var lookup by remember(b.id){mutableStateOf("")}
                    Row(verticalAlignment=Alignment.CenterVertically){
                        OutlinedTextField(lookup,{lookup=it.take(120)},modifier=Modifier.weight(1f),singleLine=true,label={Text("尝试其他作品名")})
                        Link("查找"){if(!l.findingAlternatives)l.findAlternatives(b,queryOverride=lookup.trim())}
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
            ReaderPanel(l,"我的书签", dismiss,scrollBody=false) {
                val marks = l.marks.filter { sameOwnedBook(it.book,b) }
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
            ReaderPanel(l,"离线阅读", dismiss,scrollBody=false) {
                val available =
                    l.chapters.indices.filter { i ->
                        val key = chapterKey(l.chapters[i])
                        l.saved.none { sameOwnedBook(it.book,b) && chapterKey(it.chapter) == key } &&
                            l.queue.none { sameOwnedBook(it.book,b) && chapterKey(it.chapter) == key }
                    }
                val current = if(l.screen==Screen.Reader)l.part else
                    l.chapters.indexOfFirst { c ->
                        c.url == l.history.find { sameOwnedBook(it.book,b) }?.chapter?.url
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
                            else Small(if (l.queue.any { sameOwnedBook(it.book,b) && chapterKey(it.chapter) == chapterKey(l.chapters[i]) }) "已加入队列" else "已保存")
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
        l.saved.filter { sameOwnedBook(it.book,book) }.map { chapterKey(it.chapter) }.toSet()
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

    ReaderPanel(l,"章节列表 · ${chapters.size}", dismiss,scrollBody=false) {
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
                    reverse = !reverse
                    reposition++
                }
                Link(if (downloadedOnly) "全部章节" else "已下载") {
                    downloadedOnly = !downloadedOnly
                }
                Spacer(Modifier.weight(1f))
                Link("定位当前") {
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
                            if (selected) Icon(Icons.Rounded.Check, "当前章节", Modifier.size(20.dp), tint = accent)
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
    // The reader session owns chrome visibility, not a page request/chapter/layout.
    // RequestId changes every chapter and refresh, so a remember inside Reading would
    // incorrectly show controls after an automatic forward swipe.
    var tools by rememberSaveable { mutableStateOf(true) }
    var quickPanelName by rememberSaveable { mutableStateOf(ReaderQuickPanel.None.name) }
    val quickPanel=ReaderQuickPanel.entries.firstOrNull{it.name==quickPanelName}?:ReaderQuickPanel.None
    fun closeQuickPanel(){quickPanelName=ReaderQuickPanel.None.name}
    LaunchedEffect(l.sheet) { if(l.sheet.isNotEmpty())closeQuickPanel() }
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
        if (l.busy && l.pages.isEmpty()) {
            var visible by remember{mutableStateOf(false)}
            LaunchedEffect(l.busy){delay(180L);visible=true}
            if(visible){
                val ink=if(profile.background==1)Color.Black else Color.White
                Column(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(16.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Text("正在读取画页…",color=ink.copy(.85f),fontSize=12.sp)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(Modifier.width(100.dp),color=ink,trackColor=Color.Transparent)
                }
            }
        }
        else if (l.error.isNotEmpty() && l.pages.isEmpty()) {
            val ink=if(profile.background==1)Color.Black else Color.White
            val colors=ButtonDefaults.textButtonColors(contentColor=ink)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(l.error, color = ink)
                TextButton(onClick={readerFeedback(l);l.retryReaderLoad()},colors=colors){Text("重试")}
                if (l.current.sid.isNotBlank() && !l.offlineOnly) TextButton(onClick={readerFeedback(l);
                    l.sheet = "alternatives"
                    l.findAlternatives(l.current)
                },colors=colors){Text("换源")}
                TextButton(onClick={readerFeedback(l);l.sheet="chapters"},colors=colors){Text("章节列表")}
                TextButton(onClick={readerFeedback(l);l.back()},colors=colors){Text("返回")}
            }
        } else if (l.pages.isNotEmpty()) {
            val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
            // Keep the chrome mounted across chapter requests. Only the actual
            // page-list state below is keyed to layout/request changes.
            Reading(l, landscape, foreground, tools, quickPanel,
                onQuickPanel={quickPanelName=quickPanel.toggled(it).name},
                onToggleTools={tools=!tools;if(!tools)closeQuickPanel()},
                onHideTools={tools=false;closeQuickPanel()})
            // An already-warmed chapter may commit within one frame. Do not
            // flash a loading bar for such short requests.
            var showLoading by remember{mutableStateOf(false)}
            LaunchedEffect(l.busy) {
                if(l.busy){delay(160);showLoading=true}else showLoading=false
            }
            if(showLoading && l.busy) LinearProgressIndicator(
                Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                color=ReaderChromeInk,trackColor=Color.Transparent)
        }
    }
}

@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
private fun Reading(l: Library, landscape: Boolean, foreground:Boolean,tools:Boolean,
    quickPanel:ReaderQuickPanel,onQuickPanel:(ReaderQuickPanel)->Unit,onToggleTools:()->Unit,onHideTools:()->Unit) {
    val book=l.current
    val bookId=book.id
    val revision=l.readerWindowRevision
    val readRequest=l.requestId
    val profile=readerState(l).profile.withGlobalReaderOptions(l.readerAutoCrop,l.readerVolumePaging,l.readerAlwaysOn)
    val single=profile.mode!=0
    val rtl=readerRtl(profile.mode)
    val double=readerUsesDouble(profile.mode,landscape)
    val chapter=l.chapters.getOrNull(l.part)?:return
    val images=l.pages
    val fingerprint=remember(book.sid,l.providers){l.chapterCacheSourceFingerprint(book)}
    // An explicit refresh/chapter selection/source switch resets the window.
    // A logical chapter crossing only changes requestId, preserving viewport identity.
    var window by remember(bookId,revision,fingerprint,l.incognito,l.offlineOnly){
        mutableStateOf(ReaderWindow49(listOf(ReaderSlice49(l.part,chapter,images,
            images.firstOrNull()?.let(l::readerSourceProofFor)?.second))))
    }
    val rows=remember(window){window.pages()}
    val rowsByKey=remember(rows){rows.associateBy{it.key}}
    val spreads=remember(window,double,profile.coverSingle){window.spreads(double,profile.coverSingle)}
    val groupsByKey=remember(spreads){spreads.associateBy{it.first().key}}
    val layout=ReaderLayoutIdentity(revision,profile.mode,double,profile.coverSingle)
    val start=remember(layout,bookId){l.pos.coerceIn(images.indices)}
    val startKey=remember(layout,bookId){"${l.part}:$start"}
    val startOffset=remember(layout,bookId){
        if(single)0 else readerState(l).stripAnchor?.takeIf{it.request==readRequest&&it.page==start}
            ?.offset ?: l.scrollOffset.coerceAtLeast(0)
    }
    val list=key(layout,bookId){
        rememberLazyListState(rows.indexOfFirst{it.key==startKey}.coerceAtLeast(0),startOffset)
    }
    val pager=key(layout,bookId){
        rememberPagerState(spreads.indexOfFirst{group->group.any{it.key==startKey}}.coerceAtLeast(0)){spreads.size}
    }
    LaunchedEffect(layout){if(!single)readerState(l).stripAnchor=null}
    val scope=key(layout,bookId){rememberCoroutineScope()}
    val palettes=remember(bookId,revision,l.incognito){mutableStateMapOf<String,Color>()}
    val decoded=remember(bookId,revision,l.incognito){mutableStateMapOf<String,Boolean>()}
    val refreshedPages=remember(bookId,revision){mutableSetOf<String>()}
    val currentKey="${l.part}:${l.pos.coerceIn(images.indices)}"
    val palette=palettes[currentKey]?:readerState(l).panelBackground
    val backColor by animateColorAsState(
        targetValue=when(profile.background){1->Color.White;2->palette;else->Color.Black},
        animationSpec=if(l.reduce)snap()else tween(280),label="阅读背景颜色")
    val panelBackground=when(profile.background){1->Color.White;2->palette;else->Color.Black}
    SideEffect{readerState(l).panelBackground=panelBackground}
    val fadeText=if(backColor.luminance()>.5f)Color.Black else Color.White
    val readerScrolling by remember(list,pager,single){derivedStateOf{
        if(single)pager.isScrollInProgress else list.isScrollInProgress
    }}
    val statusLuminance=palettes[currentKey]?.luminance() ?: when(profile.background){
        1->1f;0->0f;else->Float.NaN
    }
    var statusLight by remember(bookId){mutableStateOf(readerStatusUsesDarkIcons(statusLuminance))}
    LaunchedEffect(statusLuminance,readerScrolling,l.readerShowStatusBar){
        // Do not sample/transit while artwork moves. Only a stable, clearly
        // different visible tone can change transparent system-bar icon contrast.
        if(!readerScrolling && l.readerShowStatusBar){
            delay(700L)
            statusLight=readerStatusHysteresis(statusLuminance,statusLight)
        }
    }
    SideEffect{if(l.readerShowStatusBar)l.host.setReaderBarsLight(statusLight)}
    val canPrefetch=rememberReaderPrefetchAllowed(l,profile.wifiPreload,foreground)
    var moving by remember(layout,bookId){mutableStateOf<Job?>(null)}
    var loadingAdjacent by remember(layout,bookId){mutableIntStateOf(0)}
    var sliding by remember(layout,bookId){mutableStateOf<Float?>(null)}
    var seekGeneration by remember(layout,bookId){mutableIntStateOf(0)}

    // Layout keys, not mutable indices, are authoritative during insertions.
    // Compose keeps the first visible key (and its pixel offset) when prepending.
    fun visibleKeys():List<String> =
        if(single)pager.layoutInfo.visiblePagesInfo.flatMap{info->(info.key as? String)?.let{groupsByKey[it]}?.map{it.key}.orEmpty()}
        else list.layoutInfo.visibleItemsInfo.filter{info->
            info.offset<list.layoutInfo.viewportEndOffset&&info.offset+info.size>list.layoutInfo.viewportStartOffset
        }.mapNotNull{it.key as? String}.filter{it in rowsByKey}
    fun visiblePosition():ReaderWindowPosition49? {
        if(single){
            val group=pager.layoutInfo.visiblePagesInfo.firstOrNull{it.index==pager.settledPage}
                ?.let{info->(info.key as? String)?.let{groupsByKey[it]}} ?: return null
            val item=group.firstOrNull{it.slice.part==l.part&&it.index==l.pos} ?: group.first()
            return ReaderWindowPosition49(item)
        }
        val info=list.layoutInfo.visibleItemsInfo.firstOrNull{it.index==list.firstVisibleItemIndex}
            ?: return null
        val page=(info.key as? String)?.let{rowsByKey[it]} ?: if(info.key=="reader-window-footer")rows.lastOrNull() else null
        return page?.let{ReaderWindowPosition49(it,if(info.key==it.key)list.firstVisibleItemScrollOffset else 0)}
    }
    fun terminalVisibleDecoded():Boolean =
        "${l.part}:${l.pages.lastIndex}".let{it in visibleKeys()&&decoded[it]==true}
    fun saveVisibleHistory(){
        l.saveHistory(if(terminalVisibleDecoded())l.pages.lastIndex else l.pos,terminalVisibleDecoded=terminalVisibleDecoded())
    }
    fun syncVisiblePosition(position:ReaderWindowPosition49?,keys:List<String>):Boolean {
        if(position==null||l.screen!=Screen.Reader||l.readerWindowRevision!=revision||
            l.current.id!=bookId||l.current.sid!=book.sid||l.sheet.isNotBlank()||l.busy)return false
        val item=position.page
        val changed=item.slice.part!=l.part||item.index!=l.pos
        if(item.slice.part!=l.part){
            storeReaderScrollFor(l,bookId,l.chapters.getOrNull(l.part)?:return false,l.pos,l.scrollOffset)
            saveVisibleHistory()
        }
        if(!l.activateReaderWindowPage(book,revision,item.slice,item.index,position.offset))return false
        if(keys.any{key->rowsByKey[key]?.slice?.part==l.part&&decoded[key]==true})l.noteActualReading()
        // Page/terminal evidence updates immediately; pixel offsets are coalesced below.
        if(changed || (terminalVisibleDecoded() && chapterKey(item.slice.chapter) !in l.bookMeta[bookId]?.read.orEmpty()))
            saveVisibleHistory()
        return true
    }
    val latestPosition by rememberUpdatedState<()->ReaderWindowPosition49?>{visiblePosition()}
    val latestVisibleKeys by rememberUpdatedState<()->List<String>>{visibleKeys()}
    val latestSync by rememberUpdatedState<(ReaderWindowPosition49?,List<String>)->Boolean>{p,keys->syncVisiblePosition(p,keys)}
    LaunchedEffect(layout,bookId,foreground){
        if(foreground)snapshotFlow{
            // Reading decoded state in the snapshot is necessary even when the
            // first actual image appears without a scroll/key change.
            val p=latestPosition()
            val visible=latestVisibleKeys()
            Triple(p,visible,visible.map{decoded[it]} ) to (l.busy to l.sheet)
        }.distinctUntilChanged().collect{event->latestSync(event.first.first,event.first.second)}
    }
    LaunchedEffect(layout,bookId,foreground){
        if(foreground)snapshotFlow{Triple(l.part,l.pos,l.scrollOffset)}.distinctUntilChanged().debounce(350L)
            .collect{(part,page,offset)->
                if(l.screen==Screen.Reader&&l.readerWindowRevision==revision&&l.current.id==bookId)
                    l.chapters.getOrNull(part)?.let{storeReaderScrollFor(l,bookId,it,page,offset)}
            }
    }
    fun captureVisiblePosition():Pair<Int,Int>{
        seekGeneration++
        moving?.cancel()
        sliding=null
        syncVisiblePosition(visiblePosition(),visibleKeys())
        if(l.readerWindowRevision==revision&&l.current.id==bookId)
            l.chapters.getOrNull(l.part)?.let{storeReaderScrollFor(l,bookId,it,l.pos,l.scrollOffset)}
        l.flushHistory()
        flushReaderProgress(l)
        return l.pos to l.scrollOffset
    }
    val latestCapture by rememberUpdatedState<()->Pair<Int,Int>>{captureVisiblePosition()}
    DisposableEffect(l.host,layout,bookId){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE&&l.readerWindowRevision==revision&&l.current.id==bookId)latestCapture()
        }
        l.host.lifecycle.addObserver(observer)
        onDispose{
            l.host.lifecycle.removeObserver(observer)
            // Position writes are already coalesced by ReaderProgressCache.
            // Never write an old viewport over a new chapter request.
            flushReaderProgress(l)
        }
    }
    fun refreshCurrent(){
        val (page,offset)=captureVisiblePosition()
        l.read(l.part,page,offset,refresh=true)
    }
    fun switchSource(){
        captureVisiblePosition()
        l.sheet="alternatives"
        l.findAlternatives(l.current)
    }

    fun acceptSlice(slice:ReaderSlice49){
        if(l.readerWindowRevision!=revision||l.current.id!=bookId||l.screen!=Screen.Reader||
            l.chapters.getOrNull(slice.part)!=slice.chapter||slice.part !in (l.part-1)..(l.part+2))return
        if(slice.sourceFingerprint!=null&&l.chapterCacheSourceFingerprint(book)!=slice.sourceFingerprint)return
        window=window.add(slice)
    }
    val latestAccept by rememberUpdatedState<(ReaderSlice49)->Unit>{acceptSlice(it)}
    // Window and decode/palette state stay bounded, with stable visible keys.
    LaunchedEffect(layout,bookId,readerScrolling,l.part){
        if(!readerScrolling){
            val visible=latestVisibleKeys().mapNotNull{rowsByKey[it]?.slice?.part}.toSet()
            window=window.retain(l.part,visible)
            val valid=window.pages().mapTo(hashSetOf()){it.key}
            palettes.keys.toList().filterNot{it in valid}.forEach{palettes.remove(it)}
            decoded.keys.toList().filterNot{it in valid}.forEach{decoded.remove(it)}
            refreshedPages.retainAll(valid)
        }
    }
    suspend fun seekToKey(key:String,previousTail:Boolean=false,animated:Boolean=true){
        // New window metadata may arrive on the frame after the swipe. Give
        // Compose a remeasure before issuing an explicit page request.
        withFrameNanos{}
        withFrameNanos{}
        if(l.readerWindowRevision!=revision||l.current.id!=bookId||l.screen!=Screen.Reader)return
        if(single){
            val groups=window.spreads(double,profile.coverSingle)
            val i=groups.indexOfFirst{group->group.any{it.key==key}}
            if(i>=0&&i<pager.pageCount){
                if(animated&&!l.reduce&&profile.animation!=1)pager.animateScrollToPage(i)
                else pager.scrollToPage(i)
            }
        }else{
            val all=window.pages()
            val i=all.indexOfFirst{it.key==key}
            if(i<0)return
            if(previousTail && i+1<all.size){
                // Starting from the following chapter, move back into the real
                // bottom of the preceding page rather than showing its top.
                list.scrollToItem(i+1)
                list.scrollBy(-maxOf(1,list.layoutInfo.viewportSize.height)*.72f)
            }else if(animated&&!l.reduce)list.animateScrollToItem(i)
            else list.scrollToItem(i)
        }
        latestSync(latestPosition(),latestVisibleKeys())
    }
    fun seekAdjacent(direction:Int):Boolean{
        if(direction !in listOf(-1,1)||loadingAdjacent!=0||l.busy||l.sheet.isNotBlank()||
            l.readerWindowRevision!=revision)return false
        val from=l.part
        val target=from+direction
        if(target !in l.chapters.indices)return false
        loadingAdjacent=direction
        moving?.cancel()
        moving=scope.launch{
            fun fallback(error:Throwable):Boolean{
                if(l.part!=from||l.readerWindowRevision!=revision||l.current.id!=bookId||l.sheet.isNotBlank()||
                    l.chapterCacheSourceFingerprint(book)!=fingerprint)return false
                val available=l.providers.any{it.id==book.sid&&it.active&&it.readUsable}
                if(!forwardWindowSmartFallback(direction,l.readerSmartSwitch,l.incognito,l.offlineOnly,available,error))return false
                // Only a failed forward edge uses the established bounded
                // foreground read/smart-switch path. It retains the old frame.
                syncVisiblePosition(visiblePosition(),visibleKeys())
                l.flushHistory()
                flushReaderProgress(l)
                l.read(target)
                return true
            }
            try{
                val existing=window.slices.firstOrNull{it.part==target}
                val slice=existing?:l.readerWindowSlice(target,book,revision,allowNetwork=true)
                ensureActive()
                if(l.part!=from||l.readerWindowRevision!=revision||l.current.id!=bookId||l.sheet.isNotBlank())return@launch
                if(slice==null){
                    if(!fallback(java.io.IOException("相邻章节暂无可读画页")))
                        l.notify(if(direction<0)"上一话暂无可读画页，可打开章节列表重试" else "下一话暂无可读画页")
                    return@launch
                }
                latestAccept(slice)
                if(window.slices.none{it.part==target})return@launch
                val page=if(direction>0)0 else slice.paths.lastIndex
                val key="$target:$page"
                seekToKey(key,previousTail=direction<0&&!single,animated=existing!=null)
            }catch(e:CancellationException){throw e}
             catch(e:Exception){if(!fallback(e))l.notify("章节加载失败：${sourceDiagnostic(e.message)}，已保留当前画面")}
            finally{loadingAdjacent=0}
        }
        return true
    }
    fun move(i:Int,onDone:()->Unit={}){
        if(i !in l.pages.indices){
            if(i>=l.pages.size&&l.part<l.chapters.lastIndex)seekAdjacent(1)
            else if(i<0&&l.part>0)seekAdjacent(-1)
            else l.notify(if(i<0)"已是第一页" else "已是最后一页")
            onDone()
            return
        }
        val key="${l.part}:$i"
        moving?.cancel()
        moving=scope.launch{
            try{seekToKey(key,animated=single)}finally{onDone()}
        }
    }
    fun step(delta:Int){
        seekGeneration++
        sliding=null
        if(!single){move(l.pos+delta);return}
        val currentIndex=spreads.indexOfFirst{group->group.any{it.key=="${l.part}:${l.pos}"}}
        val target=spreads.getOrNull(currentIndex+delta)?.firstOrNull()
        if(target==null){move(if(delta<0)-1 else l.pages.size);return}
        if(target.slice.part==l.part)move(target.index)
        else seekAdjacent(delta.coerceIn(-1,1))
    }
    fun toggleTools()=onToggleTools()
    fun tapPage(x:Float,y:Float){
        if(!single||profile.tapZones==2){toggleTools();return}
        if(profile.tapZones==1)when{y<.25f->step(-1);y>.75f->step(1);else->toggleTools()}
        else when{x<.28f->step(if(rtl)1 else -1);x>.72f->step(if(rtl)-1 else 1);else->toggleTools()}
    }
    val latestStep by rememberUpdatedState<(Int)->Unit>{step(it)}
    LaunchedEffect(foreground){if(foreground)l.host.keys.collect{latestStep(it)}}

    // Reuse already-warmed chapter metadata (and saved local neighbours)
    // without waiting on bytes. Private sessions never consult the disk cache.
    val activePart=l.part
    val catalog=l.chapters
    LaunchedEffect(layout,bookId,activePart,catalog,l.incognito,l.offlineOnly,l.saved,foreground,fingerprint){
        if(!foreground||l.incognito)return@LaunchedEffect
        for(index in listOf(activePart-1,activePart+1,activePart+2)){
            if(index !in catalog.indices||window.slices.any{it.part==index})continue
            try{l.readerWindowSlice(index,book,revision,allowNetwork=false)?.let{latestAccept(it)}}
            catch(e:CancellationException){throw e}catch(_:Exception){/* manually retry at boundary */}
        }
    }
    // Current chapter page look-ahead. The separate rolling worker continues
    // warming two upcoming chapters while keeping the preceding slice protected.
    LaunchedEffect(readRequest,l.pos,profile.preload,profile.wifiPreload,profile.crop,profile.wide,single,foreground,canPrefetch,l.incognito){
        if(foreground&&!l.incognito&&l.readerRefreshRequestId!=readRequest&&profile.preload>0&&canPrefetch){
            delay(220)
            for(i in l.pos+1..minOf(images.lastIndex,l.pos+profile.preload)){
                if(!isActive||l.requestId!=readRequest||!readerPrefetchAllowed(l,profile.wifiPreload))break
                if(!l.offlineOnly&&images[i].startsWith("/img?"))
                    l.host.images.execute(readerImageRequest(l,images[i],profile,single,prefetch=true))
            }
        }
    }
    val nextChapters=remember(catalog,activePart,l.saved,bookId){
        upcomingChapters(catalog.size,activePart).map{catalog[it]}.filter{next->
            l.saved.none{sameOwnedBook(it.book,book)&&chapterKey(it.chapter)==chapterKey(next)}
        }
    }
    LaunchedEffect(readRequest,fingerprint,nextChapters,profile.chapterPreload,profile.wifiPreload,
        profile.crop,profile.background,single,foreground,canPrefetch,l.incognito,l.offlineOnly,l.cacheLimitMb){
        if(!foreground||l.incognito||l.offlineOnly||!profile.chapterPreload||fingerprint==null||
            nextChapters.isEmpty()||!canPrefetch)return@LaunchedEffect
        delay(350L)
        if(!readerPrefetchAllowed(l,profile.wifiPreload))return@LaunchedEffect
        coroutineScope{
            val leads=Channel<Pair<Chapter,String>>(2)
            launch{
                for((next,path) in leads){
                    if(l.readerWindowRevision!=revision||l.current.id!=bookId||l.incognito)break
                    val index=catalog.indexOf(next)
                    if(index<0)continue
                    // Warm only the next leading decoded bitmap; the remainder
                    // stays in the byte cache and is decoded as it becomes visible.
                    if(index==activePart+1)warmDecodedReaderLead(l,path,profile,single)
                    try{l.readerWindowSlice(index,book,revision,allowNetwork=false)?.let{latestAccept(it)}}
                    catch(e:CancellationException){throw e}catch(_:Exception){}
                }
            }
            try{
                val protected=(window.slices.filter{it.part in (activePart-1)..activePart}.flatMap{it.paths}+images).distinct()
                rollingChapterCache(l).prefetchWithLead(book,nextChapters,fingerprint,protected,
                    rollingChapterBudgetMb(l.cacheLimitMb),allowNetwork={readerPrefetchAllowed(l,profile.wifiPreload)},
                    onLeadReady={next,path->leads.trySend(next to path)}){next->l.fetchChapterForCache(book,next)}
            }finally{leads.close()}
        }
        // A failed lead can still yield a complete safe metadata record.
        for(index in listOf(activePart+1,activePart+2)){
            if(index !in catalog.indices||window.slices.any{it.part==index})continue
            try{l.readerWindowSlice(index,book,revision,allowNetwork=false)?.let{latestAccept(it)}}
            catch(e:CancellationException){throw e}catch(_:Exception){}
        }
    }

    val latestAdjacent by rememberUpdatedState<(Int)->Boolean>{seekAdjacent(it)}
    @Composable fun WindowPage(page:ReaderWindowPage49,modifier:Modifier=Modifier,pane:Int=0,panes:Int=1){
        val first=rows.firstOrNull()?.key==page.key
        val last=rows.lastOrNull()?.key==page.key
        ReaderPage(l,page.path,profile,single,modifier.testTag("reader-window-page:${page.key}"),foreground=foreground,
            forceRefresh=l.readerRefreshRequestId==readRequest&&page.slice.part==l.part&&page.key !in refreshedPages,
            onFresh={refreshedPages+=page.key},
            onTap={x,y->if(single)tapPage((pane+x)/panes,y)else toggleTools()},
            onSwitchSource={switchSource()},
            onEndSwipe=if(last&&page.slice.part<catalog.lastIndex)({
                if(if(single)!pager.canScrollForward else !list.canScrollForward)latestAdjacent(1)
            })else null,
            onStartSwipe=if(first&&page.slice.part>0)({
                if(if(single)!pager.canScrollBackward else !list.canScrollBackward)latestAdjacent(-1)
            })else null,
            activeChapter=page.slice.part==l.part,
            onPalette={palettes[page.key]=it},onBodyDrag=onHideTools,onDecode={decoded[page.key]=it})
    }
    @Composable fun Spread(index:Int){
        val group=spreads[index].let{if(rtl&&it.size>1)it.asReversed()else it}
        Row(Modifier.fillMaxSize()){
            group.forEachIndexed{pane,page->
                WindowPage(page,Modifier.weight(1f).fillMaxHeight(),pane,group.size)
            }
        }
    }

    val hideToolsLatest by rememberUpdatedState(onHideTools)
    val userDragDirection=remember(layout,bookId){intArrayOf(0)}
    val bodyDragConnection=remember(layout,bookId){
        object:NestedScrollConnection{
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
                if(source==NestedScrollSource.UserInput){
                    val d=consumed+available
                    if(readerBodyDrag(d.x,d.y,single,profile.mode,.01f)){
                        hideToolsLatest()
                        if(!single&&moving?.isActive!=true)userDragDirection[0]=if(d.y<0)1 else -1
                    }
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(layout,bookId,foreground){
        if(single||!foreground)return@LaunchedEffect
        snapshotFlow{Triple(list.isScrollInProgress,list.canScrollForward,list.canScrollBackward)}
            .distinctUntilChanged().collect{(scrolling,forward,backward)->
                if(!scrolling){
                    val direction=userDragDirection[0];userDragDirection[0]=0
                    if(direction!=0&&moving?.isActive!=true&&loadingAdjacent==0&&l.sheet.isBlank()&&
                        ((direction==1&&!forward)||(direction==-1&&!backward)))latestAdjacent(direction)
                }
            }
    }
    Layered(
        l,
        // Use static dark glass while pages scroll or the quick control expands.
        // The live optical layer is sampled only when controls and artwork settle.
        capture=tools && l.sheet.isBlank() && !readerScrolling && quickPanel==ReaderQuickPanel.None,
        body = {
            Box(Modifier.fillMaxSize().background(backColor).nestedScroll(bodyDragConnection).testTag("reader-artwork")) {
                key(layout,bookId){
                    if(single)HorizontalPager(
                        state=pager,reverseLayout=rtl,modifier=Modifier.fillMaxSize(),
                        key={index->spreads[index].first().key}){Spread(it)}
                    else LazyColumn(state=list,verticalArrangement=Arrangement.spacedBy(if(profile.gap)8.dp else 0.dp)){
                        items(rows,key={it.key}){page->WindowPage(page)}
                        item(key="reader-window-footer"){
                            Box(Modifier.fillMaxWidth().padding(top=8.dp,bottom=50.dp),contentAlignment=Alignment.Center){
                                TextButton(onClick={
                                    if(window.slices.last().part<catalog.lastIndex)seekAdjacent(1)else l.back()
                                },enabled=!l.busy&&loadingAdjacent==0,
                                    colors=ButtonDefaults.textButtonColors(contentColor=fadeText)){
                                    Text(when{
                                        loadingAdjacent==1->"正在加载下一话…"
                                        window.slices.last().part<catalog.lastIndex->"下一话"
                                        else->"已读完 · 返回目录"
                                    })
                                }
                            }
                        }
                    }
                }
                if(loadingAdjacent!=0){
                    Text(if(loadingAdjacent<0)"正在加载上一话…" else "正在加载下一话…",
                        Modifier.align(if(loadingAdjacent<0)Alignment.TopCenter else Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp)
                            .background(Color.Black.copy(.65f),RoundedCornerShape(12.dp)).padding(horizontal=12.dp,vertical=6.dp),
                        color=Color.White,fontSize=11.sp)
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
                        Modifier.align(Alignment.TopCenter).testTag("reader-top-chrome"),
                        enter = if (l.reduce) EnterTransition.None else fadeIn(tween(180)) + slideInVertically(spring(dampingRatio = 1f, stiffness = 550f)) { -it / 3 },
                        exit = if (l.reduce) ExitTransition.None else fadeOut(tween(135)) + slideOutVertically(tween(160)) { -it / 3 },
                    ) {
                        Glass(Modifier.widthIn(max = 600.dp).fillMaxWidth(), true, 24.dp) {
                            Row(
                                Modifier.fillMaxWidth().padding(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Tool(Icons.Rounded.ArrowBack, "返回") { captureVisiblePosition(); l.back() }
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
                        Modifier.align(Alignment.BottomCenter).testTag("reader-bottom-chrome"),
                        enter = if (l.reduce) EnterTransition.None else fadeIn(tween(180)) + slideInVertically(spring(dampingRatio = 1f, stiffness = 550f)) { it / 3 },
                        exit = if (l.reduce) ExitTransition.None else fadeOut(tween(135)) + slideOutVertically(tween(160)) { it / 3 },
                    ) {
                        Glass(Modifier.widthIn(max = 580.dp).fillMaxWidth(), true, 28.dp) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 4.dp)) {
                                Column(Modifier.fillMaxWidth().animateContentSize(
                                    animationSpec=if(l.reduce)snap()else tween(160),
                                    alignment=Alignment.BottomCenter)) {
                                    when(quickPanel) {
                                        ReaderQuickPanel.Screen -> ReaderBrightnessControl(l,profile)
                                        ReaderQuickPanel.Picture -> ReaderPictureControls(l,profile) {
                                            val (page,offset)=captureVisiblePosition()
                                            if(profile.mode==0)readerState(l).stripAnchor=ReaderStripAnchor(readRequest,page,offset)
                                        }
                                        ReaderQuickPanel.None -> Unit
                                    }
                                    if(quickPanel!=ReaderQuickPanel.None)ReaderChromeDivider()
                                }
                                Row(Modifier.fillMaxWidth().padding(horizontal=7.dp),
                                    verticalAlignment=Alignment.CenterVertically) {
                                    ReaderProgressRail(
                                        value = sliding ?: l.pos.toFloat(),
                                        pageCount = images.size,
                                        modifier = Modifier.weight(1f),
                                        reduced = l.reduce,
                                        accent=ReaderChromeInk,
                                        preview = { seekGeneration++; moving?.cancel(); sliding = it },
                                        commit = { target ->
                                            val page = target.roundToInt().coerceIn(images.indices)
                                            if(page!=l.pos)readerFeedback(l)
                                            sliding = page.toFloat()
                                            val generation = seekGeneration
                                            move(page) { if (seekGeneration == generation) sliding = null }
                                        },
                                        cancel = { seekGeneration++; sliding = null },
                                    )
                                    Row(
                                        Modifier.clip(RoundedCornerShape(14.dp))
                                            .clickable(role=Role.Button) {
                                                readerFeedback(l);captureVisiblePosition();l.sheet="seek"
                                            }
                                            .semantics{contentDescription="画页导航"}
                                            .heightIn(min=44.dp)
                                            .padding(horizontal=5.dp),
                                        verticalAlignment=Alignment.CenterVertically,
                                    ) {
                                        Text("${(sliding?.roundToInt() ?: l.pos).coerceIn(images.indices) + 1} / ${images.size}",
                                            color=ReaderChromeInk,fontSize=12.sp,maxLines=1)
                                        Icon(Icons.Rounded.GridView,null,Modifier.padding(start=4.dp).size(14.dp),
                                            tint=ReaderChromeMuted)
                                    }
                                }
                                ReaderChromeDivider()
                                Row(Modifier.fillMaxWidth().padding(vertical=2.dp),
                                    horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                                    ReaderBottomAction("章节",Modifier.weight(1f),
                                        icon={Icon(Icons.Rounded.List,null,Modifier.size(22.dp),tint=it)}) {
                                        readerFeedback(l);captureVisiblePosition();l.sheet="chapters"
                                    }
                                    ReaderBottomAction("屏幕",Modifier.weight(1f),quickPanel==ReaderQuickPanel.Screen,
                                        icon={ReaderBrightnessSymbol(false,it)}) {
                                        readerFeedback(l);onQuickPanel(ReaderQuickPanel.Screen)
                                    }
                                    ReaderBottomAction("画面",Modifier.weight(1f),quickPanel==ReaderQuickPanel.Picture,
                                        icon={Icon(Icons.Rounded.Image,null,Modifier.size(22.dp),tint=it)}) {
                                        readerFeedback(l);onQuickPanel(ReaderQuickPanel.Picture)
                                    }
                                    ReaderBottomAction("设置",Modifier.weight(1f),
                                        icon={ReaderSettingsSymbol(it)}) {
                                        readerFeedback(l);captureVisiblePosition();l.sheet="reading-settings"
                                    }
                                }
                            }
                        }
                    }
                    if(!tools&&!l.readerShowStatusBar&&(l.readerShowTime||l.readerShowPageNumber))
                        ReaderQuietIndicators(l,foreground,l.pos+1,images.size,fadeText,Modifier.align(Alignment.BottomCenter))
                }
            }
        },
    )
}


@Composable
private fun ReaderQuietIndicators(l:Library,foreground:Boolean,page:Int,total:Int,ink:Color,modifier:Modifier){
    var time by remember{mutableStateOf("")}
    LaunchedEffect(l.readerShowTime,foreground){
        if(l.readerShowTime&&foreground){
            val formatter=android.text.format.DateFormat.getTimeFormat(l.host)
            while(isActive){
                val now=System.currentTimeMillis()
                time=formatter.format(java.util.Date(now))
                delay((60_000L-now%60_000L).coerceAtLeast(1L))
            }
        }
    }
    val shadow=Shadow(if(ink==Color.Black)Color.White.copy(.85f)else Color.Black.copy(.85f),Offset(0f,1f),3f)
    val style=androidx.compose.ui.text.TextStyle(color=ink,fontSize=11.sp,shadow=shadow)
    Row(modifier.fillMaxWidth().padding(horizontal=4.dp,vertical=2.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.weight(1f)){
            if(l.readerShowTime&&time.isNotBlank())Text(time,style=style,modifier=Modifier.testTag("reader-quiet-time"))
        }
        if(l.readerShowPageNumber)Text("$page / $total",style=style,modifier=Modifier.testTag("reader-quiet-page"))
    }
}

private fun readerFeedback(l:Library){
    haptic(l)
}

internal fun readerStatusUsesDarkIcons(luminance:Float):Boolean =
    luminance.isFinite() && luminance >= .18f

internal fun readerStatusHysteresis(luminance:Float,previous:Boolean):Boolean = when {
    !luminance.isFinite()->previous
    luminance>=.25f->true
    luminance<=.12f->false
    else->previous
}

@Composable
private fun ReaderChromeDivider(){
    Box(Modifier.fillMaxWidth().padding(horizontal=12.dp).height(1.dp)
        .background(Color.White.copy(.12f)))
}

@Composable
private fun ReaderBottomAction(label:String,modifier:Modifier=Modifier,active:Boolean=false,
    icon:@Composable (Color)->Unit,action:()->Unit) {
    val tint=ReaderChromeInk
    Column(modifier.height(48.dp).clip(RoundedCornerShape(15.dp))
        .background(if(active)Color.White.copy(.14f)else Color.Transparent)
        .clickable(role=Role.Button,onClick=action)
        .semantics { contentDescription=label;selected=active },
        horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.Center) {
        icon(tint)
        Spacer(Modifier.height(1.dp))
        Text(label,color=tint,fontSize=11.sp,lineHeight=14.sp,maxLines=1)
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
private fun ReaderBrightnessControl(l:Library,profile:ReaderProfile){
    val auto=profile.light!=2
    var value by remember(profile.manual){mutableFloatStateOf(profile.manual)}
    val enabledTint=ReaderChromeInk
    Row(Modifier.fillMaxWidth().padding(start=12.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
        ReaderBrightnessRail(value,!auto,enabledTint,Modifier.weight(1f),
            preview={value=it;l.manual=it},
            commit={level->
                value=level
                if(kotlin.math.abs(level-profile.manual)>=.005f){
                    readerFeedback(l)
                    changeReaderProfile(l){old->old.copy(manual=level)}
                }else l.manual=profile.manual
            },
            cancel={value=it;l.manual=it})
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(16.dp)).clickable(role=Role.Button){
            readerFeedback(l)
            changeReaderProfile(l){it.copy(light=if(auto)2 else 1,manual=value)}
        }.semantics{contentDescription=if(auto)"亮度跟随系统，点击手动调节" else "手动亮度，点击跟随系统"},
            contentAlignment=Alignment.Center){
            ReaderBrightnessSymbol(auto,ReaderChromeInk)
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

/** A 44 dp accessible target containing a slender, neutral-white rail. */
@Composable
private fun ReaderProgressRail(
    value: Float, pageCount: Int, modifier: Modifier = Modifier, reduced: Boolean,
    accent:Color=ReaderChromeInk,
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
        Modifier.size(48.dp).clip(RoundedCornerShape(16.dp))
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
