@file:OptIn(coil.annotation.ExperimentalCoilApi::class)

package cn.mist.reader

import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.*
import coil.request.ImageRequest
import java.io.File
import kotlinx.coroutines.*

val accent: Color
    @Composable get() = MaterialTheme.colorScheme.primary
val card: Color
    @Composable get() = MaterialTheme.colorScheme.surface
val mute: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val inset = Modifier.padding(horizontal = 19.dp)
val rounded = RoundedCornerShape(19.dp)

@Composable
fun Line(s: String, bold: Boolean = false) {
    Text(
        s,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        fontSize = 15.sp,
    )
}

@Composable
fun Small(s: String) {
    Text(
        s,
        color = mute,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Link(text: String, action: () -> Unit) {
    TextButton(onClick = action) { Text(text, maxLines = 1) }
}

@Composable
fun Heading(s: String, mod: Modifier = Modifier) {
    Text(s, mod.padding(vertical = 9.dp), fontSize = 21.sp, fontWeight = FontWeight.Bold)
}

@Composable
fun Hint(s: String) {
    Text(
        s,
        color = mute,
        fontSize = 14.sp,
        lineHeight = 21.sp,
        modifier = Modifier.padding(vertical = 12.dp),
    )
}

@Composable
fun TileRow(
    title: String,
    sub: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    click: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(rounded)
            .background(card)
            .clickable(onClick = click)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, tint = accent)
        Column(Modifier.weight(1f)) {
            Line(title, true)
            Small(sub)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = mute)
    }
}

@Composable
fun Field(
    value: String,
    hint: String,
    mod: Modifier = Modifier,
    onEnter: (() -> Unit)? = null,
    edit: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value,
        edit,
        modifier = mod.fillMaxWidth(),
        placeholder = { Text(hint, maxLines = 1) },
        singleLine = true,
        shape = rounded,
        colors =
            OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = card,
                unfocusedBorderColor = Color.Transparent,
            ),
        keyboardOptions =
            KeyboardOptions(imeAction = if (onEnter == null) ImeAction.Done else ImeAction.Search),
        keyboardActions =
            KeyboardActions(
                onSearch = {
                    focus.clearFocus()
                    onEnter?.invoke()
                },
                onDone = { focus.clearFocus() },
            ),
        trailingIcon =
            if (value.isNotEmpty()) ({ Tool(Icons.Rounded.Close, "清除") { edit("") } }) else null,
    )
}

fun request(l: Library, path: String): ImageRequest {
    val b = ImageRequest.Builder(l.host).allowHardware(false)
    when {
        path.startsWith("/img?") -> {
            val (url, ref) = refPair(path)
            b.data(url)
            if (ref.startsWith("http") && ref.all { it.code in 32..126 })
                b.addHeader("Referer", ref)
        }
        path.matches(Regex("/local/[a-zA-Z0-9-]+/[0-9]+")) ->
            b.data(File(l.files, path.removePrefix("/local/")))
        path.matches(Regex("p[012][0-3]\\.jpg")) -> b.data("file:///android_asset/$path")
        else -> b.data(R.drawable.mist)
    }
    return b.error(R.drawable.mist).build()
}

@Composable
fun Cover(l: Library, b: Book, mod: Modifier) {
    val path =
        if (b.sid.isEmpty() || l.providers.any { it.id == b.sid && it.active }) b.cover else ""
    AsyncImage(
        remember(path) { request(l, path) },
        b.title,
        imageLoader = l.host.images,
        modifier = mod.background(MaterialTheme.colorScheme.surfaceVariant),
        contentScale = ContentScale.Crop,
    )
}

@Composable
fun BookTile(l: Library, b: Book) {
    val last = l.history.find { it.book.id == b.id }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).clickable { l.open(b) }) {
        Box {
            Cover(l, b, Modifier.fillMaxWidth().aspectRatio(.76f).clip(RoundedCornerShape(15.dp)))
            if (last != null)
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Color.Black.copy(.16f))
                ) {
                    Box(
                        Modifier.fillMaxWidth(
                                ((last.page + 1f) / last.total.coerceAtLeast(1)).coerceIn(0f, 1f)
                            )
                            .fillMaxHeight()
                            .background(accent)
                    )
                }
        }
        Spacer(Modifier.height(7.dp))
        Line(b.title, true)
        Small(if (last == null) b.source else "读到第 ${last.page+1} 页")
    }
}

@Composable
fun Header(l: Library, title: String) {
    Row(
        inset.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (l.screen !in rootTabs) Bubble(Icons.Rounded.ArrowBack, "返回") { l.back() }
        Text(
            title,
            Modifier.weight(1f),
            maxLines = 1,
            fontWeight = FontWeight.Bold,
            fontSize = 30.sp,
            letterSpacing = (-.8).sp,
        )
        if (l.screen == Screen.Home) Bubble(Icons.Rounded.Layers, "图源") { l.go(Screen.Sources) }
        if (l.screen == Screen.Shelf)
            Bubble(Icons.Rounded.Download, "离线下载") { l.go(Screen.Downloads) }
        if (l.screen in listOf(Screen.Home, Screen.Shelf))
            Bubble(Icons.Rounded.Add, "添加漫画") { l.sheet = "import" }
        if (l.screen == Screen.Home)
            Bubble(if (l.dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, "切换主题") {
                l.dark = !l.dark
                l.toggle("dark", l.dark)
            }
        if (l.screen == Screen.History && l.history.isNotEmpty()) Link("清空") { l.sheet = "history" }
    }
}

@Composable
fun Home(l: Library) {
    val recent = l.history.take(5).map { it.book }
    LazyColumn(
        contentPadding = PaddingValues(bottom = 184.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { Header(l, "首页") }
        item {
            Row(inset.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                Heading(
                    if (recent.isNotEmpty()) "继续阅读"
                    else
                        when (h) {
                            in 5..11 -> "早上好"
                            in 12..17 -> "下午好"
                            else -> "晚上好"
                        },
                    Modifier.weight(1f),
                )
                if (recent.isNotEmpty()) Link("历史") { l.go(Screen.History) } else Small("原创短漫")
            }
        }
        item {
            val books = (recent + stories).distinctBy { it.id }
            val rail = rememberLazyListState()
            LazyRow(
                state = rail,
                contentPadding = PaddingValues(horizontal = 19.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(books, key = { _, b -> b.id }) { i, b ->
                    val r = l.history.find { it.book.id == b.id }
                    Box(
                        Modifier.widthIn(max = 310.dp)
                            .fillParentMaxWidth(.71f)
                            .aspectRatio(.91f)
                            .graphicsLayer {
                                if (!l.reduce) {
                                    val info =
                                        rail.layoutInfo.visibleItemsInfo.find { it.index == i }
                                    val t =
                                        if (info == null) 0f
                                        else
                                            (info.offset.toFloat() / info.size.coerceAtLeast(1))
                                                .coerceIn(-1f, 1f)
                                    scaleY = 1 - .035f * kotlin.math.abs(t)
                                    rotationY = -3 * t
                                }
                            }
                            .clip(RoundedCornerShape(26.dp))
                            .clickable { l.open(b, r != null) }
                    ) {
                        Cover(l, b, Modifier.fillMaxSize())
                        Box(
                            Modifier.matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        .45f to Color.Transparent,
                                        1f to Color(0xce101227),
                                    )
                                )
                        )
                        Row(
                            Modifier.align(Alignment.BottomStart).padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    b.title,
                                    color = Color.White,
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (r == null) "${b.source} · 全 4 页"
                                    else "${r.chapter.name} · 第 ${r.page+1} 页",
                                    color = Color.White.copy(.9f),
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                )
                            }
                            Icon(
                                Icons.Rounded.AutoStories,
                                null,
                                tint = Color.White,
                                modifier =
                                    Modifier.background(Color.White.copy(.23f), CircleShape)
                                        .padding(11.dp),
                            )
                        }
                    }
                }
            }
        }
        if (l.shelf.isNotEmpty()) {
            item {
                Row(inset.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Heading("最近收藏", Modifier.weight(1f))
                    Link("全部") { l.go(Screen.Shelf) }
                }
            }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 19.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(l.shelf.take(10)) { b -> Box(Modifier.width(113.dp)) { BookTile(l, b) } }
                }
            }
        }
        item { Heading("我的漫画", inset) }
        item {
            Column(inset, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TileRow(
                    "在线图源",
                    "已启用 ${l.providers.count{it.active}} 个 · 管理与测速",
                    Icons.Rounded.Layers,
                ) {
                    l.go(Screen.Sources)
                }
                TileRow("本地导入", "CBZ、ZIP 或多张图片", Icons.Rounded.FolderOpen) { l.sheet = "import" }
                TileRow(
                    "离线下载",
                    l.progress.ifBlank { "已保存 ${l.saved.size} 话" },
                    Icons.Rounded.Download,
                ) {
                    l.go(Screen.Downloads)
                }
            }
        }
    }
}

@Composable
fun Filters(labels: List<String>, index: Int, onChange: (Int) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        itemsIndexed(labels) { i, name ->
            FilterChip(
                selected = i == index,
                onClick = { onChange(i) },
                label = { Text(name) },
                shape = CircleShape,
                colors =
                    FilterChipDefaults.filterChipColors(
                        selectedContainerColor = accent,
                        selectedLabelColor = Color.White,
                    ),
            )
        }
    }
}

val gridCols = GridCells.Adaptive(99.dp)

@Composable
fun Shelf(l: Library) {
    val titles = listOf("全部", "在读", "未读", "本地", "书签", "已下载")
    val order = l.history.map { it.book.id }
    val books =
        l.shelf
            .filter { b ->
                val r = b.id in order
                when (l.shelfFilter) {
                    1 -> r
                    2 -> !r
                    3 -> b.local
                    4 -> l.marks.any { it.book.id == b.id }
                    5 -> l.saved.any { it.book.id == b.id }
                    else -> true
                } && "${b.title} ${b.author} ${b.source}".contains(l.shelfTerm.trim(), true)
            }
            .let { a ->
                when (l.shelfOrder) {
                    1 -> a.sortedBy { natural(it.title) }
                    2 ->
                        a.sortedBy {
                            order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i }
                        }
                    else -> a
                }
            }
    Column {
        Header(l, "书架")
        Column(inset) {
            Field(l.shelfTerm, "搜索书名、作者或来源") { l.shelfTerm = it }
            Filters(titles, l.shelfFilter) { l.shelfFilter = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Heading("收藏 · ${books.size}", Modifier.weight(1f))
                Link(listOf("收藏顺序", "书名顺序", "最近阅读")[l.shelfOrder] + " ⇅") {
                    l.shelfOrder = (l.shelfOrder + 1) % 3
                }
            }
            if (books.isEmpty()) {
                Hint(if (l.shelf.isEmpty()) "从作品详情点加号，或导入本地漫画。" else "没有符合条件的收藏")
                if (l.shelf.isNotEmpty())
                    Link("重置筛选") {
                        l.shelfTerm = ""
                        l.shelfFilter = 0
                    }
            }
            LazyVerticalGrid(
                gridCols,
                contentPadding = PaddingValues(bottom = 185.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                items(books, key = { it.id }) { BookTile(l, it) }
            }
        }
    }
}

@Composable
fun History(l: Library) {
    Column {
        Header(l, "历史")
        if (l.history.isEmpty()) Box(inset) { Hint("还没有阅读记录") }
        LazyColumn(
            contentPadding = PaddingValues(start = 19.dp, end = 19.dp, bottom = 185.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            items(l.history, key = { it.book.id }) { r ->
                Row(
                    Modifier.fillMaxWidth()
                        .clip(rounded)
                        .background(card)
                        .clickable { l.open(r.book, true) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Cover(l, r.book, Modifier.size(54.dp, 72.dp).clip(RoundedCornerShape(11.dp)))
                    Column(Modifier.weight(1f)) {
                        Line(r.book.title, true)
                        Small("${r.chapter.name} · ${r.page+1} / ${r.total} 页")
                        if (r.time > 0)
                            Small(
                                java.text
                                    .SimpleDateFormat("MM/dd HH:mm", java.util.Locale.CHINA)
                                    .format(java.util.Date(r.time))
                            )
                    }
                    Tool(Icons.Rounded.Close, "删除记录") {
                        l.history = l.history - r
                        l.keep("recent", l.history)
                    }
                }
            }
        }
    }
}

@Composable
fun Option(label: String, checked: Boolean, description: String = "", change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(rounded)
            .background(card)
            .clickable { change(!checked) }
            .padding(15.dp, 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Line(label, true)
            if (description.isNotBlank()) Small(description)
        }
        Switch(checked, change)
    }
}

@Composable
fun Settings(l: Library) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 184.dp)) {
        Header(l, "设置")
        Column(inset, verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Heading("外观与交互")
            Option("深色模式", l.dark) {
                l.dark = it
                l.toggle("dark", it)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33)
                Option("玻璃折射", l.lens, "高光边缘实时变形") {
                    l.lens = it
                    l.toggle("lens", it)
                }
            Option("轻触反馈", l.touch) {
                l.touch = it
                l.toggle("touch", it)
            }
            Option("减少动态效果", l.reduce, "简化过渡和折射") {
                l.reduce = it
                l.toggle("reduce", it)
            }
            Heading("阅读偏好")
            Option("沉浸全屏", l.immersive, "阅读时隐藏状态栏与导航栏") {
                l.immersive = it
                l.toggle("immersive", it)
            }
            Option("阅读时保持常亮", l.awake) {
                l.awake = it
                l.toggle("awake", it)
            }
            ReaderOptions(l)
            Heading("数据")
            TileRow("离线下载", "管理已下载章节", Icons.Rounded.Download) { l.go(Screen.Downloads) }
            TileRow("清理图片缓存", "保留所有离线章节和本地漫画", Icons.Rounded.CleaningServices) { l.sheet = "cache" }
            Hint("雾漫  3.0.0  ·  GPL-3.0\ngithub.com/glc16828/MistReader")
        }
    }
}

@Composable
fun Search(l: Library) {
    Column {
        Header(l, "搜索")
        Column(inset) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Field(l.query, "漫画名或关键词", Modifier.weight(1f), { l.search() }) { l.query = it }
                if (l.pending == 0) Link("搜索") { l.search() }
                else
                    Link("停止") {
                        l.searchJob?.cancel()
                        l.pending = 0
                    }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Link("图源 · 已选 ${l.providers.count{it.active}}") { l.go(Screen.Sources) }
                Spacer(Modifier.weight(1f))
                if (l.reports.isNotEmpty()) Link("搜索情况") { l.sheet = "reports" }
            }
            if (l.pending > 0) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Small("还有 ${l.pending} 个图源正在搜索")
            }
            val initial = l.searchPage == 0
            if (initial) Heading("离线短漫") else Heading("结果 · ${l.results.size}")
            LazyVerticalGrid(
                gridCols,
                contentPadding = PaddingValues(bottom = 30.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(if (initial) stories else l.results, key = { it.id }) { BookTile(l, it) }
                if (!initial && l.pending == 0 && l.providers.any { it.active })
                    item(span = { GridItemSpan(maxLineSpan) }) { Link("加载更多") { l.search(true) } }
            }
        }
    }
}

@Composable
fun Sources(l: Library) {
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            it?.let { l.importSource(it) }
        }
    var filter by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Provider?>(null) }
    val usable = remember(l.providers) { l.providers.filter { it.usable } }
    val view =
        (when (category) {
                0 -> usable
                1 -> l.providers.filter { it.active }
                else -> l.providers
            })
            .filter {
                "${it.name} ${it.host} ${it["bookSourceGroup"]}".contains(filter.trim(), true)
            }
    Column {
        Header(l, "图源")
        LazyColumn(
            contentPadding = PaddingValues(start = 19.dp, end = 19.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            item {
                Field(l.sourceText, "粘贴图源链接") { l.sourceText = it }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { l.importSource() },
                        enabled = !l.importing && l.sourceText.isNotBlank(),
                    ) {
                        Text("链接导入")
                    }
                    Link("文件导入") { pick.launch(arrayOf("*/*")) }
                    if (l.providers.isNotEmpty()) Link("清空") { l.sheet = "clearSources" }
                }
                if (l.importing) LinearProgressIndicator(Modifier.fillMaxWidth())
                Hint("仅导入可信的异次元 JSON 或压缩分享包。启用数量不限，搜索分批进行。HTTP 连接未加密。")
                if (l.providers.isNotEmpty()) {
                    Field(filter, "筛选图源名、分组或网址") { filter = it }
                    Filters(
                        listOf(
                            "可尝试 ${usable.size}",
                            "已启用 ${l.providers.count{it.active}}",
                            "全部 ${l.providers.size}",
                        ),
                        category,
                    ) {
                        category = it
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Link("启用筛选结果") {
                            l.persistSources(
                                l.providers.map {
                                    if (it in view && it.usable) it.copy(active = true) else it
                                }
                            )
                        }
                        Link("停用所选") {
                            l.persistSources(
                                l.providers.map { if (it in view) it.copy(active = false) else it }
                            )
                        }
                        Link("去搜索") { l.go(Screen.Search) }
                    }
                }
            }
            items(view, key = { it.id }) { s ->
                Row(
                    Modifier.fillMaxWidth()
                        .clip(rounded)
                        .background(card)
                        .clickable { selected = s }
                        .padding(start = 14.dp, end = 9.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Line(s.name, true)
                        Small(if (s.usable) s.host else "需专用规则")
                    }
                    Switch(
                        s.active,
                        { on ->
                            l.persistSources(
                                l.providers.map { if (it.id == s.id) it.copy(active = on) else it }
                            )
                        },
                        enabled = s.usable,
                    )
                    Tool(Icons.Rounded.MoreHoriz, "管理") { selected = s }
                }
            }
        }
    }
    selected?.let { s ->
        var word by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        Panel(s.name, { selected = null }) {
            Hint(s.host + " · " + s["bookSourceGroup"])
            if (s.usable) {
                Field(word, "输入测试关键词") { word = it }
                Link("测试搜索") {
                    if (word.isNotBlank() && status != "测试中…") {
                        status = "测试中…"
                        val q = word
                        scope.launch {
                            val t = System.currentTimeMillis()
                            status =
                                runCatching {
                                        val n =
                                            withContext(Dispatchers.IO) {
                                                Network.search(s, q, 1).size
                                            }
                                        "${System.currentTimeMillis()-t} 毫秒 · $n 部"
                                    }
                                    .getOrElse { "请求失败" }
                        }
                    }
                }
                Small(status)
            }
            Link("删除此图源") {
                l.persistSources(l.providers - s)
                selected = null
            }
        }
    }
}

@Composable
fun Downloads(l: Library) {
    Column {
        Header(l, "离线下载")
        Column(inset) {
            if (l.progress.isNotEmpty())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Line(l.progress) }
                    Link("取消下载") { l.transfer?.cancel() }
                }
            if (l.saved.isEmpty()) Hint("从作品详情选择要下载的章节。")
            else
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Small("${l.saved.size} 话 · ${l.saved.sumOf{it.bytes}/1048576} MB")
                    Link("清空下载") { l.sheet = "clearSaved" }
                }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(l.saved, key = { it.folder }) { s ->
                    Row(
                        Modifier.clip(rounded)
                            .background(card)
                            .clickable {
                                l.open(
                                    s.book,
                                    true,
                                    true,
                                    l.history.find {
                                        it.book.id == s.book.id && it.chapter.url == s.chapter.url
                                    } ?: Spot(s.book, s.chapter, 0, s.count),
                                )
                            }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Line(s.book.title, true)
                            Small("${s.chapter.name} · ${s.count} 页")
                        }
                        Link("删除") { l.erase(listOf(s)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Panel(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = card,
    ) {
        Column(inset.fillMaxWidth().navigationBarsPadding().imePadding().padding(bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    Modifier.weight(1f),
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Tool(Icons.Rounded.Close, "关闭", action = close)
            }
            body()
        }
    }
}

@Composable
fun Dialogs(l: Library) {
    val zip =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            it?.let { l.addLocal(listOf(it), true) }
        }
    val photos =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
            l.addLocal(it, false)
        }
    val close = { l.sheet = "" }
    when (val sheet = l.sheet) {
        "" -> Unit
        "import" ->
            Panel("添加漫画", close) {
                TileRow("导入压缩包", "ZIP 或 CBZ", Icons.Rounded.FolderOpen) {
                    close()
                    zip.launch(arrayOf("*/*"))
                }
                TileRow("从相册添加", "多选图片，按文件名排序", Icons.Rounded.PhotoLibrary) {
                    close()
                    photos.launch(arrayOf("image/*"))
                }
                TileRow("在线图源", "从链接或文件导入", Icons.Rounded.Layers) { l.go(Screen.Sources) }
            }
        "reports" -> Panel("各图源搜索情况", close) { LazyColumn { items(l.reports) { Hint(it) } } }
        "history",
        "clearSources",
        "clearSaved",
        "local",
        "cache" -> {
            val msg =
                when (sheet) {
                    "history" -> "清空历史和续读进度？"
                    "clearSources" -> "移除全部图源？已下载的章节将保留。"
                    "clearSaved" -> "删除所有已下载的章节？"
                    "local" -> "移除本地副本和书签？原文件将保留。"
                    else -> "清理临时图片缓存？"
                }
            AlertDialog(
                onDismissRequest = close,
                title = { Text(msg) },
                confirmButton = {
                    Link("确定") {
                        close()
                        when (sheet) {
                            "history" -> {
                                l.history = emptyList()
                                l.keep("recent", l.history)
                            }
                            "clearSources" -> l.persistSources(emptyList())
                            "clearSaved" -> l.erase(l.saved)
                            "local" -> l.favorite()
                            else -> {
                                l.host.images.memoryCache?.clear()
                                l.scope.launch(Dispatchers.IO) { l.host.images.diskCache?.clear() }
                                l.notify("已清理缓存")
                            }
                        }
                    }
                },
                dismissButton = { Link("取消", close) },
            )
        }
        else -> ReaderDialogs(l)
    }
}

@Composable
fun Root(l: Library) {
    BackHandler { l.back() }
    SystemDisplay(l)
    val holder = rememberSaveableStateHolder()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (!l.ready) Box(contentAlignment = Alignment.Center) { Text("正在整理书架…") }
        else if (l.screen == Screen.Reader) Reader(l)
        else
            Layered(
                l,
                body = {
                    val page = l.screen
                    val entry = remember(page) { Animatable(if (l.reduce) 1f else 0f) }
                    LaunchedEffect(page) { entry.animateTo(1f, tween(215)) }
                    Box(
                        Modifier.fillMaxSize().safeDrawingPadding().graphicsLayer {
                            alpha = entry.value
                            translationY = (1 - entry.value) * 17f
                        },
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Box(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                            holder.SaveableStateProvider(
                                if (page == Screen.Detail) "book:" + l.current.id else page.name
                            ) {
                                when (page) {
                                    Screen.Home -> Home(l)
                                    Screen.Shelf -> Shelf(l)
                                    Screen.History -> History(l)
                                    Screen.Settings -> Settings(l)
                                    Screen.Search -> Search(l)
                                    Screen.Sources -> Sources(l)
                                    Screen.Downloads -> Downloads(l)
                                    Screen.Detail -> Detail(l)
                                    else -> Unit
                                }
                            }
                        }
                    }
                },
                overlay = {
                    Box(Modifier.fillMaxSize()) {
                        if (l.screen in rootTabs) Dock(l, Modifier.align(Alignment.BottomCenter))
                        if (l.importing)
                            LinearProgressIndicator(
                                Modifier.align(Alignment.TopCenter)
                                    .statusBarsPadding()
                                    .fillMaxWidth()
                            )
                    }
                },
            )
    }
    Dialogs(l)
}
