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
import android.content.Intent
import android.net.Uri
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
            Bubble(Icons.Rounded.Layers, "图源") { l.go(Screen.Sources) }
        }
        if (page == Screen.History && l.history.isNotEmpty()) Link("清空") { l.sheet = "history" }
    }
}

/** Publish only complete nonempty provider results. Network diagnostics are
 * reserved for source management, never exposed as titles in the storefront. */
@Composable
fun Home(l: Library) {
    val sections=remember(l.discoverySections){
        l.discoverySections.filter{
            !it.loading&&it.error.isNullOrBlank()&&it.books.any(::realBook)&&
                (it.kind==DiscoveryKind.Recommendation||it.searchFallback)
        }
    }
    val anyEnabled=l.providers.any{it.active}
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding=PaddingValues(bottom=112.dp),
        verticalArrangement=Arrangement.spacedBy(18.dp),
    ){
        item(key="header"){Header(l,"推荐")}
        when{
            l.providers.isEmpty()->item(key="no-sources"){
                EmptyLibraryArt(Icons.Rounded.AutoAwesome,"等你发现好故事",
                    "导入并启用自己的漫画图源，推荐内容就会出现在这里。",
                    "导入图源"){l.go(Screen.Sources)}
            }
            !anyEnabled->item(key="no-enabled"){
                EmptyLibraryArt(Icons.Rounded.AutoAwesome,"还没有启用的图源",
                    "启用支持原生阅读的图源来获取推荐，也可以在发现直接访问已导入的网站。",
                    "管理图源"){l.go(Screen.Sources)}
                Row(inset.fillMaxWidth(),horizontalArrangement=Arrangement.Center){
                    Link("打开发现"){l.go(Screen.Discover)}
                }
            }
            sections.isNotEmpty()->{
                items(sections,key={it.id}){section->RecommendationRail(l,section)}
                if(l.discoveryLoading)item(key="more-loading"){
                    Row(inset.fillMaxWidth().padding(vertical=8.dp),
                        horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically){
                        CircularProgressIndicator(Modifier.size(17.dp),strokeWidth=2.dp)
                        Spacer(Modifier.width(8.dp));Small("正在获取更多推荐")
                    }
                }
                item(key="discover-more"){
                    Box(inset){TileRow("探索更多漫画","浏览你导入的漫画网站",Icons.Rounded.Explore){l.go(Screen.Discover)}}
                }
            }
            l.discoveryLoading->item(key="loading"){RecommendationSkeleton()}
            else->item(key="no-recommendations"){
                EmptyLibraryArt(Icons.Rounded.AutoAwesome,"暂时没有可展示的推荐",
                    "图源暂时无法连接，或未提供有效内容。稍后重试，或者直接打开漫画网站。",
                    "重新获取"){l.refreshDiscovery()}
                Row(inset.fillMaxWidth(),horizontalArrangement=Arrangement.Center){
                    Link("打开发现"){l.go(Screen.Discover)}
                    Link("搜索漫画"){l.go(Screen.Search)}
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
private fun RecommendationSkeleton(){
    val tint=MaterialTheme.colorScheme.surfaceVariant.copy(.66f)
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Row(inset.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("正在获取推荐",fontSize=19.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
            CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=19.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
            repeat(3){
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)){
                    Box(Modifier.fillMaxWidth().aspectRatio(.72f).background(tint,RoundedCornerShape(15.dp)))
                    Box(Modifier.fillMaxWidth(.74f).height(13.dp).background(tint,RoundedCornerShape(6.dp)))
                }
            }
        }
        Box(inset){Small("正在从已启用图源获取实际漫画")}
    }
}

@Composable
private fun RecommendationRail(l:Library,section:DiscoverySection){
    val books=remember(section.books){section.books.filter(::realBook).distinctBy{it.id}}
    // Source name appears once, even when the source repeats it in its feed title.
    val source=section.providerName.trim()
    val title=section.title.trim().ifBlank{if(section.searchFallback)"搜索精选" else "漫画推荐"}
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Column(inset.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(title,fontSize=23.sp,fontWeight=FontWeight.Bold,letterSpacing=(-.45).sp,
                maxLines=2,overflow=TextOverflow.Ellipsis)
            if(source.isNotEmpty()&&!title.contains(source,ignoreCase=true))Small(source)
        }
        LazyRow(contentPadding=PaddingValues(horizontal=19.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
            items(books,key={it.id}){b->FeaturedCover(l,b,"recommendation/${section.id}")}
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

/** User-initiated external browser only. Source compatibility does not decide
 * whether its public site can be visited: even web-only imports are listed. */
private data class WebsiteEntry(val provider:Provider,val website:String?,val domain:String)

private fun openSourceWebsite(l:Library,provider:Provider){
    val url=publicSourceWebsite(provider)
    if(url==null){l.notify("此图源没有安全可访问的网站地址");return}
    runCatching{
        l.host.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    }.onFailure{l.notify("没有可打开网站的浏览器")}
}

@Composable
fun Discover(l:Library){
    var search by rememberSaveable{mutableStateOf("")}
    val all=remember(l.providers){
        l.providers.map{provider->
            val site=publicSourceWebsite(provider)
            WebsiteEntry(provider,site,site?.let{Uri.parse(it).host}.orEmpty())
        }
    }
    val entries=remember(all,search){
        val q=search.trim()
        all.filter{q.isBlank()||it.provider.name.contains(q,true)||it.domain.contains(q,true)||
            it.provider["bookSourceGroup"].contains(q,true)}
    }
    Column(Modifier.fillMaxSize()){
        Header(l,"发现")
        if(all.isEmpty()){
            EmptyLibraryArt(Icons.Rounded.Language,"你自己的漫画网址导航",
                "导入图源后，即使它暂不支持原生阅读，也可以从这里直接打开网站。",
                "导入图源"){l.go(Screen.Sources)}
        }else{
            Column(inset.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("图源网站",fontSize=20.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.3).sp)
                Field(search,"搜索网站、图源名或分组"){search=it}
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Small("${entries.size} 个图源 · ${entries.count{it.website!=null}} 个网址可打开")
                    Spacer(Modifier.weight(1f))
                    Small("轻触后在浏览器打开")
                }
            }
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(start=19.dp,end=19.dp,top=10.dp,bottom=112.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(entries.isEmpty())item{
                    Column(Modifier.fillMaxWidth().padding(vertical=36.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Icon(Icons.Rounded.Search,null,modifier=Modifier.size(33.dp),tint=mute)
                        Spacer(Modifier.height(10.dp));Small("没有匹配的网站")
                        Link("清除搜索"){search=""}
                    }
                }
                items(entries,key={it.provider.id}){entry->
                    WebsiteRow(l,entry)
                }
            }
        }
    }
}

@Composable
private fun WebsiteRow(l:Library,entry:WebsiteEntry){
    val p=entry.provider
    val safe=entry.website!=null
    val native=p.active&&l.sourceReasons.containsKey(p.id)&&l.sourceReasons[p.id]==null
    val colors=MaterialTheme.colorScheme
    val interaction=remember{MutableInteractionSource()}
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if(pressed&&!l.reduce).982f else 1f,
        if(l.reduce)snap()else spring(.97f,560f),label="网站入口")
    Glass(Modifier.fillMaxWidth().graphicsLayer{scaleX=scale;scaleY=scale},radius=19.dp,panel=true){
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(19.dp))
            .clickable(enabled=safe,interactionSource=interaction,indication=null,onClickLabel="打开网站"){
                openSourceWebsite(l,p)
            }.padding(horizontal=13.dp,vertical=13.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            val ink=if(safe)accent else mute
            Box(Modifier.size(43.dp).background(ink.copy(.095f),RoundedCornerShape(14.dp)),
                contentAlignment=Alignment.Center){
                Icon(if(safe)Icons.Rounded.Language else Icons.Rounded.LinkOff,null,
                    modifier=Modifier.size(23.dp),tint=ink)
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Line(p.name.ifBlank{"未命名图源"},true)
                Small(if(safe)entry.domain.ifBlank{"公共网站"} else "网址不可安全打开")
                if(safe)Text(if(native)"已启用原生图源" else "网页访问",fontSize=11.sp,
                    color=if(native)accent else mute,maxLines=1)
            }
            Icon(if(safe)Icons.Rounded.OpenInNew else Icons.Rounded.Block,
                if(safe)"打开网站" else "网址不可用",
                modifier=Modifier.size(20.dp),tint=if(safe)colors.onSurfaceVariant else colors.error.copy(.8f))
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

/** Management pages use a synchronous keyed handoff in either direction.
 * They contain many inputs, launchers, and nested navigation state; composing
 * a second live page underneath them causes stale content to flash at pop. */
internal fun isDirectManagementScreen(screen:Screen)=screen==Screen.Settings||screen==Screen.Sources
internal fun usesDirectManagementNavigation(from:Screen,to:Screen)=
    isDirectManagementScreen(from)||isDirectManagementScreen(to)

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
    val directBack=usesDirectManagementNavigation(l.screen,l.backPreview)
    BackHandler(enabled=glassMenu.entry==null&&(l.screen==Screen.Home||l.sheet.isNotEmpty()||directBack)){l.back()}
    // Do not instantiate a predictive Settings/Sources underlay. In particular
    // its rememberSaveable section/search/list state would not be the retained
    // screen's state, and the bottom dock would switch before the body.
    PredictiveBackHandler(enabled=glassMenu.entry==null&&l.screen!=Screen.Home&&l.sheet.isEmpty()&&!directBack) { events ->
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
    LaunchedEffect(l.screen){
        if(isDirectManagementScreen(l.screen)){
            backProgress=0f;backVelocity=0f;gestureActive=false
        }
        delay(220);committedPop=null
    }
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
            if(track>.001f&&!l.reduce&&!directBack)Box(Modifier.fillMaxSize().background(sceneBrush()).safeDrawingPadding()
                .graphicsLayer{translationX=-(1f-track)*size.width*.25f*swipeSign}.clearAndSetSemantics{}){
                StaticGlass{NavigationPreview(l,l.backPreview)}
            }
            Box(Modifier.graphicsLayer{
                if(!l.reduce)translationX=size.width*track*swipeSign
            }){Reader(l)}
        }
        else if(isDirectManagementScreen(l.screen)){
            // One actual page, one saveable-state owner, no outgoing/incoming
            // overlap and no sampled RenderNode that could contain the last
            // management screen for a frame. Other destinations keep animation.
            val page=l.screen
            StaticGlass{
                Box(Modifier.fillMaxSize().background(background).nestedScroll(scroll),contentAlignment=Alignment.TopCenter){
                    key(page){
                        CompositionLocalProvider(LocalCoverPage provides page.name,
                            LocalCoverRoute provides coverRoute,LocalGlassMenu provides glassMenu){
                            Box(Modifier.fillMaxSize().safeDrawingPadding(),contentAlignment=Alignment.TopCenter){
                                Box(Modifier.widthIn(max=840.dp).fillMaxSize()){
                                    holder.SaveableStateProvider(page.name){PageBody(l,page)}
                                }
                            }
                        }
                    }
                    if(compact>.01f&&page in rootTabs){
                        ProgressiveEdgeVeil(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(58.dp),compact)
                    }
                    if(page in rootTabs)Dock(l,Modifier.align(Alignment.BottomCenter),compact)
                    if(l.importing||l.sourcesSaving)LinearProgressIndicator(
                        Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth())
                    // Keep the source row's in-page action menu, but with static
                    // material: this branch never reads a previous RenderNode.
                    AnchoredGlassMenu(glassMenu,Modifier.matchParentSize())
                }
            }
        }
        else Layered(l,
            body={
                Box(Modifier.fillMaxSize().nestedScroll(scroll).clipToBounds(),contentAlignment=Alignment.TopCenter){
                    // The preceding page is visible as the user pulls the current page.
                    val preview=l.backPreview
                    if(track>.001f && l.screen!=Screen.Home && preview!=l.screen && !l.reduce && !directBack)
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
