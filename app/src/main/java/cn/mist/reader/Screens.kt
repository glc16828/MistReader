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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

val accent: Color
    @Composable get() = MaterialTheme.colorScheme.primary
val card: Color
    @Composable get() = MaterialTheme.colorScheme.surface
val mute: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val inset = Modifier.padding(horizontal = 19.dp)
val rounded = RoundedCornerShape(22.dp)
internal val LocalNavigationPreview=staticCompositionLocalOf{false}
private val legacyDemoIds=setOf("s0","s1","s2")
private fun realBook(b:Book)=b.id !in legacyDemoIds || b.local || b.sid.isNotBlank()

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
    val interaction=remember{MutableInteractionSource()}
    val pressed by interaction.collectIsPressedAsState()
    val reduced=ReduceMotion.current
    val scale by animateFloatAsState(if(pressed&&!reduced).98f else 1f,
        if(reduced)snap()else spring(.95f,550f),label="设置入口")
    Row(
        Modifier.fillMaxWidth().graphicsLayer{scaleX=scale;scaleY=scale}
            .clip(RoundedCornerShape(17.dp))
            .background(if(pressed)accent.copy(.07f) else Color.Transparent)
            .clickable(interactionSource=interaction,indication=null,onClick=click)
            .padding(horizontal=12.dp,vertical=13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(accent.copy(.17f),accent.copy(.065f)))),
            contentAlignment=Alignment.Center) { Icon(icon,null,tint=accent,modifier=Modifier.size(22.dp)) }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Line(title, true)
            Small(sub)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = mute.copy(.70f),modifier=Modifier.size(20.dp))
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

fun request(l: Library, path: String, allowRollingCache:Boolean=true): ImageRequest {
    val b = ImageRequest.Builder(l.host).allowHardware(false)
    if(allowRollingCache&&!l.incognito)rollingChapterCache(l).imageFile(path)?.let{
        return b.data(it).error(R.drawable.mist).build()
    }
    when {
        path.startsWith("/img?") -> {
            val rq=runCatching{Network.imageRequest(path)}.getOrNull()
            if(rq==null)b.data(R.drawable.mist) else {
                b.data(rq.url.toString())
                for((name,value) in rq.headers)b.addHeader(name,value)
                if(rq.headers.size>0){
                    val key=java.security.MessageDigest.getInstance("SHA-256")
                        .digest(path.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
                    b.setParameter("mist_image_header_identity",key,key);b.diskCacheKey(key)
                }
            }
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
    val page=when(title){
        "推荐","首页"->Screen.Home
        "收藏","书架"->Screen.Shelf
        "发现"->Screen.Discover
        "历史"->Screen.History
        "设置"->Screen.Settings
        "搜索"->Screen.Search
        "图源"->Screen.Sources
        "离线下载"->Screen.Downloads
        else->l.screen
    }
    Row(
        inset.fillMaxWidth().padding(top=13.dp,bottom=9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (page !in rootTabs) Bubble(Icons.Rounded.ArrowBack, "返回") { l.back() }
        Text(
            title,
            Modifier.weight(1f),
            maxLines = 1,
            fontWeight = FontWeight.Bold,
            fontSize = 32.sp,
            letterSpacing = (-1.1).sp,
        )
        if (page == Screen.Home) {
            Bubble(Icons.Rounded.History, "阅读历史") { l.go(Screen.History) }
            Bubble(Icons.Rounded.Layers, "图源") { l.go(Screen.Sources) }
        }
        if (page == Screen.Shelf) {
            Bubble(Icons.Rounded.Download, "离线下载") { l.go(Screen.Downloads) }
            Bubble(Icons.Rounded.Add, "添加漫画") { l.sheet = "import" }
        }
        if (page == Screen.Discover) {
            Bubble(Icons.Rounded.Refresh, "刷新发现") { l.refreshDiscovery() }
            Bubble(Icons.Rounded.Layers, "图源") { l.go(Screen.Sources) }
        }
        if (page == Screen.History && l.history.isNotEmpty()) Link("清空") { l.sheet = "history" }
    }
}

/** No synthetic titles: recommendations come exclusively from a provider's
 * explicitly labelled browse feed. Empty or unsupported providers stay honest. */
@Composable
fun Home(l: Library) {
    val recommended=l.discoverySections.filter{it.kind==DiscoveryKind.Recommendation}
    val sections=if(recommended.any{it.books.isNotEmpty()})recommended
        else l.discoverySections.filter{it.searchFallback}.ifEmpty{recommended}
    val anyEnabled=l.providers.any{it.active}
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom=112.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key="header"){Header(l,"推荐")}
        when{
            !anyEnabled->item(key="no-sources"){
                EmptyLibraryArt(
                    icon=Icons.Rounded.AutoAwesome,
                    title="等你发现好故事",
                    message="导入并启用自己的漫画图源，推荐内容就会出现在这里。",
                    actionTitle="导入图源",action={l.go(Screen.Sources)}
                )
            }
            sections.any{it.books.isNotEmpty()}->{
                items(sections,key={it.id}){ section->
                    DiscoveryRail(l,section,featured=section.books.isNotEmpty())
                }
                item(key="discover-more"){
                    Box(inset){TileRow("探索更多漫画","查看图源提供的分类和榜单",Icons.Rounded.Explore){l.go(Screen.Discover)}}
                }
            }
            l.discoveryLoading->item(key="loading"){
                DiscoveryPlaceholder("正在寻找推荐","正在从已启用图源获取推荐栏目…",true)
            }
            else->item(key="no-recommendations"){
                EmptyLibraryArt(Icons.Rounded.AutoAwesome,
                    "暂无推荐栏目",
                    if(l.discoveryCapableSources>0)"已启用图源暂未返回明确的推荐栏目。可以到发现查看实际可用内容。"
                    else "当前已启用图源未提供声明式的推荐或发现规则。仍可以搜索漫画。",
                    if(l.discoveryCapableSources>0)"打开发现" else "搜索漫画",
                    {l.go(if(l.discoveryCapableSources>0)Screen.Discover else Screen.Search)})
                if(l.discoveryCapableSources>0)Row(inset.fillMaxWidth(),horizontalArrangement=Arrangement.Center){
                    Link("重新获取"){l.refreshDiscovery()}
                }
            }
        }
    }
}

@Composable
private fun EmptyLibraryArt(icon:androidx.compose.ui.graphics.vector.ImageVector,title:String,message:String,
                            actionTitle:String,action:()->Unit){
    val colors=MaterialTheme.colorScheme
    Column(inset.fillMaxWidth().padding(top=22.dp,bottom=20.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(13.dp)){
        // Original decorative scene, not a fabricated comic cover.
        Box(Modifier.size(152.dp),contentAlignment=Alignment.Center){
            val pale=colors.primary.copy(if(colors.background.luminance()<.4f).16f else .075f)
            Box(Modifier.size(145.dp).background(Brush.radialGradient(listOf(pale,Color.Transparent)),CircleShape))
            Box(Modifier.offset((-23).dp,15.dp).size(61.dp,85.dp).graphicsLayer{rotationZ=-12f}
                .background(colors.surfaceVariant.copy(.60f),RoundedCornerShape(18.dp)))
            Glass(Modifier.offset(12.dp,(-8).dp).size(83.dp,105.dp).graphicsLayer{rotationZ=9f},radius=22.dp,panel=true){
                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                    Icon(icon,null,tint=accent,modifier=Modifier.size(37.dp))
                }
            }
        }
        Text(title,fontSize=24.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.5).sp)
        Text(message,color=mute,fontSize=14.sp,lineHeight=22.sp,textAlign=androidx.compose.ui.text.style.TextAlign.Center,
            modifier=Modifier.widthIn(max=300.dp))
        Button(onClick=action,shape=RoundedCornerShape(19.dp),modifier=Modifier.padding(top=5.dp).semantics{contentDescription=actionTitle}){
            Text(actionTitle,Modifier.padding(horizontal=14.dp,vertical=3.dp),fontWeight=FontWeight.SemiBold)
        }
    }
}

@Composable
private fun DiscoveryPlaceholder(title:String,message:String,loading:Boolean){
    Column(inset.fillMaxWidth().padding(vertical=30.dp),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(13.dp)){
        if(loading)CircularProgressIndicator(Modifier.size(28.dp),strokeWidth=2.5.dp)
        Text(title,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
        Text(message,color=mute,fontSize=13.sp,lineHeight=20.sp,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun DiscoveryRail(l:Library, section:DiscoverySection,featured:Boolean=false){
    val books=remember(section.books){section.books.filter(::realBook).distinctBy{it.id}}
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Row(inset.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(section.title,fontSize=if(featured)24.sp else 21.sp,fontWeight=FontWeight.Bold,
                    letterSpacing=(-.45).sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                Small(section.providerName)
            }
            if(section.loading)CircularProgressIndicator(Modifier.size(19.dp),strokeWidth=2.dp)
            else if(!section.error.isNullOrBlank())Tool(Icons.Rounded.Refresh,"重试栏目"){l.refreshDiscovery()}
        }
        when{
            books.isNotEmpty()->LazyRow(
                contentPadding=PaddingValues(horizontal=19.dp),
                horizontalArrangement=Arrangement.spacedBy(12.dp),
            ){
                itemsIndexed(books,key={_,book->book.id}){i,b->
                    if(featured){
                        FeaturedCover(l,b,"recommendation/${section.id}")
                    }else{
                        Box(Modifier.width(126.dp)){
                            BookTile(l,b,anchorArea="discovery/${section.id}")
                            if(section.kind==DiscoveryKind.Ranking){
                                Text((i+1).toString().padStart(2,'0'),fontSize=12.sp,fontWeight=FontWeight.Bold,
                                    color=Color.White,modifier=Modifier.align(Alignment.TopStart).padding(7.dp)
                                        .clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(.60f)).padding(7.dp,4.dp))
                            }
                        }
                    }
                }
            }
            section.loading->Box(inset.fillMaxWidth()){LinearProgressIndicator(Modifier.fillMaxWidth())}
            else->Box(inset){Small(section.error?.take(120)?:"图源暂未返回条目")}
        }
    }
}

@Composable
private fun FeaturedCover(l:Library,b:Book,area:String){
    val morphKey=coverKey(b,area)
    val route=LocalCoverRoute.current
    val menu=LocalGlassMenu.current
    var anchor by remember{mutableStateOf(Rect.Zero)}
    val interaction=remember{MutableInteractionSource()}
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if(pressed&&!l.reduce).97f else 1f,
        if(l.reduce)snap()else spring(.97f,510f),label="推荐封面")
    Box(Modifier.width(231.dp).aspectRatio(.83f).graphicsLayer{scaleX=scale;scaleY=scale}
        .clip(RoundedCornerShape(23.dp)).onGloballyPositioned{anchor=it.boundsInRoot()}
        .combinedClickable(interactionSource=interaction,indication=null,
            onClick={route?.select(morphKey,b);l.open(b)},
            onLongClick={if(menu!=null&&anchor.width>0f)menu.show(anchor,b.title,bookActions(l,b,morphKey,route))})){
        Cover(l,b,Modifier.fillMaxSize(),morphKey)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color.Transparent,.42f to Color.Transparent,1f to Color.Black.copy(.78f))))
        Column(Modifier.align(Alignment.BottomStart).padding(17.dp)){
            Text(b.title,color=Color.White,fontSize=21.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(b.author.isNotBlank())Text(b.author,color=Color.White.copy(.84f),fontSize=13.sp,maxLines=1)
        }
    }
}

@Composable
fun Discover(l:Library){
    var filter by rememberSaveable{mutableIntStateOf(0)}
    val anyEnabled=l.providers.any{it.active}
    val selectedKind=when(filter){1->DiscoveryKind.Category;2->DiscoveryKind.Ranking;3->DiscoveryKind.Updates;else->null}
    val sections=l.discoverySections.filter{selectedKind==null||it.kind==selectedKind}
    Column(Modifier.fillMaxSize()){
        Header(l,"发现")
        if(anyEnabled)Column(inset){
            Filters(listOf("全部","分类","榜单","更新"),filter){filter=it}
        }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=114.dp),
            verticalArrangement=Arrangement.spacedBy(17.dp)){
            if(!anyEnabled)item{
                EmptyLibraryArt(Icons.Rounded.Explore,"世界很大，故事很多","添加自己的漫画图源，探索它实际提供的分类、榜单和更新。",
                    "导入图源"){l.go(Screen.Sources)}
            }
            else if(sections.isEmpty()){
                item{
                    DiscoveryPlaceholder(
                        if(l.discoveryLoading)"正在获取栏目" else if(filter==0)"暂无发现内容" else "暂时没有此类栏目",
                        if(filter!=0&&!l.discoveryLoading)"当前图源未提供这一类型的栏目，切换全部可查看其他内容。"
                        else l.discoveryStatus.ifBlank{"仅展示图源实际提供的栏目；不会生成虚构榜单。"},
                        l.discoveryLoading)
                    if(!l.discoveryLoading)Row(inset.fillMaxWidth(),horizontalArrangement=Arrangement.Center){
                        Link("重新获取"){l.refreshDiscovery()}
                        Link("搜索漫画"){l.go(Screen.Search)}
                    }
                }
            }else{
                items(sections,key={it.id}){section->DiscoveryRail(l,section)}
            }
            if(anyEnabled&&l.discoveryHasMore&&!l.discoveryLoading)item(key="more"){
                Box(inset.fillMaxWidth(),contentAlignment=Alignment.Center){
                    OutlinedButton(onClick=l::loadMoreDiscovery){Text("加载更多栏目")}
                }
            }
        }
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
    val books=l.shelf.filter(::realBook)
    var remove by remember{mutableStateOf<Book?>(null)}
    BackHandler(!LocalNavigationPreview.current&&remove!=null){remove=null}
    Column(Modifier.fillMaxSize()){
        Header(l,"收藏")
        if(books.isEmpty()){
            EmptyLibraryArt(Icons.Rounded.FavoriteBorder,"为喜欢的故事留个位置",
                "收藏后的漫画会整齐地排列在这里。","去发现"){l.go(Screen.Discover)}
        }else LazyVerticalGrid(
            columns=GridCells.Adaptive(103.dp),
            modifier=Modifier.fillMaxSize(),
            contentPadding=PaddingValues(start=19.dp,end=19.dp,top=7.dp,bottom=116.dp),
            horizontalArrangement=Arrangement.spacedBy(10.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp),
        ){
            items(books,key={it.id}){b->
                val route=LocalCoverRoute.current
                val key=coverKey(b,"collection")
                val interaction=remember{MutableInteractionSource()}
                val pressed by interaction.collectIsPressedAsState()
                val scale by animateFloatAsState(if(pressed&&!l.reduce).965f else 1f,
                    if(l.reduce)snap()else spring(.97f,500f),label="收藏封面")
                Box(Modifier.fillMaxWidth().aspectRatio(.70f).graphicsLayer{scaleX=scale;scaleY=scale}
                    .clip(RoundedCornerShape(13.dp)).combinedClickable(
                        interactionSource=interaction,indication=null,onLongClickLabel="移出收藏",
                        onClick={route?.select(key,b);l.open(b)},
                        onLongClick={
                            if(l.touch)l.host.window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            remove=b
                        })){
                    Cover(l,b,Modifier.fillMaxSize(),key)
                }
            }
        }
    }
    remove?.let{b->
        if(!LocalNavigationPreview.current)AlertDialog(
            onDismissRequest={remove=null},
            title={Text("移出收藏？")},
            text={Text("将「${b.title}」从收藏中移除。已下载章节、本地文件、书签和阅读历史都会保留。")},
            confirmButton={TextButton(onClick={
                // Deliberately do not call favorite(): local books used to delete their
                // local copy in that path. Collection removal modifies only the shelf.
                l.shelf=l.shelf.filterNot{it.id==b.id};l.keep("shelf",l.shelf)
                l.notify("已移出收藏");remove=null
            }){Text("移出收藏",color=MaterialTheme.colorScheme.error)}},
            dismissButton={Link("取消"){remove=null}},
        )
    }
}

@Composable
fun History(l: Library) {
    Column {
        Header(l, "历史")
        val entries=l.history.filter{realBook(it.book)}
        if (entries.isEmpty()) Box(inset) { Hint("还没有阅读记录") }
        LazyColumn(
            contentPadding = PaddingValues(start = 19.dp, end = 19.dp, bottom = 185.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            items(entries, key = { it.book.id }) { r ->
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
        .background(MaterialTheme.colorScheme.surfaceVariant.copy(.24f)).toggleable(value=checked,role=Role.Switch,onValueChange=change,interactionSource=interaction,indication=null)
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
            val grouped=(if(initial)emptyList() else l.results.filter(::realBook)).groupBy{normalizeBookTitle(it.title).ifBlank{it.id}}.values.toList()
            Heading(if(initial)"开始搜索" else "结果 · ${grouped.size} 部")
            if(initial)Hint("输入漫画名，搜索已启用的图源或你自己的收藏。")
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
                    Glass(Modifier.fillMaxWidth(),radius=22.dp,panel=true){
                        Column(Modifier.fillMaxWidth().padding(14.dp)){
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
                    Glass(Modifier.fillMaxWidth(),radius=22.dp,panel=true){
                    Row(Modifier.fillMaxWidth().clickable{l.open(saved.book,true,true,l.history.find{it.book.id==saved.book.id&&it.chapter.url==saved.chapter.url}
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Panel(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        shape = RoundedCornerShape(topStart=34.dp,topEnd=34.dp),
        containerColor = MaterialTheme.colorScheme.surface.copy(.98f),
        tonalElevation = 0.dp,
    ) {
        StaticGlass {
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
                                l.clearImageCache()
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
        Screen.Discover->Discover(l)
        Screen.History->History(l)
        Screen.Settings->Settings(l)
        Screen.Search->Search(l)
        Screen.Sources->Sources(l)
        Screen.Downloads->Downloads(l)
        Screen.Detail->Detail(l)
        else->Unit
    }
}

/** Previewing the reader must not start a second reader, reset its progress,
 * or initiate a fresh network request just because the user touched Back. */
@Composable
private fun NavigationPreview(l:Library,page:Screen){
    CompositionLocalProvider(LocalNavigationPreview provides true){
        if(page==Screen.Reader){
            Box(Modifier.fillMaxSize().background(Color(0xff121216)),contentAlignment=Alignment.Center){
                val path=l.pages.getOrNull(l.pos)
                if(!path.isNullOrBlank()){
                    AsyncImage(remember(path){
                        request(l,path).newBuilder().networkCachePolicy(coil.request.CachePolicy.DISABLED).build()
                    },null,imageLoader=l.host.images,contentScale=ContentScale.Fit,modifier=Modifier.fillMaxSize())
                }
                Text(l.current.title,color=Color.White,modifier=Modifier.align(Alignment.TopCenter).padding(16.dp),
                    maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }else PageBody(l,page)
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
    var backVelocity by remember{mutableFloatStateOf(0f)}
    var gestureActive by remember{mutableStateOf(false)}
    var committedPop by remember{mutableStateOf<Pair<Screen,Screen>?>(null)}
    val coverRoute=remember{CoverRoute()}
    val glassMenu=remember{GlassMenuHost()}
    val layoutSign=if(LocalLayoutDirection.current==LayoutDirection.Rtl)-1 else 1
    var swipeSign by remember{mutableFloatStateOf(layoutSign.toFloat())}
    BackHandler(enabled=glassMenu.entry==null&&(l.screen==Screen.Home||l.sheet.isNotEmpty())){l.back()}
    PredictiveBackHandler(enabled=glassMenu.entry==null&&l.screen!=Screen.Home&&l.sheet.isEmpty()) { events ->
        val from=l.screen
        val destination=l.backPreview
        var lastTime=System.nanoTime()
        try {
            gestureActive=true
            backVelocity=0f
            events.collect { event->
                val now=System.nanoTime()
                swipeSign=if(event.swipeEdge==BackEventCompat.EDGE_RIGHT)-1f else 1f
                val next=event.progress.coerceIn(0f,1f)
                val seconds=((now-lastTime)/1e9f).coerceAtLeast(.008f)
                backVelocity=((next-backProgress)/seconds).coerceIn(-4f,4f)
                backProgress=next
                lastTime=now
            }
            if(!l.reduce){
                // Complete the same finger-driven displacement. The incoming page
                // is already underneath, so the ensuing page change must not slide again.
                animate(backProgress,1f,initialVelocity=backVelocity.coerceAtLeast(0f),
                    animationSpec=spring(.98f,620f)){v,_->backProgress=v.coerceIn(0f,1f)}
                committedPop=from to destination
            }
            l.back()
            backProgress=0f
            backVelocity=0f
        } catch (_: CancellationException) {
            // Cancellation leaves the currently displayed progress intact;
            // the effect below takes it back to zero with the same velocity.
        } finally {gestureActive=false}
    }
    LaunchedEffect(gestureActive,l.reduce){
        if(!gestureActive){
            if(l.reduce)backProgress=0f
            else animate(backProgress,0f,initialVelocity=backVelocity,
                animationSpec=spring(.98f,520f)){v,_->if(!gestureActive)backProgress=v.coerceIn(0f,1f)}
            backVelocity=0f
        }
    }
    LaunchedEffect(l.screen){delay(220);committedPop=null}
    val track=backProgress
    SystemDisplay(l)
    val holder=rememberSaveableStateHolder()
    var compact by remember{mutableFloatStateOf(0f)}
    LaunchedEffect(l.screen,l.reduce){compact=0f;glassMenu.clear();coverRoute.navigate(l.screen,l.current,l.reduce||committedPop?.second==l.screen)}
    val scroll=remember{
        object:NestedScrollConnection {
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset {
                if(l.screen in rootTabs&&l.host.appearance.compactDock&&!l.reduce){
                    compact=(compact-consumed.y/140f).coerceIn(0f,1f)
                }
                return Offset.Zero
            }
            override suspend fun onPostFling(consumed:Velocity,available:Velocity):Velocity {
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
        else if(l.screen==Screen.Reader)Box(Modifier.fillMaxSize()){
            if(track>.001f&&!l.reduce)Box(Modifier.fillMaxSize().background(sceneBrush()).safeDrawingPadding()
                .graphicsLayer{translationX=-(1f-track)*size.width*.25f*swipeSign}.clearAndSetSemantics{}){
                StaticGlass{NavigationPreview(l,l.backPreview)}
            }
            Box(Modifier.graphicsLayer{
                if(!l.reduce)translationX=size.width*track*swipeSign
            }){Reader(l)}
        }
        else Layered(l,
            body={
                Box(Modifier.fillMaxSize().nestedScroll(scroll).clipToBounds(),contentAlignment=Alignment.TopCenter){
                    // The preceding page is visible as the user pulls the current page.
                    val preview=l.backPreview
                    if(track>.001f && l.screen!=Screen.Home && preview!=l.screen && !l.reduce)
                        Box(Modifier.fillMaxSize().background(sceneBrush()).graphicsLayer{
                            translationX=-(1f-track)*size.width*.25f*swipeSign
                        }.clearAndSetSemantics{}.safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
                            Box(Modifier.widthIn(max=840.dp).fillMaxSize()){NavigationPreview(l,preview)}
                        }
                    AnimatedContent(
                        targetState=l.screen,
                        transitionSpec={
                            if(l.reduce || committedPop==(initialState to targetState))
                                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                            else if(initialState in rootTabs && targetState in rootTabs)
                                fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                            else {
                                val pop=l.navigationIsBack || targetState in rootTabs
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
                        Box(Modifier.fillMaxSize().background(sceneBrush()).safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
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
