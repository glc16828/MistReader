@file:OptIn(coil.annotation.ExperimentalCoilApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.activity.BackEventCompat
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.unit.Velocity
import android.content.ComponentName
import android.content.pm.PackageManager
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
import kotlinx.coroutines.flow.collect
import androidx.compose.ui.semantics.clearAndSetSemantics

val accent: Color
    @Composable get() = MaterialTheme.colorScheme.primary
val card: Color
    @Composable get() = MaterialTheme.colorScheme.surface
val mute: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val inset = Modifier.padding(horizontal = 19.dp)
val rounded = RoundedCornerShape(22.dp)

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
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(13.dp)).background(accent.copy(.11f)),
            contentAlignment=Alignment.Center) { Icon(icon,null,tint=accent,modifier=Modifier.size(21.dp)) }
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
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(.70f),
                focusedContainerColor = card,
                focusedBorderColor = accent.copy(.38f),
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
fun Cover(l: Library, b: Book, mod: Modifier, morphKey:String?=null) {
    val path =
        if (b.sid.isEmpty() || l.providers.any { it.id == b.sid && it.active }) b.cover else ""
    AsyncImage(
        remember(path) { request(l, path) },
        b.title,
        imageLoader = l.host.images,
        modifier = sharedCoverModifier(morphKey).then(mod).background(MaterialTheme.colorScheme.surfaceVariant),
        contentScale = ContentScale.Crop,
    )
}

@Composable
fun BookTile(l: Library, b: Book, onOpen:(()->Unit)?=null,
             selected:Boolean=false,onSelect:(()->Unit)?=null,anchorArea:String="grid") {
    val last=l.history.find {it.book.id==b.id}
    val meta=l.bookMeta[b.id]
    val morphKey=coverKey(b,anchorArea)
    val coverRoute=LocalCoverRoute.current
    val menuHost=LocalGlassMenu.current
    var anchor by remember{mutableStateOf(Rect.Zero)}
    var menu by remember {mutableStateOf(false)}
    val actions=bookActions(l,b,morphKey,coverRoute,onSelect)
    val interaction=remember{MutableInteractionSource()}
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if(pressed && !l.reduce) .965f else 1f,spring(.76f,450f),label="封面按压")
    Column(
        Modifier.fillMaxWidth().graphicsLayer{scaleX=scale;scaleY=scale}.clip(rounded)
            .combinedClickable(interactionSource=interaction,indication=null,
                onClick={onOpen?.invoke() ?: run{coverRoute?.select(morphKey,b);l.open(b)}},
                onLongClick={
                    if(l.touch)l.host.window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    if(onSelect!=null&&onOpen!=null)onSelect()
                    else if(menuHost!=null&&anchor.width>0f&&anchor.height>0f)menuHost.show(anchor,b.title,actions)
                    else menu=true
                }),
    ) {
        Box(Modifier.onGloballyPositioned{anchor=it.boundsInRoot()}) {
            Cover(l,b,Modifier.fillMaxWidth().aspectRatio(.76f).clip(RoundedCornerShape(17.dp)),morphKey)
            if(last!=null)
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.Black.copy(.20f))) {
                    Box(Modifier.fillMaxWidth(((last.page+1f)/last.total.coerceAtLeast(1)).coerceIn(0f,1f))
                        .fillMaxHeight().background(accent))
                }
            if((meta?.unread?:0)>0)
                Text(meta!!.unread.toString(),color=Color.White,fontSize=11.sp,fontWeight=FontWeight.Bold,
                    modifier=Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape)
                        .background(accent).padding(horizontal=7.dp,vertical=4.dp))
            if(selected) Box(Modifier.align(Alignment.TopStart).padding(6.dp).size(28.dp).clip(CircleShape)
                .background(accent),contentAlignment=Alignment.Center){Icon(Icons.Rounded.Check,"已选择",tint=Color.White)}
            DropdownMenu(expanded=menu,onDismissRequest={menu=false},modifier=Modifier.background(card)) {
                actions.forEach{action->DropdownMenuItem(text={Text(action.label)},leadingIcon={Icon(action.icon,null)},
                    onClick={menu=false;action.run()})}
            }
        }
        Spacer(Modifier.height(7.dp))
        Line(b.title,true)
        Small(if(last==null) b.source else "读到第 ${last.page+1} 页")
    }
}

@Composable
fun Header(l: Library, title: String) {
    val page=when(title){"首页"->Screen.Home;"书架"->Screen.Shelf;"历史"->Screen.History;"设置"->Screen.Settings;
        "搜索"->Screen.Search;"图源"->Screen.Sources;"离线下载"->Screen.Downloads;else->l.screen}
    Row(
        inset.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (page !in rootTabs) Bubble(Icons.Rounded.ArrowBack, "返回") { l.back() }
        Text(
            title,
            Modifier.weight(1f),
            maxLines = 1,
            fontWeight = FontWeight.Bold,
            fontSize = 30.sp,
            letterSpacing = (-.8).sp,
        )
        if (page == Screen.Home) Bubble(Icons.Rounded.Layers, "图源") { l.go(Screen.Sources) }
        if (page == Screen.Shelf)
            Bubble(Icons.Rounded.Download, "离线下载") { l.go(Screen.Downloads) }
        if (page in listOf(Screen.Home, Screen.Shelf))
            Bubble(Icons.Rounded.Add, "添加漫画") { l.sheet = "import" }
        if (page == Screen.Home)
            Bubble(if (l.dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, "切换主题") {
                l.host.appearance.selectTheme(0)
                l.dark = !l.dark
                l.toggle("dark", l.dark)
            }
        if (page == Screen.History && l.history.isNotEmpty()) Link("清空") { l.sheet = "history" }
    }
}

@Composable
fun Home(l: Library) {
    val historyBooks = l.history.take(5).map { it.book }
    val libraryPresent=l.shelf.isNotEmpty() || historyBooks.any{b->stories.none{it.id==b.id}}
    val recent=if(libraryPresent)historyBooks.filter{b->stories.none{it.id==b.id}} else historyBooks
    val hero=if(libraryPresent)(recent+l.shelf).distinctBy{it.id}.take(8)
        else (recent+stories).distinctBy{it.id}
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
                    else if (libraryPresent) "我的漫画"
                    else
                        when (h) {
                            in 5..11 -> "早上好"
                            in 12..17 -> "下午好"
                            else -> "晚上好"
                        },
                    Modifier.weight(1f),
                )
                if (recent.isNotEmpty()) Link("历史") { l.go(Screen.History) } else if (!libraryPresent) Small("体验示例")
            }
        }
        item {
            val books = hero
            val rail = rememberLazyListState()
            LazyRow(
                state = rail,
                contentPadding = PaddingValues(horizontal = 19.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(books, key = { _, b -> b.id }) { i, b ->
                    val r = l.history.find { it.book.id == b.id }
                    val morphKey=coverKey(b,"hero")
                    val coverRoute=LocalCoverRoute.current
                    val menuHost=LocalGlassMenu.current
                    var anchor by remember{mutableStateOf(Rect.Zero)}
                    val actions=bookActions(l,b,morphKey,coverRoute)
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
                            .onGloballyPositioned{anchor=it.boundsInRoot()}
                            .combinedClickable(
                                onClick={coverRoute?.select(morphKey,b);l.open(b,r!=null)},
                                onLongClick={
                                    if(l.touch)l.host.window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                                    if(menuHost!=null&&anchor.width>0f&&anchor.height>0f)menuHost.show(anchor,b.title,actions)
                                }
                            )
                    ) {
                        Cover(l, b, Modifier.fillMaxSize(),morphKey)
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
                                    if (r == null) "${b.source}" + (b.pages?.let{" · 全 ${it.size} 页"} ?: "")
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
                    items(l.shelf.take(10)) { b -> Box(Modifier.width(113.dp)) { BookTile(l, b,anchorArea="recent-shelf") } }
                }
            }
        }
        if (l.shelf.isNotEmpty()) {
            item {
                Row(inset.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Heading("最近更新",Modifier.weight(1f))
                    Link(if(l.updating)"检查中…" else "检查更新"){ if(!l.updating)l.updateShelf() }
                }
            }
            if(l.newUpdates.isEmpty())item{ Box(inset){Hint(if(l.updating)"正在检查书架…" else "暂无新章节")} }
            else item {
                LazyRow(contentPadding=PaddingValues(horizontal=19.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    items(l.newUpdates,key={it.id}){ b->Box(Modifier.width(113.dp)){BookTile(l,b,anchorArea="recent-updates")} }
                }
            }
        }
        if(!libraryPresent)item{Box(inset){Hint("使用右上角图层图标导入自己的图源，或点击加号导入本地漫画。")}}

    }
}

@Composable
fun Filters(labels: List<String>, index: Int, onChange: (Int) -> Unit) {
    LazyRow(horizontalArrangement=Arrangement.spacedBy(7.dp),contentPadding=PaddingValues(vertical=3.dp)) {
        itemsIndexed(labels){i,name->
            val selected=i==index
            val interaction=remember{MutableInteractionSource()}
            val pressed by interaction.collectIsPressedAsState()
            val reduced=ReduceMotion.current
            val scale by animateFloatAsState(if(pressed&&!reduced) .94f else 1f,if(reduced)snap()else spring(.72f,450f),label="分段弹性")
            val bg by animateColorAsState(if(selected) accent.copy(.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(.72f),if(reduced)snap()else tween(180),label="分段颜色")
            Box(Modifier.graphicsLayer{scaleX=scale;scaleY=scale}.clip(CircleShape).background(bg)
                .border(if(selected)1.dp else 0.dp,if(selected)accent.copy(.38f) else Color.Transparent,CircleShape)
                .clickable(interactionSource=interaction,indication=null){onChange(i)}
                .heightIn(min=38.dp).padding(horizontal=15.dp,vertical=10.dp),contentAlignment=Alignment.Center){
                Text(name,color=if(selected)accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines=1,fontSize=13.sp,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

val gridCols = GridCells.Adaptive(99.dp)

@Composable
fun Shelf(l: Library) {
    val titles=listOf("全部","在读","未读","本地","书签","已下载")
    val order=l.history.map{it.book.id}
    var category by rememberSaveable{mutableStateOf("")}
    var selected by remember{mutableStateOf<Set<String>>(emptySet())}
    var showCategories by remember{mutableStateOf(false)}
    var categorize by remember{mutableStateOf(false)}
    var newCategory by remember{mutableStateOf("")}
    var chosenCategories by remember{mutableStateOf<Set<String>>(emptySet())}
    var statusFilter by rememberSaveable{mutableStateOf(0)}
    val books=l.shelf.filter { b->
        val meta=l.bookMeta[b.id]
        val r=b.id in order
        (when(l.shelfFilter){
            1->r;2->!r;3->b.local;4->l.marks.any{it.book.id==b.id};
            5->l.saved.any{it.book.id==b.id};else->true
        }) && (category.isBlank() || category in meta?.categories.orEmpty()) &&
            (statusFilter==0 || meta?.status==listOf("全部","待看","在看","已完结")[statusFilter] ||
                statusFilter==1 && meta==null) &&
            "${b.title} ${b.author} ${b.source}".contains(l.shelfTerm.trim(),true)
    }.let {a->when(l.shelfOrder){
        1->a.sortedBy{natural(it.title)};2->a.sortedBy{order.indexOf(it.id).let{if(it<0)Int.MAX_VALUE else it}};
        3->a.sortedByDescending{l.bookMeta[it.id]?.unread?:0};else->a
    }}
    val chosen=l.shelf.filter{it.id in selected}
    Column {
        Header(l,"书架")
        Column(inset) {
            Field(l.shelfTerm,"搜索书名、作者或来源"){l.shelfTerm=it}
            Filters(titles,l.shelfFilter){l.shelfFilter=it}
            Row(verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)){
                    Filters(listOf("全部分类")+l.categories,listOf("") .plus(l.categories).indexOf(category).coerceAtLeast(0)){
                        category=(listOf("")+l.categories)[it]
                    }
                }
                Tool(Icons.Rounded.MoreHoriz,"管理分类"){showCategories=true}
            }
            Filters(listOf("全部","待看","在看","已完结"),statusFilter){statusFilter=it}
            Row(verticalAlignment=Alignment.CenterVertically){
                Heading(if(chosen.isEmpty())"收藏 · ${books.size}" else "已选 ${chosen.size}",Modifier.weight(1f))
                if(chosen.isNotEmpty()){
                    Link("全选"){selected=books.map{it.id}.toSet()}
                    Link("完成"){selected=emptySet()}
                }else Link(listOf("收藏顺序","书名顺序","最近阅读","未读优先")[l.shelfOrder.coerceIn(0,3)]+" ⇅"){
                    l.shelfOrder=(l.shelfOrder+1)%4
                }
            }
            if(chosen.isNotEmpty()){
                Filters(listOf("待看","在看","已完结"),-1){l.setStatus(chosen,listOf("待看","在看","已完结")[it])}
                Link("批量分类"){
                    chosenCategories=chosen.flatMap{l.bookMeta[it.id]?.categories.orEmpty()}.toSet()
                    categorize=true
                }
            }
            if(books.isEmpty()){
                Hint(if(l.shelf.isEmpty())"从作品详情点加号，或导入本地漫画。" else "没有符合条件的收藏")
                if(l.shelf.isNotEmpty())Link("重置筛选"){l.shelfTerm="";l.shelfFilter=0;category="";statusFilter=0}
            }
            LazyVerticalGrid(gridCols,
                contentPadding=PaddingValues(bottom=185.dp),
                horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(18.dp)) {
                items(books,key={it.id}){ b->
                    val toggle:()->Unit={selected=if(b.id in selected)selected-b.id else selected+b.id}
                    BookTile(l,b,onOpen=if(selected.isEmpty())null else toggle,selected=b.id in selected,onSelect=toggle)
                }
            }
        }
    }
    if(showCategories)Panel("管理分类",{showCategories=false}){
        Field(newCategory,"新分类名称"){newCategory=it}
        Link("添加分类"){l.addCategory(newCategory);newCategory=""}
        l.categories.forEach{ c-> Row(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){Line(c,true)}
            Link("删除"){if(category==c)category="";l.deleteCategory(c)}
        }}
    }
    if(categorize)Panel("为所选漫画设置分类",{categorize=false}){
        if(l.categories.isEmpty())Hint("先在书架的管理分类中创建分类。")
        l.categories.forEach{ c->Option(c,c in chosenCategories){on->chosenCategories=if(on)chosenCategories+c else chosenCategories-c} }
        Button(onClick={l.setCategories(chosen,chosenCategories.toList());categorize=false},modifier=Modifier.fillMaxWidth()){
            Text("应用分类")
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
                val morphKey=coverKey(r.book,"history")
                val route=LocalCoverRoute.current
                Row(
                    Modifier.fillMaxWidth()
                        .clip(rounded)
                        .background(card)
                        .clickable { route?.select(morphKey,r.book);l.open(r.book, true) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Cover(l, r.book, Modifier.size(54.dp, 72.dp).clip(RoundedCornerShape(11.dp)),morphKey)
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
fun Option(label:String,checked:Boolean,description:String="",change:(Boolean)->Unit) {
    val interaction=remember{MutableInteractionSource()}
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
        .background(card).toggleable(value=checked,role=Role.Switch,onValueChange=change,interactionSource=interaction,indication=null)
        .padding(horizontal=13.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)){
            Line(label,true)
            if(description.isNotBlank())Text(description,color=mute,fontSize=12.sp,lineHeight=16.sp,maxLines=2)
        }
        LiquidSwitch(checked,change,interactive=false,sharedInteraction=interaction)
    }
}

@Composable
private fun PreferenceGroup(title:String,subtitle:String,content:@Composable ColumnScope.()->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Column(Modifier.padding(start=6.dp,top=15.dp,bottom=3.dp)){
            Text(title,fontSize=18.sp,fontWeight=FontWeight.Bold)
            Text(subtitle,color=mute,fontSize=12.sp)
        }
        Column(Modifier.fillMaxWidth().clip(rounded).background(card).padding(5.dp),
            verticalArrangement=Arrangement.spacedBy(2.dp),content=content)
    }
}

private fun animalIcon(l:Library):Boolean = runCatching {
    l.host.packageManager.getComponentEnabledSetting(ComponentName(l.host.packageName,"cn.mist.reader.IconAnimal"))==
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
}.getOrDefault(false)

private fun applyIcon(l:Library,animal:Boolean):Boolean = runCatching {
    val pm=l.host.packageManager
    pm.setComponentEnabledSettings(listOf(
        PackageManager.ComponentEnabledSetting(ComponentName(l.host.packageName,"cn.mist.reader.IconClassic"),
            if(animal)PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP),
        PackageManager.ComponentEnabledSetting(ComponentName(l.host.packageName,"cn.mist.reader.IconAnimal"),
            if(animal)PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
    ))
    l.notify("桌面图标将在启动器刷新后更新")
    true
}.getOrElse {l.notify("图标切换失败");false}

@Composable
fun Settings(l: Library) {
    val look=l.host.appearance
    var query by rememberSaveable{mutableStateOf("")}
    var alternate by remember{mutableStateOf(animalIcon(l))}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){it?.let(l::exportBackup)}
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let(l::restoreBackup)}
    var restoreConfirm by remember{mutableStateOf(false)}
    var autoRestoreConfirm by remember{mutableStateOf(false)}
    val diagnostic=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->
        uri?.let{
            l.scope.launch{
                val result=runCatching{withContext(Dispatchers.IO){
                    val f=l.host.diagnosticFile()
                    require(f.isFile){"没有本地故障记录"}
                    requireNotNull(l.host.contentResolver.openOutputStream(it,"wt")).use{out->
                        f.inputStream().use{input->input.copyTo(out)}
                    }
                }}
                l.notify(if(result.isSuccess)"故障记录已导出" else "没有可导出的故障记录")
            }
        }
    }
    fun show(search:String)=query.isBlank()|| search.contains(query.trim(),true)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom=184.dp)) {
        Header(l,"设置")
        Column(inset,verticalArrangement=Arrangement.spacedBy(6.dp)){
            Field(query,"搜索设置") {query=it}
            if(show("外观与动效 主题 深色 浅色 纯黑 玻璃 折射 主题色 按压 导航 减少动态 图标")){
                PreferenceGroup("外观与动效","主题、玻璃质感及交互"){
                    Option("深色模式",l.dark,"手动切换浅色与深色") {
                        look.selectTheme(0);l.dark=it;l.toggle("dark",it)
                    }
                    Small("主题模式")
                    Filters(listOf("手动","跟随系统","纯黑 OLED"),look.theme){look.selectTheme(it)}
                    Small("色彩")
                    Filters(listOf("暖雾","静蓝","松绿","烟紫"),look.palette){look.selectPalette(it)}
                    Small("液态玻璃效果")
                    Filters(listOf("完整光学","轻量模糊","静态半透"),look.quality){look.selectQuality(it)}
                    Option("玻璃折射",l.lens,"边缘弯折、色散和背景光泽"){l.lens=it;l.toggle("lens",it)}
                    Option("滚动收缩导航",look.compactDock,"随滚动紧凑显示，停止后自然恢复"){look.selectCompact(it)}
                    Option("轻触反馈",l.touch){l.touch=it;l.toggle("touch",it)}
                    Option("减少动态效果",l.reduce,"简化页面过渡并取消弹性动画"){l.reduce=it;l.toggle("reduce",it)}
                    Small("桌面图标")
                    Filters(listOf("雾页","暖狐"),if(alternate)1 else 0){if(applyIcon(l,it==1))alternate=it==1}
                }
            }
            if(show("阅读设置 沉浸全屏 常亮 预设 阅读 亮度 缩放 屏幕 手势 翻页")){
                PreferenceGroup("阅读设置","全局默认；单本漫画可独立设置"){
                    Option("沉浸全屏",l.immersive,"阅读时隐藏状态栏与导航栏"){l.immersive=it;l.toggle("immersive",it)}
                    Option("阅读时保持常亮",l.awake){l.awake=it;l.toggle("awake",it)}
                    ReaderOptions(l)
                }
            }
            if(show("书架与更新 分类 排序 追更 更新")){
                PreferenceGroup("书架与更新","分类和追更均可自主控制"){
                    TileRow("管理分类","${l.categories.size} 个自定义分类",Icons.Rounded.CollectionsBookmark){l.go(Screen.Shelf)}
                    TileRow("检查书架更新",if(l.updating)"检查中…" else "仅检查活跃在线图源",Icons.Rounded.Refresh){if(!l.updating)l.updateShelf()}
                    Small("Wi-Fi 更新检查频率")
                    val hours=listOf(0,24,72,168)
                    Filters(listOf("手动","每天","每三天","每周"),hours.indexOf(l.updateFrequency).coerceAtLeast(0)){l.changeUpdateFrequency(hours[it])}
                }
            }
            if(show("图源与网络 图源 导入 网络 测速 规则")){
                PreferenceGroup("图源与网络","导入、分组及安全规则"){
                    TileRow("图源管理","已启用 ${l.providers.count{it.active}} 个",Icons.Rounded.Layers){l.go(Screen.Sources)}
                    Small("跨图源搜索并发")
                    val limits=listOf(2,4,6,8)
                    Filters(limits.map{"$it 路"},limits.indexOf(l.searchConcurrency).coerceAtLeast(0)){l.changeSearchConcurrency(limits[it])}
                }
            }
            if(show("下载与存储 下载 存储 缓存 Wi-Fi")){
                PreferenceGroup("下载与存储","队列、网络限制和缓存"){
                    Option("仅 Wi-Fi 下载",l.wifiOnly,"避免消耗移动数据",l::changeWifiOnly)
                    TileRow("离线下载","已保存 ${l.saved.size} 个章节",Icons.Rounded.Download){l.go(Screen.Downloads)}
                    Small("图片磁盘缓存 · 重启应用生效")
                    val limits=listOf(64,128,256,512,1024,2048)
                    Filters(limits.map{"$it MB"},limits.indexOf(l.cacheLimitMb).coerceAtLeast(0)){l.changeCacheLimitMb(limits[it])}
                    TileRow("清理图片缓存","保留离线章节和本地漫画",Icons.Rounded.CleaningServices){l.sheet="cache"}
                }
            }
            if(show("备份与隐私 备份 恢复 隐私 无痕 历史")){
                PreferenceGroup("备份与隐私","本机数据由你控制"){
                    Option("隐私阅读模式",l.incognito,"选择后不记录新阅读历史",l::changeIncognito)
                    Option("自动本地备份",l.autoBackup,"存储图源、书架及阅读设置",l::changeAutoBackup)
                    TileRow("导出备份","JSON，不包含漫画图片文件",Icons.Rounded.Save){export.launch("雾漫备份.json")}
                    TileRow("恢复备份","从你保存的 JSON 恢复",Icons.Rounded.Restore){restoreConfirm=true}
                    TileRow("恢复自动备份","读取本机的自动快照",Icons.Rounded.Restore){autoRestoreConfirm=true}
                }
            }
            if(show("关于与诊断 版本 许可 源代码 故障 日志")){
                PreferenceGroup("关于与诊断","开源、无账号、无内置在线图源"){
                    val version=remember{runCatching{l.host.packageManager.getPackageInfo(l.host.packageName,0).versionName}.getOrDefault("")}
                    Hint("雾漫 ${version.orEmpty()} · GPL-3.0\ngithub.com/glc16828/MistReader")
                    Hint("动画与玻璃材质参考 Glasmio 的公开设计研究，采用独立 Android 实现。")
                    TileRow("导出故障记录","仅包含异常类型和应用代码位置",Icons.Rounded.Description){
                        if(l.host.diagnosticFile().isFile)diagnostic.launch("雾漫故障记录.txt")else l.notify("目前没有本地故障记录")
                    }
                }
            }
        }
    }
    if(restoreConfirm)AlertDialog(onDismissRequest={restoreConfirm=false},
        title={Text("恢复备份")},
        text={Text("恢复将合并备份中的书架、历史、书签、图源和设置。建议先导出当前数据。")},
        confirmButton={Link("选择备份"){restoreConfirm=false;restore.launch(arrayOf("application/json","*/*"))}},
        dismissButton={Link("取消"){restoreConfirm=false}})
    if(autoRestoreConfirm)AlertDialog(onDismissRequest={autoRestoreConfirm=false},
        title={Text("恢复自动备份")},text={Text("读取上次本机自动备份快照。建议先导出当前数据。")},
        confirmButton={Link("恢复"){autoRestoreConfirm=false;l.restoreAutomaticBackup()}},
        dismissButton={Link("取消"){autoRestoreConfirm=false}})
}

@Composable
fun Search(l: Library) {
    var group by remember{mutableStateOf<List<Book>>(emptyList())}
    Column {
        Header(l,"搜索")
        Column(inset){
            Row(verticalAlignment=Alignment.CenterVertically){
                Field(l.query,"漫画名或关键词",Modifier.weight(1f),{l.search()}){l.query=it}
                if(l.pending==0)Link("搜索"){l.search()}else Link("停止"){l.searchJob?.cancel();l.pending=0}
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                Link("图源 · 已选 ${l.providers.count{it.active}}"){l.go(Screen.Sources)}
                Spacer(Modifier.weight(1f))
                if(l.reports.isNotEmpty())Link("搜索情况"){l.sheet="reports"}
            }
            if(l.pending>0){
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Small("还有 ${l.pending} 个图源正在搜索")
            }
            val initial=l.searchPage==0
            val sample=if(l.shelf.isEmpty()&&l.history.all{r->stories.any{it.id==r.book.id}})stories else emptyList()
            val grouped=(if(initial)sample else l.results).groupBy{normalizeBookTitle(it.title).ifBlank{it.id}}.values.toList()
            Heading(if(initial && sample.isNotEmpty())"体验示例" else if(initial)"开始搜索" else "结果 · ${grouped.size} 部")
            LazyVerticalGrid(gridCols,
                contentPadding=PaddingValues(bottom=30.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),
                verticalArrangement=Arrangement.spacedBy(16.dp)){
                items(grouped,key={it.first().id}){ books->
                    Column{
                        BookTile(l,books.first(),onOpen=if(books.size>1)({group=books}) else null)
                        if(books.size>1)Link("${books.size} 个匹配图源"){group=books}
                    }
                }
                if(!initial && l.pending==0&&l.providers.any{it.active})item(span={GridItemSpan(maxLineSpan)}){Link("加载更多"){l.search(true)}}
            }
        }
    }
    if(group.isNotEmpty())Panel("选择漫画来源",{group=emptyList()}){
        Hint("同名作品可能并非同一版本，请核对作者和封面。")
        LazyColumn(verticalArrangement=Arrangement.spacedBy(4.dp)){
            items(group,key={it.id}){ book->
                Row(Modifier.fillMaxWidth().clip(rounded).background(card).clickable{group=emptyList();l.open(book)}.padding(9.dp),
                    horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
                    Cover(l,book,Modifier.size(45.dp,60.dp).clip(RoundedCornerShape(9.dp)))
                    Column(Modifier.weight(1f)){Line(book.title,true);Small(listOf(book.source,book.author).filter{it.isNotBlank()}.joinToString(" · "))}
                    Icon(Icons.Rounded.ChevronRight,null,tint=mute)
                }
            }
        }
    }
}

@Composable
fun Sources(l: Library) {
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let(l::prepareSourceImport)}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){it?.let{uri->l.exportSources(uri)}}
    var filter by rememberSaveable{mutableStateOf("")}
    var category by rememberSaveable{mutableIntStateOf(0)}
    var order by rememberSaveable{mutableIntStateOf(0)}
    var selectedId by remember{mutableStateOf<String?>(null)}
    var keyword by rememberSaveable{mutableStateOf("漫画")}
    val providers=l.providers
    // Validation runs on IO. A single malformed rule can never crash list composition.
    val reasons by produceState<Map<String,String?>>(emptyMap(),providers){
        value=emptyMap()
        value=withContext(Dispatchers.IO){providers.associate{p->p.id to runCatching{p.unsupportedReason}.getOrElse{"规则格式无效"}}}
    }
    val validating=reasons.size!=providers.size
    val usable=providers.filter{reasons.containsKey(it.id)&&reasons[it.id]==null}
    val view=(when(category){0->usable;1->providers.filter{it.active};2->providers;else->providers.filter{reasons[it.id]!=null}})
        .filter{"${it.name} ${it.host} ${it["bookSourceGroup"]}".contains(filter.trim(),true)}
        .let{list->when(order){
            1->list.sortedBy{natural(it.name)}
            2->list.sortedBy{it["bookSourceGroup"]+"-"+natural(it.name)}
            3->list.sortedBy{l.sourceInfo[it.id]?.ms?.takeIf{it>0}?:Long.MAX_VALUE}
            else->list
        }}
    Column {
        Header(l,"图源")
        LazyColumn(contentPadding=PaddingValues(start=19.dp,end=19.dp,bottom=48.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            item {
                Field(l.sourceText,"粘贴图源链接"){l.sourceText=it}
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    Button(onClick={l.prepareSourceImport()},enabled=!l.importing&&!l.sourcesSaving&&l.sourceText.isNotBlank()){
                        Text("链接导入")
                    }
                    Link("文件导入"){if(!l.importing&&!l.sourcesSaving)pick.launch(arrayOf("*/*"))}
                    if(providers.isNotEmpty())Link("导出"){export.launch("雾漫画源.json")}
                }
                if(l.importing||l.sourcesSaving||validating)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(l.importSummary.isNotBlank())Hint(l.importSummary)
                Hint("仅统合可信的声明式规则；不执行来源脚本。格式兼容不代表网站在线。")
                if(providers.isNotEmpty()){
                    Field(filter,"筛选图源名、分组或网址"){filter=it}
                    Filters(listOf("兼容 ${usable.size}","已启用 ${providers.count{it.active}}","全部 ${providers.size}","不支持 ${reasons.values.count{it!=null}}"),category){category=it}
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.weight(1f)){Filters(listOf("导入顺序","名称","分组","测速"),order){order=it}}
                        Link("清空"){if(!l.sourcesSaving)l.sheet="clearSources"}
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Link("启用筛选"){if(!l.sourcesSaving&&!validating)l.persistSources(providers.map{
                            if(it in view&&reasons.containsKey(it.id)&&reasons[it.id]==null)it.copy(active=true)else it
                        })}
                        Link("停用所选"){if(!l.sourcesSaving)l.persistSources(providers.map{if(it in view)it.copy(active=false)else it})}
                        Link("去搜索"){l.go(Screen.Search)}
                    }
                    Field(keyword,"测试关键词"){keyword=it}
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Link(if(l.testingSources)"停止检测" else "检测筛选结果"){
                            if(l.testingSources)l.cancelSourceTests()
                            else l.testSources(view.filter{reasons.containsKey(it.id)&&reasons[it.id]==null},keyword)
                        }
                        Link("启用正常图源"){if(!l.sourcesSaving&&!l.testingSources)l.enableHealthySources()}
                    }
                }
            }
            items(view,key={it.id}){ p->
                val reason=reasons[p.id]
                val compatible=reasons.containsKey(p.id)&&reason==null
                Row(Modifier.fillMaxWidth().clip(rounded).background(card).clickable{selectedId=p.id}
                    .padding(start=14.dp,end=9.dp,top=10.dp,bottom=10.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    Column(Modifier.weight(1f)){
                        Line(p.name,true)
                        val health=l.sourceInfo[p.id]
                        Small(reason ?: health?.let{"${it.status} · ${it.detail}"} ?: p.host)
                        if(reason==null&&p["bookSourceGroup"].isNotBlank())Small(p["bookSourceGroup"])
                    }
                    LiquidSwitch(p.active,{on->if(!l.sourcesSaving)l.persistSources(providers.map{if(it.id==p.id)it.copy(active=on)else it})},
                        enabled=compatible&&!l.sourcesSaving)
                    Tool(Icons.Rounded.MoreHoriz,"管理"){selectedId=p.id}
                }
            }
        }
    }
    if(l.previewSources.isNotEmpty())Panel("导入图源预览",l::cancelSourceImport){
        Hint(l.importSummary)
        Hint("未识别的特殊规则仍可保留供编辑，但不会强制启用。确认后仅在文件写入成功时提示导入完成。")
        Button(onClick=l::confirmSourceImport,enabled=!l.importing&&!l.sourcesSaving,modifier=Modifier.fillMaxWidth()){
            Text("确认保存")
        }
        Link("取消"){l.cancelSourceImport()}
    }
    providers.find{it.id==selectedId}?.let{ p->
        var edit by remember(p.id){mutableStateOf(false)}
        var group by remember(p.id){mutableStateOf(p["bookSourceGroup"])}
        var ruleKey by remember(p.id){mutableIntStateOf(0)}
        val keys=listOf("ruleSearchList","ruleSearchName","ruleSearchNoteUrl","ruleChapterList","ruleContentUrl","ruleBookContent")
        var drafts by remember(p.id){mutableStateOf(keys.associateWith{p[it]})}
        val warnings by produceState<List<String>>(emptyList(),p){
            value=withContext(Dispatchers.IO){runCatching{p.compatibilityWarnings}.getOrDefault(emptyList())}
        }
        Panel(p.name,{selectedId=null}){
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Hint(p.host+" · "+p["bookSourceGroup"])
                Hint(reasons[p.id]?:"声明式兼容")
                if(warnings.isNotEmpty())Hint(warnings.joinToString("；",prefix="部分规则被忽略："))
                l.sourceInfo[p.id]?.let{ h->Hint("${h.status} · ${h.detail} · ${h.ms}ms") }
                Field(keyword,"输入测试关键词"){keyword=it}
                Link("检测搜索、目录和图片"){
                    if(!l.testingSources&&reasons.containsKey(p.id)&&reasons[p.id]==null)l.testSources(listOf(p),keyword)
                }
                Link(if(edit)"取消编辑" else "编辑分组和解析规则"){edit=!edit}
                if(edit){
                    Field(group,"图源分组"){group=it}
                    Filters(listOf("搜索列表","标题","链接","章节","章节链接","图片"),ruleKey){ruleKey=it}
                    val key=keys[ruleKey]
                    OutlinedTextField(drafts[key].orEmpty(),{drafts=drafts+(key to it)},modifier=Modifier.fillMaxWidth(),
                        label={Text(key)},minLines=3,maxLines=6,shape=rounded)
                    Button(onClick={
                        val updated=p.copy(rules=p.rules+drafts+("bookSourceGroup" to group))
                        l.persistSources(providers.map{if(it.id==p.id)updated else it})
                        edit=false;selectedId=null
                    },enabled=!l.sourcesSaving,modifier=Modifier.fillMaxWidth()){Text("保存规则")}
                }
                Link("删除此图源"){if(!l.sourcesSaving){l.persistSources(providers-p);selectedId=null}}
            }
        }
    }
}

@Composable
fun Downloads(l: Library) {
    Column {
        Header(l,"离线下载")
        Column(inset){
            Option("仅 Wi-Fi 下载",l.wifiOnly,"暂停后可继续下载",l::changeWifiOnly)
            if(l.queue.isNotEmpty()){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Heading("任务队列 · ${l.queue.size}",Modifier.weight(1f))
                    Link("暂停"){l.pauseDownloads()}
                    Link("继续"){l.resumeDownloads()}
                }
            }
            LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
                items(l.queue,key={it.id}){ task->
                    Column(Modifier.fillMaxWidth().clip(rounded).background(card).padding(14.dp)){
                        Line(task.book.title+" · "+task.chapter.name,true)
                        Small("${task.status} · ${task.completed}/${task.total} 页")
                        if(task.total>0)LinearProgressIndicator(progress={ (task.completed.toFloat()/task.total).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth().padding(top=7.dp))
                        if(task.error.isNotBlank())Hint(task.error)
                        Row{
                            if(task.status=="失败"||task.status=="已暂停")Link("重试"){l.retryDownload(task.id)}
                            Link("移除任务"){l.removeDownload(task.id)}
                        }
                    }
                }
                item{
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Heading("已保存",Modifier.weight(1f))
                        Small("${l.saved.size} 话 · ${l.saved.sumOf{it.bytes}/1048576} MB")
                        if(l.saved.isNotEmpty())Link("清空"){l.sheet="clearSaved"}
                    }
                    if(l.saved.isEmpty())Hint("从作品详情选择要下载的章节。")
                }
                items(l.saved,key={it.folder}){saved->
                    Row(Modifier.fillMaxWidth().clip(rounded).background(card)
                        .clickable{l.open(saved.book,true,true,l.history.find{it.book.id==saved.book.id&&it.chapter.url==saved.chapter.url}
                            ?:Spot(saved.book,saved.chapter,0,saved.count))}.padding(14.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){Line(saved.book.title,true);Small("${saved.chapter.name} · ${saved.count} 页")}
                        Link("删除"){l.erase(listOf(saved))}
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
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        shape = RoundedCornerShape(topStart=34.dp,topEnd=34.dp),
        containerColor = card,
        tonalElevation = 0.dp,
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
    val folder=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){it?.let(l::addFolder)}
    val close = { l.sheet = "" }
    when (val sheet = l.sheet) {
        "" -> Unit
        "import" ->
            Panel("添加漫画", close) {
                TileRow("导入漫画文件", "ZIP、CBZ、PDF 或图片 EPUB", Icons.Rounded.FolderOpen) {
                    close()
                    zip.launch(arrayOf("*/*"))
                }
                TileRow("导入漫画文件夹","图片文件及目录",Icons.Rounded.FolderOpen){close();folder.launch(null)}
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
private fun PageBody(l:Library,page:Screen){
    when(page){
        Screen.Home->Home(l)
        Screen.Shelf->Shelf(l)
        Screen.History->History(l)
        Screen.Settings->Settings(l)
        Screen.Search->Search(l)
        Screen.Sources->Sources(l)
        Screen.Downloads->Downloads(l)
        Screen.Detail->Detail(l)
        else->Unit
    }
}

/**
 * Horizontal push/pop with background parallax. Android predictive-back
 * samples control the actual foreground displacement; a cancelled gesture
 * returns through a spring without popping the page.
 */
@Composable
fun Root(l: Library) {
    var backProgress by remember{mutableFloatStateOf(0f)}
    var gestureActive by remember{mutableStateOf(false)}
    val coverRoute=remember{CoverRoute()}
    val glassMenu=remember{GlassMenuHost()}
    val layoutSign=if(LocalLayoutDirection.current==LayoutDirection.Rtl)-1 else 1
    var swipeSign by remember{mutableFloatStateOf(layoutSign.toFloat())}
    BackHandler(enabled=glassMenu.entry==null&&(l.screen==Screen.Home||l.sheet.isNotEmpty())){l.back()}
    PredictiveBackHandler(enabled=glassMenu.entry==null&&l.screen!=Screen.Home&&l.sheet.isEmpty()) { events ->
        try {
            gestureActive=true
            events.collect { event->
                swipeSign=if(event.swipeEdge==BackEventCompat.EDGE_RIGHT)-1f else 1f
                backProgress=event.progress.coerceIn(0f,1f)
            }
            l.back()
        } catch (_: CancellationException) {
            // The same destination remains selected; the spring animates to rest.
        } finally {gestureActive=false;backProgress=0f}
    }
    val settle by animateFloatAsState(backProgress,if(l.reduce)snap()else spring(.87f,480f),label="返回手势")
    val track=if(gestureActive)backProgress else settle
    SystemDisplay(l)
    val holder=rememberSaveableStateHolder()
    var compact by remember{mutableFloatStateOf(0f)}
    LaunchedEffect(l.screen,l.reduce){compact=0f;glassMenu.clear();coverRoute.navigate(l.screen,l.current,l.reduce)}
    val scroll=remember{
        object:NestedScrollConnection {
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset {
                compact=(compact-consumed.y/160f).coerceIn(0f,1f)
                return Offset.Zero
            }
            override suspend fun onPostFling(consumed:Velocity,available:Velocity):Velocity {
                delay(400)
                compact=0f
                return Velocity.Zero
            }
        }
    }
    val background=MaterialTheme.colorScheme.background
    Surface(Modifier.fillMaxSize(),color=background) {
        if(!l.ready)Box(contentAlignment=Alignment.Center){
            Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)){
                CircularProgressIndicator();Text("正在整理书架…")
            }
        }
        else if(l.screen==Screen.Reader)Box(Modifier.graphicsLayer{
            if(!l.reduce)translationX=size.width*track*swipeSign
        }){Reader(l)}
        else Layered(l,
            body={
                Box(Modifier.fillMaxSize().nestedScroll(scroll).clipToBounds(),contentAlignment=Alignment.TopCenter){
                    // The preceding page is visible as the user pulls the current page.
                    val preview=if(l.screen==Screen.Detail)l.previous else Screen.Home
                    if(track>.001f && l.screen!=Screen.Home && preview!=l.screen && !l.reduce)
                        Box(Modifier.fillMaxSize().background(background).graphicsLayer{
                            translationX=-(1f-track)*size.width*.25f*swipeSign
                        }.clearAndSetSemantics{}.safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
                            Box(Modifier.widthIn(max=840.dp).fillMaxSize()){PageBody(l,preview)}
                        }
                    AnimatedContent(
                        targetState=l.screen,
                        transitionSpec={
                            if(l.reduce || initialState in rootTabs && targetState in rootTabs)
                                fadeIn(tween(if(l.reduce)0 else 180)) togetherWith fadeOut(tween(if(l.reduce)0 else 140))
                            else {
                                val pop=targetState in rootTabs || initialState==Screen.Detail&&targetState==l.previous
                                if(pop){
                                    (slideInHorizontally(spring(.94f,500f)){ -it*layoutSign/3 }+fadeIn(tween(160))) togetherWith
                                        (slideOutHorizontally(spring(.93f,500f)){it*layoutSign}+fadeOut(tween(240)))
                                } else {
                                    (slideInHorizontally(spring(.94f,500f)){it*layoutSign}+fadeIn(tween(120))) togetherWith
                                        (slideOutHorizontally(spring(.95f,500f)){-it*layoutSign/3}+fadeOut(tween(230)))
                                }
                            }
                        },
                        modifier=Modifier.fillMaxSize().graphicsLayer{
                            if(!l.reduce)translationX=size.width*track*swipeSign
                        },
                        label="页面动效"
                    ){page->
                        CompositionLocalProvider(LocalCoverPage provides page.name,
                            LocalCoverRoute provides coverRoute, LocalGlassMenu provides glassMenu){
                        Box(Modifier.fillMaxSize().background(background).safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
                            Box(Modifier.widthIn(max=840.dp).fillMaxSize()){
                                holder.SaveableStateProvider(if(page==Screen.Detail)"book:"+l.current.id else page.name){
                                    PageBody(l,page)
                                }
                            }
                        }
                        }
                    }
                }
            },
            overlay={
                Box(Modifier.fillMaxSize()){
                    if(compact>.01f && l.screen in rootTabs){
                        ProgressiveEdgeVeil(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(58.dp),compact)
                    }
                    if(l.screen in rootTabs)Dock(l,Modifier.align(Alignment.BottomCenter),compact)
                    if(l.importing||l.sourcesSaving)LinearProgressIndicator(Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth())
                    CoverMorph(l,coverRoute,Modifier.matchParentSize())
                    AnchoredGlassMenu(glassMenu,Modifier.matchParentSize())
                }
            })
    }
    Dialogs(l)
}
