@file:OptIn(coil.annotation.ExperimentalCoilApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.nestedscroll.*
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.*
import coil.request.ImageRequest
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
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
    val feedback=FeedbackEnabled.current
    val view=androidx.compose.ui.platform.LocalView.current
    TextButton(onClick={
        haptic(view,feedback)
        action()
    }){Text(text,maxLines=1)}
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
    val feedback=FeedbackEnabled.current
    val view=androidx.compose.ui.platform.LocalView.current
    val scale by animateFloatAsState(if(pressed&&!reduced).98f else 1f,
        if(reduced)snap()else spring(.95f,550f),label="设置入口")
    Row(
        Modifier.fillMaxWidth().graphicsLayer{scaleX=scale;scaleY=scale}
            .clip(RoundedCornerShape(17.dp))
            .background(if(pressed)accent.copy(.07f) else Color.Transparent)
            .clickable(interactionSource=interaction,indication=null){
                haptic(view,feedback)
                click()
            }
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
    val b = ImageRequest.Builder(l.host).allowHardware(false).apply { if(l.incognito) { memoryCachePolicy(coil.request.CachePolicy.DISABLED); diskCachePolicy(coil.request.CachePolicy.DISABLED) } }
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
                    val digest=java.security.MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
                    val hex="0123456789abcdef"
                    val key=buildString(64){for(byte in digest){val n=byte.toInt() and 255;append(hex[n ushr 4]);append(hex[n and 15])}}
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
    // A committed favorite cover is independent from website, provider and
    // ephemeral Coil disk cache; use it directly even when offline.
    val localCover = favoriteCoverToDisplay49(l,b)
    if(path.isBlank()&&localCover==null&&!l.incognito)
        LaunchedEffect(b.id,b.cover){recoverCachedFavoriteCover49(l,b)}
    AsyncImage(
        remember(path,localCover,l.incognito) {
            if(localCover!=null) ImageRequest.Builder(l.host).data(localCover).allowHardware(false).apply { if(l.incognito){ memoryCachePolicy(coil.request.CachePolicy.DISABLED); diskCachePolicy(coil.request.CachePolicy.DISABLED) } }.error(R.drawable.mist).build()
            else request(l, path, allowRollingCache=false)
        },
        b.title,
        imageLoader = l.host.images,
        modifier = sharedCoverModifier(morphKey).then(mod).background(MaterialTheme.colorScheme.surfaceVariant),
        contentScale = ContentScale.Crop,
        onSuccess = { result ->
            // Capture only an actual remote cover successfully decoded in normal mode.
            if(localCover==null&&path.startsWith("/img?"))
                rememberDecodedFavoriteCover49(l,b,result.result.drawable)
            // Do not sample the default placeholder or request a second cover.
            if(!l.incognito&&l.host.appearance.shouldSampleCover(b.id)&&(localCover!=null || path.startsWith("/img?") || path.startsWith("/local/") ||
                path.matches(Regex("p[012][0-3]\\.jpg"))))
                l.host.appearance.recordCover(b.id,localCover?.name?:path,result.result.drawable)
        }
    )
}

@Composable
fun BookTile(l: Library, b: Book, onOpen:(()->Unit)?=null,
             selected:Boolean=false,onSelect:(()->Unit)?=null,anchorArea:String="grid") {
    val last=if(l.incognito)null else l.history.find {it.book.id==b.id}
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
        Modifier.fillMaxWidth().graphicsLayer{scaleX=scale;scaleY=scale}
            .combinedClickable(interactionSource=interaction,indication=null,
                onClick={haptic(l);onOpen?.invoke() ?: run{coverRoute?.select(morphKey,b);l.open(b)}},
                onLongClick={
                    haptic(l,MistHaptic.Confirm)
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
        Text(b.title,fontSize=14.sp,fontWeight=FontWeight.SemiBold,minLines=2,maxLines=2,lineHeight=19.sp,overflow=TextOverflow.Ellipsis)
        Text(if(last==null)b.source else "读到第 ${last.page+1} 页",color=mute,fontSize=12.sp,maxLines=1,lineHeight=16.sp,overflow=TextOverflow.Ellipsis)
    }
}

@Composable
fun Header(l: Library, title: String) {
    val page=when(title){
        "推荐","首页"->Screen.Home
        "收藏","书架"->Screen.Shelf
        "发现"->Screen.Discover
        "设置"->Screen.Settings
        "搜索"->Screen.Search
        "图源"->Screen.Sources
        "离线缓存"->Screen.Downloads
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
        if(page==Screen.Shelf){
            HeaderMenu49(Icons.Rounded.KeyboardArrowDown,"收藏排序",
                display=listOf("最近收藏","最近阅读","漫画名称")[l.shelfSort],tag="shelf-category-menu"){
                listOf("最近收藏","最近阅读","漫画名称").mapIndexed{i,title->
                    GlassMenuAction(title,Icons.Rounded.Sort,selected=i==l.shelfSort){l.changeShelfSort(i)}
                }
            }
            HeaderMenu49(Icons.Rounded.Add,"添加漫画"){
                listOf(GlassMenuAction("本地导入",Icons.Rounded.FolderOpen){l.sheet="import"},
                    GlassMenuAction("链接收藏",Icons.Rounded.Link){l.sheet="link-favorite"})
            }
        }
        if (page == Screen.Discover) {
            Bubble(Icons.Rounded.Layers, "图源") { l.go(Screen.Sources) }
        }
    }
}

/** The selected source is explicit; categories retain the site's own declared names. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Home(l: Library) {
    val selectedId=l.discoverySelectedId
    val choices=l.discoverySources
    val source=choices.firstOrNull{it.id==selectedId}
    val empty=remember(selectedId){HomePresentation(selectedId)}
    val model=l.discoveryPresentation.takeIf{it.sourceId==selectedId}?:empty
    val featured=model.featured
    val rows=model.rows
    val hasContent=rows.isNotEmpty()
    val menuHost=LocalGlassMenu.current
    var expanded by rememberSaveable(selectedId){mutableStateOf(arrayListOf<String>())}
    val preview=LocalNavigationPreview.current
    val column=key(selectedId){rememberLazyListState()}
    val autoAdvance=remember(column,menuHost){derivedStateOf{
        menuHost?.entry==null&&!column.isScrollInProgress&&column.layoutInfo.visibleItemsInfo.any{it.key=="featured-carousel"}
    }}
    val pageTargets=remember(rows,expanded){
        rows.asSequence().map{it.section}.filter{it.id in expanded&&it.canLoadMore}
            .associate{"page-end-"+it.id to it.id}
    }
    val targets by rememberUpdatedState(pageTargets)
    // Read layout only inside a scrolling gesture, not at every idle layout or
    // short rail composition. One paging action per gesture, plus an explicit
    // footer fallback when a section's content fits in the viewport.
    LaunchedEffect(column,selectedId,preview){
        if(!preview){
            var requested=false
            snapshotFlow{
                val active=column.isScrollInProgress
                val target=if(!active||l.discoveryLoading||
                    (column.firstVisibleItemIndex==0&&column.firstVisibleItemScrollOffset==0))null else {
                    val visible=column.layoutInfo.visibleItemsInfo
                    visible.firstNotNullOfOrNull{(it.key as? String)?.let(targets::get)?.takeUnless{section->section in l.discoveryFailedSections}}
                        ?: "more-sections".takeIf{l.discoveryHasMore&&visible.any{item->item.key==it}}
                }
                active to target
            }.collect { (active,target)->
                if(!active)requested=false
                else if(!requested&&target!=null){
                    requested=true
                    if(target=="more-sections")l.loadMoreDiscovery() else l.loadMoreDiscovery(target)
                }
            }
        }
    }
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing=l.discoveryManualRefreshing&&hasContent,
        onRefresh={l.refreshDiscovery()},modifier=Modifier.fillMaxSize()){
        LazyColumn(Modifier.fillMaxSize(),state=column,contentPadding=PaddingValues(bottom=124.dp),
            verticalArrangement=Arrangement.spacedBy(16.dp)){
            item(key="header"){
                HomeHeader(l,source?.let(::sourceDisplayName),choices,selectedId)
            }
            when{
                l.providers.isEmpty()->item(key="no-sources"){
                    EmptyLibraryArt(Icons.Rounded.AutoAwesome,"等你发现好故事",
                        "导入并校验自己的漫画图源，已验证的推荐内容就会出现在这里。",
                        "导入图源"){l.go(Screen.Sources)}
                }
                choices.isEmpty()->item(key="no-enabled"){
                    EmptyLibraryArt(Icons.Rounded.AutoAwesome,"还没有可用的推荐图源",
                        "请在图源管理中校验支持推荐栏目的图源。没有推荐的可读图源仍可用于搜索。",
                        "管理图源"){l.go(Screen.Sources)}
                }
                hasContent->{
                    if(featured.isNotEmpty())item(key="featured-carousel",contentType="featured-carousel"){
                        HomeFeatureCarousel(l,featured,autoAdvance)
                    }
                    for(row in rows){
                        val section=row.section
                        val open=section.id in expanded
                        val entries=row.entries
                        item(key="heading-"+section.id,contentType="home-heading"){
                            Row(inset.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                Text(section.title,Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=21.sp,
                                    maxLines=2,overflow=TextOverflow.Ellipsis)
                                TextButton(onClick={expanded=ArrayList(if(open)expanded-section.id else expanded+section.id)}){
                                    Text(if(open)"收起" else "查看更多")
                                }
                            }
                        }
                        if(open){
                            itemsIndexed(row.grid,key={index,_->"row-${section.id}-$index"},contentType={_,_->"home-grid-row"}){_,gridRow->
                                Row(inset.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(11.dp)){
                                    gridRow.forEach{entry->key(entry.key){Box(Modifier.weight(1f)){HomeFeedCard(l,entry)}}}
                                    repeat(3-gridRow.size){Spacer(Modifier.weight(1f))}
                                }
                            }
                            if(section.canLoadMore)item(key="page-end-"+section.id){
                                FeedPageIndicator(
                                    failed=section.id in l.discoveryFailedSections,
                                    loading=l.discoveryLoadingSection==section.id,
                                    more={l.loadMoreDiscovery(section.id)})
                            }
                        }else item(key="rail-"+section.id,contentType="home-rail"){
                            HomeRail(l,section,entries,preview)
                        }
                    }
                    item(key="more-sections"){
                        if(!l.discoveryHasMore&&!l.discoveryLoadingMoreSections&&l.discoveryFailedSections.isEmpty())
                            Box(Modifier.fillMaxWidth().padding(vertical=12.dp),contentAlignment=Alignment.Center){Small("到底了～")}
                        else FeedPageIndicator(
                            failed=!l.discoveryHasMore&&l.discoveryFailedSections.isNotEmpty(),
                            loading=l.discoveryLoadingMoreSections,
                            more=if(l.discoveryHasMore){ {l.loadMoreDiscovery()} }else null)
                    }
                }
                l.discoveryLoading->item(key="loading"){RecommendationSkeleton()}
                else->item(key="no-recommendations"){
                    EmptyLibraryArt(Icons.Rounded.AutoAwesome,"暂时没有可展示的推荐",
                        "当前图源没有返回可展示漫画。可以重试、换源或直接搜索。",
                        "重新获取"){l.refreshDiscovery()}
                    Row(inset.fillMaxWidth(),horizontalArrangement=Arrangement.Center){
                        Link("搜索漫画"){l.go(Screen.Search)}
                    }
                }
            }
            if(!hasContent&&l.discoveryHasMore)item(key="more-sections"){
                FeedPageIndicator(false,l.discoveryLoading,more=if(!l.discoveryLoading){ {l.loadMoreDiscovery()} }else null)
            }
        }
    }
}

/** Rank/choice state remains explicit; compact popup scrolls internally. */
internal fun recommendationActions49(choices:List<Provider>,selectedId:String,
    onManage:()->Unit,onSelect:(Provider)->Unit):List<GlassMenuAction> =
    if(choices.isEmpty())listOf(GlassMenuAction("管理图源",Icons.Rounded.Layers,run=onManage))
    else choices.map{p->GlassMenuAction(sourceDisplayName(p),Icons.Rounded.Layers,
        selected=p.id==selectedId){onSelect(p)}}

@Composable
private fun FeedPageIndicator(failed:Boolean,loading:Boolean,more:(()->Unit)?=null){
    Box(Modifier.fillMaxWidth().heightIn(min=8.dp),contentAlignment=Alignment.Center){
        if(loading)CircularProgressIndicator(Modifier.padding(6.dp).size(18.dp),strokeWidth=2.dp)
        else if(failed)Small("加载暂未完成 · 下拉刷新")
        else if(more!=null)TextButton(onClick=more){Text("加载更多")}
    }
}

@Composable
private fun HomeRail(l:Library,section:DiscoverySection,entries:List<HomeFeedBook>,preview:Boolean){
    val rowState=rememberLazyListState()
    val liveCanLoad by rememberUpdatedState(section.canLoadMore)
    val liveCount by rememberUpdatedState(entries.size)
    LaunchedEffect(rowState,section.id,preview){
        if(!preview){
            var requested=false
            snapshotFlow{
                val active=rowState.isScrollInProgress
                val near=active&&liveCanLoad&&!l.discoveryLoading&&section.id !in l.discoveryFailedSections&&
                    homePageNearEnd(active,rowState.firstVisibleItemIndex,rowState.firstVisibleItemScrollOffset,
                        rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1,liveCount)
                active to near
            }.collect{(active,near)->
                if(!active)requested=false
                else if(near&&!requested){requested=true;l.loadMoreDiscovery(section.id)}
            }
        }
    }
    LazyRow(state=rowState,contentPadding=PaddingValues(horizontal=19.dp),
        horizontalArrangement=Arrangement.spacedBy(11.dp)){
        items(entries,key={it.key},contentType={"home-cover"}){entry->
            Box(Modifier.width(124.dp)){HomeFeedCard(l,entry)}
        }
        if(l.discoveryLoadingSection==section.id)item(key="rail-loading"){
            Box(Modifier.width(36.dp).height(150.dp),contentAlignment=Alignment.Center){
                CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
            }
        }
    }
}

@Composable
private fun HomeHeader(l:Library,name:String?,choices:List<Provider>,selectedId:String){
    Row(inset.fillMaxWidth().padding(top=13.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Text("推荐",Modifier.weight(1f),fontSize=32.sp,fontWeight=FontWeight.Bold,letterSpacing=(-1.1).sp)
        HeaderMenu49(Icons.Rounded.Layers,if(name==null)"切换推荐图源" else "切换推荐图源，当前：$name",
            tag="recommendation-picker-list"){
            recommendationActions49(choices,selectedId,{l.go(Screen.Sources)}){p->l.selectDiscoverySource(p.id)}
        }
    }
}

internal fun homeFeedHeading(entry:HomeFeedBook)=when{
    entry.localCatalog->"最近浏览"
    entry.searchFallback->"搜索发现"
    else->homeFeedHeading(entry.kind)
}

internal fun homeFeedHeading(kind:DiscoveryKind)=when(kind){
    DiscoveryKind.Recommendation->"精选推荐"
    DiscoveryKind.Ranking->"站点榜单"
    DiscoveryKind.Updates->"最近更新"
    else->"站点发现"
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

/** Shared cover actions use the existing in-window glass menu; alternative
 * sources remain available without repeating the same work across Home. */
@Composable
private fun HomeEntryAction(l:Library,entry:HomeFeedBook,area:String,modifier:Modifier=Modifier,
                            content:@Composable (String?)->Unit){
    val book=entry.book
    val morphKey=coverKey(book,area)
    val route=LocalCoverRoute.current
    val host=LocalGlassMenu.current
    val anchor=remember{arrayOf(Rect.Zero)}
    val interaction=remember{MutableInteractionSource()}
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if(pressed&&!l.reduce).97f else 1f,
        if(l.reduce)snap()else spring(.97f,510f),label="推荐封面")
    Box(modifier.graphicsLayer{scaleX=scale;scaleY=scale}
        .clip(RoundedCornerShape(18.dp)).onGloballyPositioned{anchor[0]=it.boundsInRoot()}
        .combinedClickable(interactionSource=interaction,indication=null,
            onClick={if(l.nativeResultAvailable(book)){haptic(l);route?.select(morphKey,book);l.open(book)}else {
                haptic(l,MistHaptic.Warning);l.notify("图源已停用或不支持原生阅读")
            }},
            onLongClick={
                haptic(l,MistHaptic.Confirm)
                if(host!=null&&anchor[0].width>0f){
                    val base=if(l.nativeResultAvailable(book))bookActions(l,book,morphKey,route) else emptyList()
                    val alternatives=entry.alternatives.filter(l::nativeResultAvailable).distinctBy{it.sid}.take(5).map{alt->
                        GlassMenuAction("其他源 · "+alt.source,Icons.Rounded.Layers){l.open(alt)}
                    }
                    host.show(anchor[0],book.title,base+alternatives)
                }
            })){ content(morphKey) }
}

/** Auto-advance pauses while swiping and remains disabled under reduced-motion
 * or predictive-back previews. Each page retains the existing native cover route. */
@Composable
private fun HomeFeatureCarousel(l:Library,entries:List<HomeFeedBook>,autoAdvance:State<Boolean>){
    if(entries.isEmpty())return
    val keys=remember(entries){entries.map{it.key}}
    // Keep the visible work (not just its numeric page) across refresh, shorter
    // lists and a return from details. Source changes get independent state.
    key(entries.first().book.sid){
        val pager=rememberPagerState(pageCount={entries.size})
        var anchor by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(keys){
            val restored=discoveryCarouselIndex(keys,anchor,pager.currentPage)
            if(restored!=pager.currentPage)pager.scrollToPage(restored)
            anchor=keys.getOrNull(restored)
            snapshotFlow{pager.settledPage}.collect{index->anchor=keys.getOrNull(index)?:anchor}
        }
        val preview=LocalNavigationPreview.current
        val canAdvance=autoAdvance.value
        LaunchedEffect(pager,l.reduce,preview,canAdvance){
            if(entries.size<2||l.reduce||preview||!canAdvance)return@LaunchedEffect
            var previous=pager.currentPage
            var quiet=0
            while(isActive){
                delay(1000L)
                if(pager.isScrollInProgress||previous!=pager.currentPage){previous=pager.currentPage;quiet=0;continue}
                if(++quiet>=6){
                    quiet=0
                    val count=pager.pageCount
                    if(count>1) pager.animateScrollToPage((pager.currentPage.coerceIn(0,count-1)+1)%count)
                    previous=pager.currentPage
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()){
            val end=if(entries.size>1)maxWidth*.23f else 19.dp
            HorizontalPager(state=pager,contentPadding=PaddingValues(start=19.dp,end=end),
                pageSpacing=12.dp,key={index->entries.getOrNull(index)?.key?:"stale-feature-$index"},verticalAlignment=Alignment.Top){index->
                entries.getOrNull(index)?.let{HomeFeature(l,it)}
            }
        }
    }
}

@Composable
private fun HomeFeature(l:Library,entry:HomeFeedBook){
    HomeEntryAction(l,entry,"home-feature",Modifier.fillMaxWidth()){key->
        Box(Modifier.fillMaxWidth().aspectRatio(.76f).heightIn(max=440.dp).clip(RoundedCornerShape(21.dp))){
            Cover(l,entry.book,Modifier.matchParentSize(),key)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to Color.Transparent,.52f to Color.Transparent,1f to Color.Black.copy(alpha=.88f))))
            Column(Modifier.align(Alignment.BottomStart).padding(17.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                Text(entry.book.title,color=Color.White,fontSize=22.sp,fontWeight=FontWeight.Bold,
                    maxLines=2,lineHeight=27.sp,overflow=TextOverflow.Ellipsis)
                if(entry.book.author.isNotBlank())Text(entry.book.author,color=Color.White.copy(alpha=.8f),
                    fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun HomeFeedCard(l:Library,entry:HomeFeedBook){
    HomeEntryAction(l,entry,"home-"+entry.key,Modifier.fillMaxWidth()){key->
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(5.dp)){
            Cover(l,entry.book,Modifier.fillMaxWidth().aspectRatio(.73f).clip(RoundedCornerShape(13.dp)),key)
            Text(entry.book.title,Modifier.fillMaxWidth().height(40.dp),fontSize=14.sp,fontWeight=FontWeight.SemiBold,
                maxLines=2,lineHeight=19.sp,overflow=TextOverflow.Ellipsis)
        }
    }
}

/** Legacy route retained for navigation restoration; never opens a browser. */
@Composable
fun Discover(l:Library){ Sources(l) }

@Composable
fun Filters(labels: List<String>, index: Int, onChange: (Int) -> Unit) {
    val view=androidx.compose.ui.platform.LocalView.current
    val feedback=FeedbackEnabled.current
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
                .clickable(interactionSource=interaction,indication=null){if(i!=index)haptic(view,feedback);onChange(i)}
                .heightIn(min=38.dp).padding(horizontal=15.dp,vertical=10.dp),contentAlignment=Alignment.Center){
                Text(name,color=if(selected)accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines=1,fontSize=13.sp,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

val gridCols = GridCells.Adaptive(99.dp)

/** Single-tap browsing, long-press management. All actions affect the current selection only. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Shelf(l: Library,onSelectionModeChanged:(Boolean)->Unit={}) {
    val stored=l.shelf.filter(::realBook)
    val books=when(l.shelfSort){
        1->{val last=l.history.associate{it.book.id to it.time};stored.sortedByDescending{last[it.id]?:0L}}
        2->stored.sortedWith(compareBy<Book>{natural(it.title)}.thenBy{it.id})
        else->stored
    }
    val preview=LocalNavigationPreview.current
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var removing by remember{mutableStateOf(false)}
    var editingCover by remember{mutableStateOf<Book?>(null)}
    val shelfMenu=LocalGlassMenu.current
    var moreAnchor by remember{mutableStateOf(Rect.Zero)}
    var pendingCover by remember { mutableStateOf<Book?>(null) }
    var showUpdateFailures by remember{mutableStateOf(false)}
    val pickCover=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val b=pendingCover
        pendingCover=null
        if(uri!=null&&b!=null)changeShelfCover(l,b,uri)
    }
    val validSelection=selected.intersect(books.map{it.id}.toSet())
    val selecting=validSelection.isNotEmpty()
    if(!preview){
        SideEffect{onSelectionModeChanged(selecting)}
        DisposableEffect(Unit){onDispose{onSelectionModeChanged(false)}}
    }
    BackHandler(!preview&&l.screen==Screen.Shelf&&selecting&&!removing&&editingCover==null&&shelfMenu?.entry==null){
        selected=emptySet()
    }
    fun touchFeedback(long:Boolean=false){
        haptic(l,if(long)MistHaptic.Confirm else MistHaptic.Tap)
    }
    fun toggle(b:Book,long:Boolean=false){
        touchFeedback(long)
        selected=if(b.id in validSelection)validSelection-b.id else validSelection+b.id
    }
    Box(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize()){
            if(selecting){
                Row(inset.fillMaxWidth().padding(top=13.dp,bottom=9.dp),
                    horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
                    Bubble(Icons.Rounded.Close,"退出收藏选择"){selected=emptySet()}
                    Text("已选 ${validSelection.size} 部漫画",fontSize=24.sp,fontWeight=FontWeight.Bold,
                        modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }else Header(l,"收藏")
            if(l.updating){
                Box(inset.fillMaxWidth().padding(bottom=7.dp)){Small("检查更新 · ${l.shelfUpdateDone} / ${l.shelfUpdateTotal}")}
            }else if(!selecting&&books.any{it.id in l.shelfUpdateFailures}){
                Row(inset.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Small("${books.count{it.id in l.shelfUpdateFailures}} 部更新失败")
                    Spacer(Modifier.weight(1f))
                    Link("详情"){showUpdateFailures=true}
                }
            }
            androidx.compose.material3.pulltorefresh.PullToRefreshBox(
                isRefreshing=l.updating&&!selecting, onRefresh={if(!selecting&&!preview){touchFeedback();l.updateShelf()}},
                modifier=Modifier.fillMaxSize()){
            if(books.isEmpty()){
                EmptyLibraryArt(Icons.Rounded.FavoriteBorder,"为喜欢的故事留个位置",
                    "收藏后的漫画会整齐地排列在这里。","浏览图源"){l.go(Screen.Sources)}
            }else LazyVerticalGrid(
                columns=GridCells.Fixed(3),
                modifier=Modifier.fillMaxSize(),
                contentPadding=PaddingValues(start=19.dp,end=19.dp,top=8.dp,bottom=if(selecting)100.dp else 116.dp),
                horizontalArrangement=Arrangement.spacedBy(11.dp),
                verticalArrangement=Arrangement.spacedBy(13.dp),
            ){
                items(books,key={it.id}){b->
                    val route=LocalCoverRoute.current
                    val key=coverKey(b,"collection")
                    val interaction=remember{MutableInteractionSource()}
                    val pressed by interaction.collectIsPressedAsState()
                    val scale by animateFloatAsState(if(pressed&&!l.reduce).965f else 1f,
                        if(l.reduce)snap()else spring(.97f,500f),label="收藏封面")
                    val checked=b.id in validSelection
                    val unread=l.bookMeta[b.id]?.unreadUpdateCount()?:0
                    Column(Modifier.fillMaxWidth().graphicsLayer{scaleX=scale;scaleY=scale}
                        .combinedClickable(interactionSource=interaction,indication=null,onLongClickLabel="选择收藏",
                            onClick={
                                if(selecting)toggle(b)
                                else{touchFeedback();route?.select(key,b);l.openFavorite(b)}
                            },onLongClick={toggle(b,true)}),
                        verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Box(Modifier.fillMaxWidth().aspectRatio(.72f).clip(RoundedCornerShape(15.dp)).border(
                        if(checked)2.dp else 1.dp,
                        if(checked)accent else mute.copy(.09f),RoundedCornerShape(15.dp))){
                        Cover(l,b,Modifier.fillMaxSize(),key)
                        if(selecting){
                            if(checked)Box(Modifier.matchParentSize().background(accent.copy(.18f)))
                            Box(Modifier.align(Alignment.TopEnd).padding(7.dp).size(28.dp).clip(CircleShape)
                                .background(if(checked)accent else Color.Black.copy(.37f))
                                .border(if(checked)0.dp else 1.dp,Color.White.copy(.9f),CircleShape),
                                contentAlignment=Alignment.Center){
                                if(checked)Icon(Icons.Rounded.Check,"已选择",tint=MaterialTheme.colorScheme.onPrimary,modifier=Modifier.size(19.dp))
                                else Box(Modifier.semantics{contentDescription="未选择"})
                            }
                        }else if(unread>0){
                            Text(if(unread>99)"99+" else unread.toString(),color=MaterialTheme.colorScheme.onPrimary,
                                fontSize=11.sp,fontWeight=FontWeight.Bold,modifier=Modifier.align(Alignment.TopEnd)
                                    .padding(6.dp).clip(CircleShape).background(accent).padding(horizontal=7.dp,vertical=4.dp)
                                    .semantics{contentDescription="$unread 话新章节待阅读"})
                        }
                        if(!selecting&&b.id in l.shelfUpdateFailures)
                            Text("更新失败",color=MaterialTheme.colorScheme.onError,fontSize=10.sp,
                                modifier=Modifier.align(Alignment.TopStart).padding(5.dp).clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error).padding(horizontal=5.dp,vertical=3.dp))
                    }
                    // Reserve two rows at every font scale for consistent baselines.
                    Text(b.title,fontSize=13.sp,fontWeight=FontWeight.Medium,lineHeight=18.sp,
                        maxLines=2,minLines=2,overflow=TextOverflow.Ellipsis,
                        modifier=Modifier.fillMaxWidth().padding(horizontal=2.dp))
                    }
                }
            }
            }
        }
        if(selecting&&!preview)Glass(Modifier.align(Alignment.BottomCenter).padding(horizontal=18.dp,vertical=9.dp)
            .fillMaxWidth(),radius=30.dp,lifted=true){
            Row(Modifier.fillMaxWidth().padding(horizontal=7.dp,vertical=7.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
                val all=validSelection.size==books.size
                ShelfAction(if(all)Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,if(all)"取消全选" else "全选",Modifier.weight(1f)){
                    touchFeedback(true);selected=if(all)emptySet() else books.map{it.id}.toSet()
                }
                ShelfAction(Icons.Rounded.Refresh,"检查更新",Modifier.weight(1f),enabled=!l.updating){
                    touchFeedback();l.updateShelf(validSelection)
                }
                ShelfAction(Icons.Rounded.DeleteOutline,"删除",Modifier.weight(1f),destructive=true){
                    touchFeedback();removing=true
                }
                ShelfAction(Icons.Rounded.MoreHoriz,"更多",Modifier.weight(1f).onGloballyPositioned{
                    moreAnchor=it.boundsInRoot()
                }){
                    touchFeedback()
                    val selectedBooks=books.filter{it.id in validSelection}
                    val single=selectedBooks.singleOrNull()
                    val actions=if(single!=null)listOf(
                        GlassMenuAction("作品详情",Icons.Rounded.Info){selected=emptySet();l.open(single)},
                        GlassMenuAction("更换封面",Icons.Rounded.Image){editingCover=single},
                        GlassMenuAction("换源",Icons.Rounded.Layers){selected=emptySet();l.openFavoriteSourceChoice50(single)}
                    )else listOf(
                        GlassMenuAction("反选",Icons.Rounded.SwapHoriz){selected=books.map{it.id}.toSet()-validSelection},
                        GlassMenuAction("清除更新提醒",Icons.Rounded.NotificationsOff){
                            l.clearShelfUpdateReminders50(validSelection)
                        }
                    )
                    shelfMenu?.show(moreAnchor,"",actions,compact=true,tag="shelf-batch-more")
                }
            }
        }
    }
    if(showUpdateFailures&&!preview)Panel("更新失败",{showUpdateFailures=false},scrollBody=false){
        LazyColumn(Modifier.heightIn(max=410.dp)){
            items(books.filter{it.id in l.shelfUpdateFailures},key={it.id}){b->
                Column(Modifier.fillMaxWidth().padding(vertical=8.dp)){
                    Line(b.title,true);Text(l.shelfUpdateFailures[b.id].orEmpty(),color=mute,fontSize=12.sp)
                }
            }
            item{Hint("收藏与已有进度已保留。可在作品详情中更换图源，或下拉重新检查。")}
        }
    }
    if(removing&&selecting&&!preview)Panel("删除 ${validSelection.size} 部收藏？",{removing=false},centered=true,showClose=false,footer={
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
            Link("取消"){removing=false}
            TextButton(onClick={
                haptic(l,MistHaptic.Warning)
                l.deleteFavorites50(validSelection)
                removing=false;selected=emptySet()
            },enabled=!l.cacheMutationBusy501){Text("确认删除",color=MaterialTheme.colorScheme.error)}
        }
    }){
        Text("此操作将同时删除这些作品已主动缓存的章节及缓存任务。本地原文件和应用内导入的漫画副本不会删除。",
            color=mute,fontSize=14.sp,lineHeight=21.sp,modifier=Modifier.padding(vertical=12.dp))
    }
    editingCover?.takeIf{!preview}?.let{b->
        FavoriteCoverPicker50(l,b,{editingCover=null},{
            editingCover=null;pendingCover=b;pickCover.launch(arrayOf("image/*"))
        })
    }
}

@Composable
private fun ShelfAction(icon:androidx.compose.ui.graphics.vector.ImageVector,label:String,mod:Modifier=Modifier,
                        enabled:Boolean=true,destructive:Boolean=false,action:()->Unit){
    val ink=if(!enabled)mute.copy(.6f) else if(destructive)MaterialTheme.colorScheme.error else LocalContentColor.current
    Column(mod.heightIn(min=53.dp).clip(RoundedCornerShape(14.dp)).clickable(enabled=enabled,role=Role.Button,onClick=action)
        .padding(horizontal=2.dp,vertical=9.dp),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(3.dp)){
        Icon(icon,null,tint=ink,modifier=Modifier.size(21.dp))
        Text(label,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=ink)
    }
}

/** Explicit, source-independent cover selection; one search only when opened. */
@Composable
private fun FavoriteCoverPicker50(l:Library,book:Book,close:()->Unit,pickLocal:()->Unit){
    var candidates by remember(book){mutableStateOf<List<Book>>(emptyList())}
    var selected by remember(book){mutableStateOf<Book?>(null)}
    var loading by remember(book){mutableStateOf(true)}
    var error by remember(book){mutableStateOf("")}
    var saving by remember(book){mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(book){
        try{candidates=l.favoriteCoverCandidates50(book)}
        catch(e:CancellationException){throw e}
        catch(_:Exception){error="封面搜索失败，可重新打开或选择本地图片。"}
        finally{loading=false}
    }
    Panel("更换封面",close,centered=true,scrollBody=false,footer={
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
            verticalAlignment=Alignment.CenterVertically){
            Link("本地图片",pickLocal)
            Button(enabled=selected!=null&&!saving,onClick={
                val chosen=selected ?: return@Button
                saving=true
                scope.launch{
                    try{if(changeShelfCoverFromSource50(l,book,chosen))close()}
                    finally{saving=false}
                }
            }){Text("应用封面")}
        }
    }){
        Text(book.title,fontSize=15.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
        Text("仅更换封面，阅读图源与进度不变。请核对作品和作者。",fontSize=12.sp,color=mute)
        if(loading||saving)LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=5.dp))
        if(error.isNotBlank())Hint(error)
        else if(!loading&&candidates.isEmpty())Hint("未找到可匹配封面，可选择本地图片。")
        if(candidates.isNotEmpty())LazyVerticalGrid(columns=GridCells.Fixed(2),
            modifier=Modifier.fillMaxWidth().heightIn(max=375.dp),
            horizontalArrangement=Arrangement.spacedBy(9.dp),
            verticalArrangement=Arrangement.spacedBy(9.dp)){
            items(candidates,key={it.sid+"|"+it.cover}){candidate->
                val checked=selected==candidate
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .clickable(enabled=!saving){haptic(l);selected=candidate}
                    .padding(4.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                    Box(Modifier.fillMaxWidth().aspectRatio(.76f).clip(RoundedCornerShape(10.dp))
                        .border(if(checked)2.dp else 0.dp,if(checked)accent else Color.Transparent,RoundedCornerShape(10.dp))){
                        AsyncImage(request(l,candidate.cover,allowRollingCache=false),candidate.title,
                            imageLoader=l.host.images,modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                        if(checked)Icon(Icons.Rounded.CheckCircle,"已选择",tint=accent,
                            modifier=Modifier.align(Alignment.TopEnd).padding(5.dp).size(26.dp).background(card,CircleShape))
                    }
                    Text(candidate.title,maxLines=2,overflow=TextOverflow.Ellipsis,fontSize=12.sp)
                    Small(candidate.source.ifBlank{"图源"}+" · "+candidate.author.ifBlank{"作者未知"})
                    Text(if(coverMatchRank50(book,candidate)==0)"标题作者一致" else "请核对作品",
                        color=mute,fontSize=10.sp,maxLines=1)
                }
            }
        }
        if(customCoverFile(l,book.id)!=null)Link("恢复原封面"){resetShelfCover(l,book.id);close()}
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

private data class SearchRenderInput49(val results:List<Book>,val providers:List<Provider>,
    val health:Map<String,SourceHealth>,val saved:List<Saved>)

@Composable
fun Search(l: Library) {
    var choice by remember(l.searchRevision49){mutableStateOf<Pair<List<Book>,Boolean>?>(null)}
    var grouped by remember(l.searchRevision49){mutableStateOf<List<SearchCard49>>(emptyList())}
    val focusRequester=remember{FocusRequester()}
    // The root saves the Search page when a detail takes over. A new session
    // gets its own stable key and therefore starts at row zero.
    val gridState=key(l.searchRevision49){rememberLazyGridState()}
    val keyboard=LocalSoftwareKeyboardController.current
    val focus=LocalFocusManager.current
    val preview=LocalNavigationPreview.current
    LaunchedEffect(l,l.searchRevision49,preview){
        if(!preview)snapshotFlow{SearchRenderInput49(l.results,l.providers,l.sourceInfo,l.saved)}
            .collectLatest{input->
                val rendered=withContext(Dispatchers.Default){searchCards49(input.results,input.providers,input.health,input.saved)}
                grouped=rendered
            }
    }
    LaunchedEffect(preview){
        if(!preview&&l.searchFocusRequested49){
            // Wait until the incoming field is laid out before requesting the IME.
            withFrameNanos{}
            focusRequester.requestFocus()
            withFrameNanos{}
            keyboard?.show()
            l.consumeSearchFocus49()
        }
    }
    fun submit(word:String?=null){
        if(word!=null)l.query=word
        focus.clearFocus();keyboard?.hide();l.search()
    }
    fun open(book:Book){
        if(l.nativeResultAvailable(book)){
            focus.clearFocus();keyboard?.hide();choice=null;l.open(book)
        }else{choice=null;l.notify("该图源当前不可用，请重新搜索")}
    }
    Column {
        Header(l,"搜索")
        Column(inset){
            Row(verticalAlignment=Alignment.CenterVertically){
                Field(l.query,"漫画名或关键词",Modifier.weight(1f).focusRequester(focusRequester).testTag("manga-search-field"),{submit()},l::editSearchQuery501)
                if(l.pending==0)Link("搜索"){submit()}else Link("停止"){l.stopSearch49()}
            }
            if(l.pending>0)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            val initial=l.searchPage==0||l.query.isBlank()||normalizeSearchWord49(l.query)!=l.activeQuery
            val showHistory=(initial||l.query.isBlank())&&!l.incognito&&l.searchHistory49.isNotEmpty()
            if(showHistory) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Heading("最近搜索",Modifier.weight(1f))
                    Link("清除历史"){l.clearSearchHistory49()}
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(bottom=28.dp)){
                    items(l.searchHistory49,key={it}){word->
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                            Row(Modifier.weight(1f).clip(rounded).clickable{haptic(l);submit(word)}.padding(vertical=8.dp),
                                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                                Icon(Icons.Rounded.History,null,tint=mute,modifier=Modifier.size(18.dp))
                                Text(word,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                            }
                            Tool(Icons.Rounded.Close,"删除搜索记录：$word"){l.removeSearchHistory49(word)}
                        }
                    }
                }
            }else{
                Heading(if(initial)"开始搜索" else "结果 · ${grouped.size} 部")
                if(initial)Hint("输入漫画名，搜索已启用的可读图源或自己的收藏。")
                else if(grouped.isEmpty()&&l.pending==0&&l.results.isEmpty())Hint(
                    if(l.searchFailureCount49>0)"没有找到漫画，部分图源请求失败。可重试或换个关键词。"
                    else "没有找到可在雾漫中阅读的漫画，可以换个关键词。")
                LazyVerticalGrid(gridCols,state=gridState,modifier=Modifier.testTag("manga-search-results"),
                    contentPadding=PaddingValues(bottom=30.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),
                    verticalArrangement=Arrangement.spacedBy(16.dp)){
                    items(if(initial)emptyList()else grouped,key={it.key}){entry->
                        Column {
                            BookTile(l,entry.representative,onOpen={
                                if(entry.ambiguous.isNotEmpty())choice=entry.ambiguous to true
                                else open(entry.representative)
                            },anchorArea="search")
                            if(entry.confirmed.size>1)Text("${entry.confirmed.size} 个来源",fontSize=11.sp,color=mute,
                                maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.fillMaxWidth()
                                    .heightIn(min=36.dp).clip(RoundedCornerShape(9.dp)).clickable{
                                        haptic(l);choice=entry.confirmed to false
                                    }.padding(vertical=8.dp))
                            else if(entry.ambiguous.isNotEmpty())Text("同名待确认",fontSize=11.sp,color=mute,
                                maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.fillMaxWidth().heightIn(min=36.dp)
                                    .padding(vertical=8.dp))
                            else Spacer(Modifier.height(36.dp))
                        }
                    }
                    if(!initial && l.pending==0&&l.canSearchMore)item(span={GridItemSpan(maxLineSpan)}){Link("加载更多"){l.search(true)}}
                }
            }
        }
    }
    choice?.let{(books,ambiguous)->Panel(
        if(ambiguous)"选择作品" else "选择来源",{choice=null},centered=true,scrollBody=false){
        Column(Modifier.fillMaxWidth().heightIn(max=365.dp)){
            if(ambiguous)Hint("同名作品可能不同，请核对封面和作者。")
            LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false),verticalArrangement=Arrangement.spacedBy(4.dp)){
                items(books,key={it.sid+"|"+it.url.ifBlank{it.id}}){book->
                    Row(Modifier.fillMaxWidth().clip(rounded).background(card).clickable{haptic(l,MistHaptic.Confirm);open(book)}.padding(8.dp),
                        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
                        Cover(l,book,Modifier.size(45.dp,60.dp).clip(RoundedCornerShape(9.dp)))
                        Column(Modifier.weight(1f)){
                            Text(book.title,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(listOf(book.source,book.author.ifBlank{"作者未知"}).filter{it.isNotBlank()}.joinToString(" · "),
                                color=mute,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Rounded.ChevronRight,null,tint=mute,modifier=Modifier.size(18.dp))
                    }
                }
            }
        }
    }}
}

@Composable
fun Downloads(l: Library) {
    var checkRevision by remember{mutableIntStateOf(0)}
    var checking by remember{mutableStateOf(false)}
    // Automatic checks are bounded to visible rows. An explicit check
    // snapshots the current list once; adding one task does not restart it.
    LaunchedEffect(checkRevision){
        if(checkRevision==0)return@LaunchedEffect
        checking=true
        try{l.checkCacheRecords501(l.saved.toList(),all=true)}finally{checking=false}
    }
    val integrity=l.cacheIntegrity501
    val complete=l.saved.filter{integrity[it.folder]==true}
    val damaged=l.saved.count{integrity[it.folder]==false}
    Column {
        Header(l,"离线缓存")
        Column(inset){
            Option("仅 Wi-Fi 缓存",l.wifiOnly,"暂停后可继续缓存",l::changeWifiOnly)
            if(l.pendingCacheCleanup501.isNotEmpty()||l.pendingLocalCleanup502.isNotEmpty()){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){Small("${l.pendingCacheCleanup501.size+l.pendingLocalCleanup502.size} 项文件待清理")}
                    Link("重试清理"){l.retryCacheCleanup501()}
                }
            }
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
                        Small("${cacheStatus50(task.status)} · ${task.completed}/${task.total} 页")
                        if(task.total>0)LinearProgressIndicator(progress={ (task.completed.toFloat()/task.total).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth().padding(top=7.dp))
                        if(task.error.isNotBlank())Hint(task.error.replace("下载","缓存"))
                        Row{
                            if(task.status=="失败"||task.status=="已暂停")Link("重试"){l.retryDownload(task.id)}
                            Link("移除任务"){l.removeDownload(task.id)}
                        }
                        }
                    }
                }
                item{
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Heading("已缓存",Modifier.weight(1f))
                        Small("${complete.size} 话 · ${l.saved.sumOf{it.bytes}/1048576} MB")
                        if(l.saved.isNotEmpty())Link("清空"){l.sheet="clearSaved"}
                    }
                    if(l.saved.isEmpty())Hint("从作品详情选择要缓存的章节。")
                    else Row(verticalAlignment=Alignment.CenterVertically){
                        Small(if(checking)"正在检查缓存…" else "待修复 $damaged 话")
                        Spacer(Modifier.weight(1f))
                        if(!checking)Link("检查缓存"){checkRevision++}
                    }
                }
                items(l.saved,key={it.folder}){saved->
                    LaunchedEffect(saved,checking){
                        if(!checking)l.checkVisibleCacheRecord502(saved)
                    }
                    Glass(Modifier.fillMaxWidth(),radius=22.dp,panel=true){
                    Row(Modifier.fillMaxWidth().clickable{l.openDownloaded(saved)}.padding(14.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Line(saved.book.title,true);Small("${saved.chapter.name} · ${saved.count} 页")
                            if(integrity[saved.folder]==false)Text("缓存不完整",fontSize=12.sp,color=MaterialTheme.colorScheme.error)
                            else if(integrity[saved.folder]==null)Small("待检查缓存")
                        }
                        if(integrity[saved.folder]==false)Link("修复本话"){l.repairCachedChapter501(saved)}
                        Link("删除"){l.erase(listOf(saved))}
                    }
                    }
                }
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
        "link-favorite"->LinkedFavoritePanel(l,close)
        "clear-dock-resume"->Panel("清除最近续读？",close,centered=true,showClose=false,footer={
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                Link("取消",close)
                Button(onClick={l.clearDockResume50();close()}){Text("清除")}
            }
        }){Text("仅清除 Dock 中的最近阅读，收藏进度与已缓存内容将保留。",fontSize=14.sp,color=mute)}
        "import" ->
            Panel("本地导入", close) {
                TileRow("导入漫画文件", "ZIP、CBZ、PDF 或图片 EPUB", Icons.Rounded.FolderOpen) {
                    close()
                    zip.launch(arrayOf("*/*"))
                }
                TileRow("导入漫画文件夹","图片文件及目录",Icons.Rounded.FolderOpen){close();folder.launch(null)}
                TileRow("从相册添加", "多选图片，按文件名排序", Icons.Rounded.PhotoLibrary) {
                    close()
                    photos.launch(arrayOf("image/*"))
                }
            }
        "local-library" -> Panel("本地漫画",close,scrollBody=false) {
            val copies=l.localCopies
            LazyColumn(Modifier.heightIn(max=420.dp)){
                if(copies.isEmpty())item{Hint("还未导入本地漫画")}
                items(copies,key={it.id}){b->
                    TileRow(b.title,
                        if(l.shelf.any{it.id==b.id}) "已收藏 · ${b.pages?.size?:0} 页" else "未收藏 · ${b.pages?.size?:0} 页",
                        Icons.Rounded.AutoStories){
                        close();l.open(b)
                    }
                }
                item{Hint("移出收藏不删除本地副本，打开作品详情即可重新收藏或单独删除副本。")}
            }
        }
        "clearSources",
        "clearSaved",
        "local",
        "cache" -> {
            val msg =
                when (sheet) {
                    "clearSources" -> "移除全部图源？已缓存的章节将保留。"
                    "clearSaved" -> "删除所有已缓存的章节？"
                    "local" -> "移除本地副本和书签？原文件将保留。"
                    else -> "清理临时图片缓存？"
                }
            CenteredGlassDialog50("确认操作",close,showClose=false,footer={
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                    TextButton(onClick=close){Text("取消")}
                    TextButton(onClick={
                        close()
                        when(sheet){
                            "clearSources"->l.persistSources(emptyList())
                            "clearSaved"->l.erase(l.saved)
                            "local"->l.deleteLocalCopy()
                            else->l.clearImageCache()
                        }
                    },enabled=!l.shelfMutationBusy501){Text("确定",color=MaterialTheme.colorScheme.error)}
                }
            }){Text(msg)}
        }
        else -> ReaderDialogs(l)
    }
    if(l.sheet.isEmpty())l.favoritePrompt?.let{book->
        Panel("喜欢这个故事吗？",{l.confirmFavoritePrompt(false)},centered=true,showClose=false,footer={
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                Link("暂不收藏"){l.confirmFavoritePrompt(false)}
                Button(onClick={l.confirmFavoritePrompt(true)}){Text("加入收藏")}
            }
        }){
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                Cover(l,book,Modifier.size(52.dp,72.dp).clip(rounded))
                Text(book.title,Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            Hint("收藏后可在书架继续阅读。")
        }
    }
}

@Composable
private fun LinkedFavoritePanel(l:Library,close:()->Unit){
    var address by remember{mutableStateOf("")}
    var hint by remember{mutableStateOf("")}
    var problem by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var matches by remember{mutableStateOf<List<Book>>(emptyList())}
    var selected by remember{mutableStateOf<Book?>(null)}
    val scope=rememberCoroutineScope()
    Panel("链接收藏",close,centered=true,scrollBody=false){
      LazyColumn {
       item {
        OutlinedTextField(address,{address=it;matches=emptyList();selected=null;problem=""},enabled=!busy,
            label={Text("漫画作品链接")},singleLine=true,modifier=Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(hint,{hint=it;matches=emptyList();selected=null;problem=""},enabled=!busy,
            label={Text("漫画名称（首次识别时填写）")},singleLine=true,modifier=Modifier.fillMaxWidth())
        Hint("仅识别已启用图源的真实作品；不会导入图源或打开浏览器。")
        if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error,fontSize=13.sp)
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(matches.isEmpty())Button(enabled=!busy&&address.isNotBlank(),onClick={
            busy=true;problem=""
            scope.launch{
                try{
                    matches=l.resolveLinkedFavorites(address,hint)
                    selected=matches.singleOrNull()
                    if(matches.isEmpty())problem="未匹配该作品链接，请核对漫画名或从搜索打开收藏。"
                }catch(e:CancellationException){throw e}
                catch(e:Exception){problem=e.message.orEmpty().ifBlank{"链接识别失败"}}
                finally{busy=false}
            }
        }){Text("识别作品")}
       }
       if(matches.isNotEmpty()){
                items(matches,key={it.sid+"|"+it.url}){book->
                    Row(Modifier.fillMaxWidth().clip(rounded).clickable{selected=book}.padding(8.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Cover(l,book,Modifier.size(44.dp,58.dp).clip(RoundedCornerShape(8.dp)))
                        Column(Modifier.weight(1f)){Line(book.title,true);Small(book.source)}
                        if(selected==book)Icon(Icons.Rounded.Check,"已选择",tint=accent)
                    }
                }
                item{Button(enabled=selected!=null,onClick={selected?.let{if(l.addLinkedFavorite(it))close()}}){Text("确认收藏")}}
       }
      }
    }
}

@Composable
private fun PageBody(l:Library,page:Screen,onSelectionModeChanged:(Boolean)->Unit={}){
    when(page){
        Screen.Home->Home(l)
        Screen.Shelf->Shelf(l,onSelectionModeChanged)
        Screen.Discover->Discover(l) // retained only for legacy route/data compatibility
        Screen.Settings->Settings(l,onSelectionModeChanged)
        Screen.Search->Search(l)
        Screen.Sources->Sources(l,onSelectionModeChanged)
        Screen.SourceBrowse->SourceBrowseScreen(l)
        Screen.Downloads->Downloads(l)
        Screen.Cache->CacheManagementScreen50(l)
        Screen.Detail->Detail(l)
        else->Unit
    }
}

/** These management route names remain part of the published navigation API. */
internal fun isDirectManagementScreen(screen:Screen)=screen==Screen.Settings||screen==Screen.Sources||screen==Screen.SourceBrowse
internal fun usesDirectManagementNavigation(from:Screen,to:Screen)=
    isDirectManagementScreen(from)||isDirectManagementScreen(to)

/**
 * A page change commits a single live composition. The previous page's
 * SaveableStateProvider preserves its scroll/input state, without composing a
 * second predictive underlay or sampling an outgoing RenderNode. In particular
 * Reader -> Shelf -> Home never overlaps two readers, restores window chrome
 * only once, and renders the incoming page over the same opaque root surface.
 * Native BackHandler commits only completed gestures; cancellation is inert.
 */
@Composable
fun Root(l: Library) {
    val page=l.screen
    val holder=rememberSaveableStateHolder()
    val coverRoute=remember{CoverRoute()}
    val glassMenu=remember{GlassMenuHost()}
    var dockHidden by remember(page){mutableStateOf(false)}
    val canCollapse=page in rootTabs&&l.host.appearance.compactDock&&!dockHidden&&l.sheet.isEmpty()
    var compact by remember(page,canCollapse){mutableStateOf(false)}
    val density=LocalDensity.current.density
    val policy=remember(page,canCollapse,density){DockScrollPolicy(23f*density)}
    val lastScroll=remember(page){longArrayOf(0L)}
    var fastScroll by remember(page){mutableStateOf(false)}
    val scroll=remember(policy,lastScroll){
        object:NestedScrollConnection{
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset {
                // Both horizontal carousel/rail and vertical list flings can
                // invalidate the live backdrop. Only vertical finger input
                // changes the dock's compact target.
                if(kotlin.math.abs(consumed.x)>.5f||kotlin.math.abs(consumed.y)>.5f){
                    lastScroll[0]=android.os.SystemClock.uptimeMillis()
                    if(!fastScroll)fastScroll=true
                }
                if(canCollapse&&source==NestedScrollSource.UserInput&&
                    (consumed.y!=0f||available.y!=0f)){
                    val delta=if(consumed.y!=0f)consumed.y else available.y.coerceAtLeast(0f)
                    compact=policy.consume(delta)
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(fastScroll,page){
        if(fastScroll){
            do {
                delay(180)
            }while(android.os.SystemClock.uptimeMillis()-lastScroll[0]<180)
            fastScroll=false
        }
    }
    BackHandler(enabled=glassMenu.entry==null){l.back()}
    LaunchedEffect(page,l.reduce){
        glassMenu.clear()
        coverRoute.navigate(page,l.current,l.reduce)
    }
    // Subtle single-page entrance on ordinary browsing routes. Management,
    // Reader and reduced-motion transitions deliberately commit
    // without any opacity/translation or secondary page overlap.
    var prior by remember{mutableStateOf(page)}
    val safeEntrance= !l.reduce&&prior!=page&&prior!=Screen.Reader&&page!=Screen.Reader&&
        prior!=Screen.Search&&page!=Screen.Search&&
        !usesDirectManagementNavigation(prior,page)
    val entrance=remember(page){Animatable(if(safeEntrance)1f else 0f)}
    var captureReady by remember(page){mutableStateOf(false)}
    LaunchedEffect(page,l.reduce){
        prior=page
        withFrameNanos { }
        captureReady=true
        if(l.reduce)entrance.snapTo(0f)
        else entrance.animateTo(0f,spring(.99f,550f))
    }
    SystemDisplay(l)
    val background=MaterialTheme.colorScheme.background
    Surface(Modifier.fillMaxSize(),color=background){
        if(!l.ready)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
            Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)){
                CircularProgressIndicator();Text("正在整理书架…")
            }
        }
        else if(page==Screen.Reader){
            // Reader owns its own glass layer and page background. No root
            // dock, preview page, or outgoing captured surface is drawn here.
            Reader(l)
        }
        else Layered(l,
            capture=captureReady&&!dockHidden&&entrance.value<.01f&&
                (page in rootTabs||glassMenu.entry!=null),
            inMotion=fastScroll,sceneKey=page,
            body={
                Box(Modifier.fillMaxSize().nestedScroll(scroll).clipToBounds()
                    .then(if(glassMenu.entry!=null)Modifier.clearAndSetSemantics{}else Modifier),
                    contentAlignment=Alignment.TopCenter){
                    val stateKey=when(page){Screen.Detail->"book:"+l.current.id;Screen.SourceBrowse->"source:"+l.sourceBrowseId;else->page.name}
                    key(page,stateKey){
                        CompositionLocalProvider(LocalCoverPage provides page.name,
                            LocalCoverRoute provides coverRoute,LocalGlassMenu provides glassMenu){
                            Box(Modifier.fillMaxSize().background(background).safeDrawingPadding(),
                                contentAlignment=Alignment.TopCenter){
                                Box(Modifier.widthIn(max=840.dp).fillMaxSize().graphicsLayer{
                                    translationY=if(l.reduce)0f else entrance.value*7f*density
                                }){
                                    holder.SaveableStateProvider(stateKey){
                                        PageBody(l,page){dockHidden=it}
                                    }
                                }
                            }
                        }
                    }
                }
            },
            overlay={
                Box(Modifier.fillMaxSize()){
                    if(page in rootTabs&&!dockHidden)Dock(l,Modifier.align(Alignment.BottomCenter),
                        if(compact&&canCollapse)1f else 0f)
                    if(page!=Screen.Sources&&(l.importing||l.sourcesSaving))LinearProgressIndicator(
                        Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth())
                    CoverMorph(l,coverRoute,Modifier.matchParentSize())
                    AnchoredGlassMenu(glassMenu,Modifier.matchParentSize())
                }
            })
    }
    Dialogs(l)
    if(l.restoreMutationBusy502)CenteredGlassDialog50("正在恢复备份",{},showClose=false){
        Text("正在合并图源及个人记录，完成后即可继续操作。")
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

