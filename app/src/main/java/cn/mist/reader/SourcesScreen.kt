@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import kotlin.math.abs
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect

private enum class SourceCondition(val title:String) {
    Unchecked("未校验"), Available("校验通过"), NativePending("原生规则待适配"), RulePending("规则待确认"),
    Network("网络异常"), NoMatch("暂无匹配"), AccessRestricted("访问受限"), Authorization("需要授权"), Preview("仅预览"), Recheck("部分可用"), ContentFailure("不可用")
}

/** Static rule compatibility isn't a network result. Raw diagnostics are confined to the detail sheet. */
private fun sourceCondition(reason:String?,compatible:Boolean,health:SourceHealth?):SourceCondition {
    if(reason!=null || health?.status in setOf("不兼容","原生待适配","原生规则待适配")) return SourceCondition.NativePending
    if(!compatible) return SourceCondition.RulePending
    return when(health?.status) {
        "正常","可用" -> SourceCondition.Available
        "失败","检测失败" -> SourceCondition.ContentFailure
        "网络异常" -> SourceCondition.Network
        "暂无匹配" -> SourceCondition.NoMatch
        "访问受限" -> SourceCondition.AccessRestricted
        "需要授权" -> SourceCondition.Authorization
        "仅预览" -> SourceCondition.Preview
        "部分可用" -> SourceCondition.Recheck
        "待检查","待复查" -> {
            val message=health?.detail.orEmpty().lowercase()
            when {
                listOf("未找到匹配","暂无匹配","没有搜索结果","无匹配","无搜索结果").any{it in message} -> SourceCondition.NoMatch
                listOf("验证码","访问受限","人机验证","访问限制","拒绝访问","限流","captcha","cloudflare","http 403","http 429").any{it in message} -> SourceCondition.AccessRestricted
                listOf("网络","超时","连接","域名","证书","https","dns","timeout","timed out","unable to resolve host","http ","socket","connection").any{it in message} -> SourceCondition.Network
                else -> SourceCondition.Recheck
            }
        }
        else -> SourceCondition.Unchecked
    }
}

private fun sourceTone(condition:SourceCondition,health:SourceHealth?):SourceHealthTone =
    when {
        condition==SourceCondition.NativePending -> SourceHealthTone.Red
        health!=null -> health.tone
        condition==SourceCondition.Unchecked -> SourceHealthTone.Gray
        else -> SourceHealthTone.Yellow
    }

/** Stable semantic colors, independent of the selected app accent. Use contrast-safe tones in both themes. */
@Composable
private fun conditionColor(condition:SourceCondition,health:SourceHealth?=null):Color {
    val dark=LocalContentColor.current.luminance()>.5f
    return when(sourceTone(condition,health)){
        SourceHealthTone.Gray -> mute
        SourceHealthTone.Green -> if(dark)Color(0xff79D9A1) else Color(0xff27874D)
        SourceHealthTone.Yellow -> if(dark)Color(0xffFFA94D) else Color(0xffB56816)
        SourceHealthTone.Red -> MaterialTheme.colorScheme.error
    }
}

private val LocalSourceHaptics=staticCompositionLocalOf{false}
@Composable
private fun sourceHaptic(kind:MistHaptic=MistHaptic.Tap):()->Unit {
    val enabled=rememberUpdatedState(LocalSourceHaptics.current)
    val view=rememberUpdatedState(androidx.compose.ui.platform.LocalView.current)
    val effect=rememberUpdatedState(kind)
    return remember { { haptic(view.value,enabled.value,effect.value) } }
}

/** Tap to browse. Management only appears after a deliberate long press.
 * Root suppresses its normal Dock while our selection bar or a modal is active. */
@Composable
fun Sources(l: Library, onSelectionModeChanged: (Boolean)->Unit = {}) {
    CompositionLocalProvider(LocalSourceHaptics provides l.touch){SourcesBody(l,onSelectionModeChanged)}
}

@Composable
private fun SourcesBody(l: Library,onSelectionModeChanged:(Boolean)->Unit) {
    if (LocalNavigationPreview.current) { SourcesPreview(l);return }
    val providers=l.providers
    val reasons=l.sourceReasons
    val health=l.sourceInfo
    val compatibleIds=remember(providers,reasons){
        providers.filter{reasons.containsKey(it.id)&&reasons[it.id]==null}.map{it.id}.toSet()
    }
    val allIds=remember(providers){providers.map{it.id}.toSet()}
    val tones=remember(providers,reasons,health,compatibleIds){providers.associate{p->
        p.id to sourceTone(sourceCondition(reasons[p.id],p.id in compatibleIds,health[p.id]),health[p.id])
    }}
    val counts=remember(tones){tones.values.groupingBy{it}.eachCount()}
    val groupCounts=remember(providers){providers.asSequence().flatMap{sourceGroups(it).asSequence()}.groupingBy{it}.eachCount()}
    val groups=remember(groupCounts){groupCounts.keys.sortedWith(String.CASE_INSENSITIVE_ORDER)}
    var searchExpanded by rememberSaveable{mutableStateOf(false)}
    var searchFocused by remember{mutableStateOf(false)}
    val focusManager=LocalFocusManager.current
    val listState=rememberLazyListState()
    val density=LocalDensity.current
    val revealThreshold=with(density){44.dp.toPx()}
    val currentSearchExpanded by rememberUpdatedState(searchExpanded)

    var filter by rememberSaveable{mutableStateOf("")}
    val currentFilter by rememberUpdatedState(filter)
    val currentSearchFocused by rememberUpdatedState(searchFocused)
    var statusFilter by rememberSaveable{mutableStateOf<SourceHealthTone?>(null)}
    var groupFilter by rememberSaveable{mutableStateOf<String?>(null)}
    var selecting by remember{mutableStateOf(false)}
    var selection by remember{mutableStateOf<Set<String>>(emptySet())}
    var swipeId by remember{mutableStateOf<String?>(null)}
    var editingId by remember{mutableStateOf<String?>(null)}
    var deleteConfirm by remember{mutableStateOf<Set<String>?>(null)}
    var showImport by remember{mutableStateOf(false)}
    var showSubscriptions by remember{mutableStateOf(false)}
    val batchMenu=LocalGlassMenu.current
    var batchAnchor by remember{mutableStateOf(Rect.Zero)}
    var showProgress by remember{mutableStateOf(false)}
    var manualCheckIds by remember{mutableStateOf<Set<String>?>(null)}
    var manualFollowup by remember{mutableStateOf(false)}
    var showAi by remember{mutableStateOf(false)}
    var groupAction by remember{mutableStateOf<String?>(null)}
    var seenCompletion by remember{mutableIntStateOf(l.sourceTestCompletion)}
    var exportIds by remember{mutableStateOf<Set<String>?>(null)}
    val view=remember(providers,filter,statusFilter,groupFilter,tones) {
        val group=groupFilter
        providers.filter{p->(statusFilter==null||tones[p.id]==statusFilter)&&
            (group==null||group in sourceGroups(p))&&
            "${sourceDisplayName(p)} ${p.name} ${p.host} ${sourceGroups(p).joinToString(" ")}".contains(filter.trim(),true)}
    }
    val visibleIds=remember(view){view.map{it.id}.toSet()}
    val selected=remember(selection,visibleIds){sourceVisibleSelection(selection,visibleIds)}
    val confirmedFailures=remember(health,allIds,l.failedSourceIds){
        l.failedSourceIds.intersect(allIds).filter{health[it]?.tone==SourceHealthTone.Red}.toSet()
    }
    LaunchedEffect(visibleIds){
        selection=sourceVisibleSelection(selection,visibleIds)
        if(swipeId?.let{it !in visibleIds}==true)swipeId=null
    }
    LaunchedEffect(filter,statusFilter,groupFilter){
        if(view.isNotEmpty())listState.scrollToItem(0)
    }
    val mutableSources=!l.importing&&l.ready&&!l.sourcesSaving
    val editing=providers.firstOrNull{it.id==editingId}
    val anyModal=editing!=null||deleteConfirm!=null||showImport||showSubscriptions||
        showProgress||manualCheckIds!=null||showAi||groupAction!=null||l.previewImportReport!=null
    LaunchedEffect(l.sourceTestCompletion) {
        if(l.sourceTestCompletion!=seenCompletion) {
            seenCompletion=l.sourceTestCompletion
            // Only the visible screen which initiated an explicit manual check
            // may prepare red selection. Never interrupt new work or navigate.
            if(manualFollowup&&l.screen==Screen.Sources&&!anyModal&&!selecting&&confirmedFailures.isNotEmpty()){
                filter="";groupFilter=null;statusFilter=SourceHealthTone.Red
                selecting=true;selection=confirmedFailures;swipeId=null
            }
            manualFollowup=false
        }
    }
    val updateDock=rememberUpdatedState(onSelectionModeChanged)
    SideEffect{updateDock.value(selecting||anyModal)}
    DisposableEffect(Unit){onDispose{updateDock.value(false)}}
    val feedback=sourceHaptic()
    val scope=rememberCoroutineScope()
    val ctx=LocalContext.current
    fun clearSelection(){feedback();selection=emptySet();selecting=false;swipeId=null}
    fun closeSearch(){
        focusManager.clearFocus(force=true)
        searchExpanded=false;searchFocused=false;filter=""
    }
    val currentSelecting by rememberUpdatedState(selecting)
    val currentCollapse by rememberUpdatedState<()->Unit>({ if(filter.isBlank()&&!searchFocused) searchExpanded=false })
    // Positive finger motion at the list's top, not overscroll/fling or a horizontal row swipe,
    // reveals the field. Once a query/focus exists it cannot disappear while the user searches.
    val searchReveal=remember(listState,revealThreshold){
        object:NestedScrollConnection{
            private var amount=0f
            override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset{
                if(source!=NestedScrollSource.UserInput||currentSelecting||
                    abs(available.x)>abs(available.y)){amount=0f;return Offset.Zero}
                val atTop=!listState.canScrollBackward
                amount=when{
                    !currentSearchExpanded&&atTop&&available.y>0f -> (amount.coerceAtLeast(0f)+available.y)
                    currentSearchExpanded&&currentFilter.isBlank()&&!currentSearchFocused&&available.y<0f -> (amount.coerceAtMost(0f)+available.y)
                    else -> 0f
                }
                if(amount>=revealThreshold){searchExpanded=true;amount=0f}
                else if(amount<=-revealThreshold){currentCollapse();amount=0f}
                return Offset.Zero
            }
            override suspend fun onPreFling(available:Velocity):Velocity{amount=0f;return Velocity.Zero}
            override suspend fun onPostFling(consumed:Velocity,available:Velocity):Velocity{amount=0f;return Velocity.Zero}
        }
    }
    fun toggle(id:String){
        if(id !in visibleIds)return
        haptic(l,MistHaptic.Confirm)
        manualFollowup=false;selecting=true;swipeId=null
        selection=if(id in selected)selected-id else selected+id
    }
    fun move(ids:Set<String>,top:Boolean){if(mutableSources&&ids.isNotEmpty())l.persistSources(sourceBulkPosition(providers,ids,top))}
    fun requestValidation(ids:Set<String>){if(ids.isNotEmpty()&&l.ready)manualCheckIds=ids}

    fun chooseCategory(tone:SourceHealthTone?,group:String?){
        manualFollowup=false;selection=emptySet();selecting=false;statusFilter=tone;groupFilter=group;swipeId=null
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        uri?.let{l.prepareSourceImport(it)}
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        uri?.let{
            val ids=exportIds
            if(ids==null)l.notify("选择已失效，请重新选择图源")
            else l.exportSources(it,l.providers.filter{p->p.id in ids})
        }
        exportIds=null
    }
    BackHandler(enabled=l.screen==Screen.Sources&&!anyModal&&(selecting||searchExpanded||swipeId!=null)){
        when{
            selecting -> clearSelection()
            swipeId!=null -> swipeId=null
            searchExpanded -> closeSearch()
        }
    }

    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(start=16.dp,end=10.dp,top=8.dp,bottom=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
            Column(Modifier.weight(1f)){
                Text(if(selecting)"已选 ${selected.size}/${visibleIds.size}" else "图源",
                    fontSize=if(selecting)19.sp else 26.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            if(selecting){
                Tool(Icons.Rounded.Close,"退出选择",feedback=false){clearSelection()}
            }else{
                val label=groupFilter?:statusFilter?.let(::toneTitle)?: "全部"
                HeaderMenu49(Icons.Rounded.ExpandMore,"分类，当前：$label",display=label,
                    tag="source-category-list"){
                    sourceCategoryActions49(allIds.size,counts,groups,groupCounts,statusFilter,groupFilter,::chooseCategory)
                }
                HeaderMenu49(Icons.Rounded.Add,"导入图源"){
                    buildList{
                        if(mutableSources){
                            add(GlassMenuAction("链接导入",Icons.Rounded.Link){
                                manualFollowup=false;swipeId=null;showImport=true
                            })
                            add(GlassMenuAction("文件导入",Icons.Rounded.FolderOpen){
                                manualFollowup=false;swipeId=null;pick.launch(arrayOf("*/*"))
                            })
                        }
                        add(GlassMenuAction("图源订阅",Icons.Rounded.Layers){showSubscriptions=true})
                        add(GlassMenuAction("AI 制源",Icons.Rounded.AutoAwesome){showAi=true})
                    }
                }
            }
        }
        if(searchExpanded&&!selecting)Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=5.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
            SourceSearchField(filter,Modifier.weight(1f),onFocus={searchFocused=it}){manualFollowup=false;filter=it}
            Tool(Icons.Rounded.Close,"收起搜索"){closeSearch()}
        }
        if(l.importing||l.sourcesSaving||l.testingSources){
            Column(Modifier.fillMaxWidth().padding(horizontal=17.dp,vertical=3.dp)){
                if(l.testingSources){
                    LinearProgressIndicator(progress={(l.sourceTestDone.toFloat()/l.sourceTestTotal.coerceAtLeast(1)).coerceIn(0f,1f)},
                        modifier=Modifier.fillMaxWidth().height(2.dp))
                    Row(Modifier.heightIn(min=30.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("正在后台校验 ${l.sourceTestDone}/${l.sourceTestTotal}",color=mute,fontSize=12.sp,
                            modifier=Modifier.weight(1f).clickable{feedback();showProgress=true})
                        TextButton(onClick={feedback();l.cancelSourceTests()},contentPadding=PaddingValues(horizontal=6.dp)){Text("停止",fontSize=12.sp)}
                    }
                }
                if(l.importing||l.sourcesSaving) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                    Row(Modifier.heightIn(min=30.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(if(l.importing)l.sourceImportPhase.ifBlank{"正在处理…"} else "正在保存…",color=mute,fontSize=12.sp,modifier=Modifier.weight(1f))
                        if(l.sourceImportCancelable)TextButton(onClick=l::cancelPendingSourceImport,contentPadding=PaddingValues(horizontal=6.dp)){Text("取消",fontSize=12.sp)}
                    }
                }
            }
        }
        if(providers.isEmpty()){
            if(l.importing||l.sourcesSaving)Spacer(Modifier.weight(1f))
            else Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp).padding(bottom=90.dp),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Icon(Icons.Rounded.Layers,null,tint=accent,modifier=Modifier.size(42.dp))
                    Text("还没有图源",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                    Text("导入雾漫原生 JSON，或通过 AI 制源创建规则。",color=mute,fontSize=13.sp)
                    Button(onClick={showImport=true},enabled=mutableSources){
                        Icon(Icons.Rounded.Add,null,Modifier.size(18.dp));Spacer(Modifier.width(4.dp));Text("导入图源")
                    }
                }
            }
        } else if(view.isEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text("没有匹配的图源",color=mute)
                    TextButton(onClick={filter="";chooseCategory(null,null)}){Text("清除分类和搜索")}
                }
            }
        } else{
            LaunchedEffect(listState.isScrollInProgress){if(listState.isScrollInProgress){swipeId=null;manualFollowup=false}}
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("source-list").nestedScroll(searchReveal)
                .semantics{
                    customActions=listOf(CustomAccessibilityAction(if(searchExpanded)"收起图源搜索" else "展开图源搜索"){
                        if(searchExpanded)closeSearch() else searchExpanded=true
                        true
                    })
                },state=listState,
                contentPadding=PaddingValues(start=15.dp,end=15.dp,top=3.dp,bottom=if(selecting)5.dp else 108.dp),
                verticalArrangement=Arrangement.spacedBy(5.dp)){
                items(view,key={it.id}){p->
                    SourceListRow(p,reasons[p.id],health[p.id],p.id in compatibleIds,selecting,p.id in selected,
                        onTap={when{
                            selecting->toggle(p.id)
                            swipeId!=null->swipeId=null
                            else->{feedback();manualFollowup=false;l.openSourceBrowse(p.id)}
                        }},
                        onLongPress={toggle(p.id)},
                        swipeOpen=swipeId==p.id,
                        onSwipe={open->if(!selecting){haptic(l,if(open)MistHaptic.Confirm else MistHaptic.Tap);swipeId=if(open)p.id else null}},
                        canManage=mutableSources,
                        pinned=sourceIsPinned(p),
                        onBeginSwipe={manualFollowup=false;if(swipeId!=p.id)swipeId=null},
                        onEdit={swipeId=null;editingId=p.id},
                        onEnabled={swipeId=null;l.setSourceEnabled(setOf(p.id),!p.active)},
                        onMove={swipeId=null;if(mutableSources)l.persistSources(sourceSetPinned(providers,setOf(p.id),!sourceIsPinned(p)))},
                        onDelete={swipeId=null;deleteConfirm=setOf(p.id)})
                }
            }
        }
        if(selecting){
            Glass(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=7.dp),radius=22.dp,lifted=true){
                Row(Modifier.fillMaxWidth().padding(horizontal=4.dp,vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(0.dp),verticalAlignment=Alignment.CenterVertically){
                    val allSelected=visibleIds.isNotEmpty()&&selected.size==visibleIds.size
                    SourceAction(if(allSelected)Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        if(allSelected)"取消全选" else "全选",Modifier.weight(1f),
                        enabled=visibleIds.isNotEmpty(),kind=MistHaptic.Confirm){selection=sourceSelectAll(selected,visibleIds)}
                    SourceAction(Icons.Rounded.RadioButtonUnchecked,"反选",Modifier.weight(1f),enabled=visibleIds.isNotEmpty(),invertIcon=true,kind=MistHaptic.Confirm){
                        selection=sourceInvertSelection(selected,visibleIds)
                    }
                    SourceAction(Icons.Rounded.DeleteOutline,"删除",Modifier.weight(1f),enabled=mutableSources&&selected.isNotEmpty(),
                        tint=MaterialTheme.colorScheme.error){deleteConfirm=selected}
                    SourceAction(Icons.Rounded.MoreHoriz,"更多",Modifier.weight(1f).onGloballyPositioned{batchAnchor=it.boundsInRoot()},enabled=selected.isNotEmpty()){
                        val ids=selected
                        batchMenu?.show(batchAnchor,"",buildList{
                            if(l.ready)add(GlassMenuAction("校验所选",Icons.Rounded.Refresh){requestValidation(ids)})
                            if(mutableSources&&providers.any{it.id in ids&&it.id in compatibleIds&&!it.active})
                                add(GlassMenuAction("启用所选",Icons.Rounded.CheckCircle){l.setSourceEnabled(ids,true)})
                            if(mutableSources&&providers.any{it.id in ids&&it.active})
                                add(GlassMenuAction("停用所选",Icons.Rounded.PauseCircleOutline){l.setSourceEnabled(ids,false)})
                            if(mutableSources){
                                add(GlassMenuAction("置顶所选",Icons.Rounded.VerticalAlignTop){move(ids,true)})
                                add(GlassMenuAction("置底所选",Icons.Rounded.VerticalAlignBottom){move(ids,false)})
                            }
                            add(GlassMenuAction("导出所选",Icons.Rounded.FileDownload){exportIds=ids;export.launch("雾漫所选图源.json")})
                            add(GlassMenuAction("分享所选",Icons.Rounded.Share){
                                scope.launch{
                                    try{if(shareNativeSourcePack(ctx,l.providers.filter{it.id in ids},l::noteNativeExport502)==0)l.notify("没有可安全分享的原生图源")}
                                    catch(e:CancellationException){throw e}
                                    catch(_:Exception){l.notify("分享失败，请尝试导出文件")}
                                }
                            })
                            if(mutableSources)add(GlassMenuAction("加入分组",Icons.Rounded.FolderOpen){groupAction="add"})
                            if(mutableSources&&providers.any{it.id in ids&&sourceGroups(it).isNotEmpty()})
                                add(GlassMenuAction("移除分组",Icons.Rounded.FolderOpen){groupAction="remove"})
                        },compact=true)
                    }
                }
            }
        }
    }

    if(showImport)CenteredGlassDialog50("链接导入",{showImport=false}){
        Text("支持雾漫原生 JSON。保存后默认启用。"+if(l.smartSourceValidation)"新增图源会自动后台校验。" else "智能校验已关闭，可手动校验。",color=mute,fontSize=12.sp,modifier=Modifier.padding(bottom=7.dp))
        Field(l.sourceText,"粘贴图源链接"){l.sourceText=it}
        Button(onClick={showImport=false;l.prepareSourceImport()},modifier=Modifier.fillMaxWidth(),
            enabled=mutableSources&&l.sourceText.isNotBlank()){Text("导入")}
    }
    if(showAi)NativeSourceAiPanel(l){showAi=false}
    if(showSubscriptions)CenteredGlassDialog50("图源订阅",{showSubscriptions=false}){
        SourceSubscriptionManagement(l)
    }
    manualCheckIds?.let{ids->
        var keyword by remember(ids){mutableStateOf("")}
        val items=providers.filter{it.id in ids}
        // Avoid stacking dialogs over the source details sheet.
        CenteredGlassDialog50("校验 ${items.size} 个图源",{manualCheckIds=null},showClose=false,footer={
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={manualCheckIds=null},modifier=Modifier.weight(1f)){Text("取消")}
                Button(onClick={
                    if(l.testSources(items,keyword)){
                        manualFollowup=true;clearSelection()
                    }
                    manualCheckIds=null
                },modifier=Modifier.weight(1f),enabled=items.isNotEmpty()&&l.ready){Text("开始校验")}
            }
        }){
            Text("可输入漫画名针对性复查，留空使用智能校验。后台校验期间可以继续浏览和阅读。",color=mute,fontSize=12.sp)
            Field(keyword,"漫画名称（选填）"){keyword=it.take(100)}
        }
    }
    if(showProgress)Panel("后台校验",{showProgress=false},footer={
        if(l.testingSources)OutlinedButton(onClick={feedback();l.cancelSourceTests();showProgress=false},
            modifier=Modifier.fillMaxWidth()){Text("停止校验")}
        else Button(onClick={showProgress=false},modifier=Modifier.fillMaxWidth()){Text("完成")}
    }){
        Text("${if(l.testingSources)"正在校验" else "最近校验"} ${l.sourceTestDone}/${l.sourceTestTotal}",
            fontWeight=FontWeight.Medium,fontSize=15.sp)
        LinearProgressIndicator(progress={(l.sourceTestDone.toFloat()/l.sourceTestTotal.coerceAtLeast(1)).coerceIn(0f,1f)},
            modifier=Modifier.fillMaxWidth().padding(vertical=8.dp))
        Text("关闭面板或切换页面不会中断校验，完成后会保存检测结果。",color=mute,fontSize=12.sp)
    }
    groupAction?.let{action->
        val members=providers.filter{it.id in selected}
        GroupSourcePanel(action=="add",if(action=="add")groups else sourceGroupNames(members),{groupAction=null}){group->
            if(mutableSources&&selected.isNotEmpty())l.persistSources(providers.map{p->
                if(p.id !in selected)p else if(action=="add"&&group!=null)sourceAddGroup(p,group) else sourceRemoveGroup(p,group)
            })
            groupAction=null
        }
    }
    editing?.let{p->SourcePresentationPanel(p,{editingId=null},mutableSources){name,groups,remark->
        l.persistSources(providers.map{if(it.id==p.id)sourceWithPresentation(it,name,groups,remark)else it})
        editingId=null
    }}
    deleteConfirm?.let{ids->
        val removing=ids.intersect(allIds)
        CenteredGlassDialog50("删除 ${removing.size} 个图源？",{deleteConfirm=null},showClose=false,footer={
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={deleteConfirm=null},modifier=Modifier.weight(1f)){Text("取消")}
                Button(onClick={
                    haptic(l,MistHaptic.Warning);l.deleteSources(removing);deleteConfirm=null;filter="";searchExpanded=false
                    manualFollowup=false;chooseCategory(null,null)
                },modifier=Modifier.weight(1f),enabled=removing.isNotEmpty()&&mutableSources,
                    colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error)){Text("确认删除")}
            }
        }){
            Text("仅移除图源规则，已缓存或下载的章节及阅读记录将保留。",color=mute,fontSize=13.sp)
        }
    }
    l.previewImportReport?.takeUnless{l.importing||l.sourcesSaving}?.let{report->
        val plan=remember(report,providers){report.mergePlan(providers)}
        Panel("导入预览",l::cancelSourceImport,footer={
            Button(onClick=l::confirmSourceImport,enabled=l.previewSources.isNotEmpty()&&!l.importing&&!l.sourcesSaving,
                modifier=Modifier.fillMaxWidth()){Text("保存")}
            Link("取消"){l.cancelSourceImport()}
        }){
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                Hint("读取 ${report.total} 条 · 可导入 ${report.accepted.size} 条 · 不支持 ${report.rejected.size} 条")
                Text("新增 ${plan.additions.size} 项 · 库内重复 ${plan.existingDuplicates} 项 · 文件内重复 ${plan.fileDuplicates} 项",fontSize=13.sp)
                if(plan.variants.isNotEmpty())Text("同站同名但规则不同 ${plan.variants.size} 项，将独立保留",fontSize=12.sp,color=mute)
                if(plan.suspected.isNotEmpty())Text("疑似同站版本 ${plan.suspected.size} 项（附加字段或说明不同），不自动合并",fontSize=12.sp,color=mute)
                if(report.rejected.isNotEmpty()){
                    var showReasons by remember(report){mutableStateOf(false)}
                    var reasonPage by remember(report){mutableIntStateOf(0)}
                    Text("已过滤 ${report.rejected.size} 项",fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=MaterialTheme.colorScheme.error)
                    val categorized=remember(report){report.rejected.groupingBy{sourceImportReasonCategory(it.reason)}.eachCount()}
                    Text(categorized.entries.joinToString(" · "){"${it.key} ${it.value}"},fontSize=11.sp,color=mute)
                    ListMenuRow(if(showReasons)"收起过滤原因" else "查看过滤原因"){showReasons=!showReasons}
                    if(showReasons)report.rejected.drop(reasonPage*25).take(25).forEach{issue->
                        Text("#${issue.index} ${issue.name.ifBlank{"未知图源"}} · ${issue.format}",fontSize=12.sp,fontWeight=FontWeight.Medium)
                        Text(issue.reason,color=mute,fontSize=12.sp,modifier=Modifier.padding(bottom=3.dp))
                    }
                    if(showReasons&&report.rejected.size>25)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        TextButton(onClick={reasonPage--},enabled=reasonPage>0){Text("上一页")}
                        Text("第 ${reasonPage+1} 页",color=mute,fontSize=11.sp,modifier=Modifier.align(Alignment.CenterVertically))
                        TextButton(onClick={reasonPage++},enabled=(reasonPage+1)*25<report.rejected.size){Text("下一页")}
                    }
                    ListMenuRow("使用 AI 制源"){l.cancelSourceImport();showAi=true}
                }
                Text("兼容性判断只检查格式。"+if(l.smartSourceValidation)"保存后自动后台校验新增图源。" else "保存后可自行校验。",color=mute,fontSize=12.sp)
            }
        }
    }

}

/** A selected category is a neutral check, not a cover-palette tint. */
internal fun sourceCategoryActions49(
    allCount:Int,counts:Map<SourceHealthTone,Int>,groups:List<String>,groupCounts:Map<String,Int>,
    statusFilter:SourceHealthTone?,groupFilter:String?,choose:(SourceHealthTone?,String?)->Unit
):List<GlassMenuAction> = buildList {
    add(GlassMenuAction("全部",Icons.Rounded.Layers,allCount.toString(),statusFilter==null&&groupFilter==null){choose(null,null)})
    listOf(SourceHealthTone.Green,SourceHealthTone.Yellow,SourceHealthTone.Red,SourceHealthTone.Gray).forEach{tone->
        add(GlassMenuAction(toneTitle(tone),Icons.Rounded.FilterList,(counts[tone]?:0).toString(),statusFilter==tone){choose(tone,null)})
    }
    groups.forEach{group->
        add(GlassMenuAction(group,Icons.Rounded.FolderOpen,(groupCounts[group]?:0).toString(),groupFilter==group){choose(null,group)})
    }
}

@Composable
private fun GroupSourcePanel(add:Boolean,groups:List<String>,close:()->Unit,submit:(String?)->Unit){
    var draft by rememberSaveable{mutableStateOf("")}
    Panel(if(add)"加入分组" else "移除分组",close,scrollBody=false){
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=490.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            items(groups,key={"group:$it"}){group->ListMenuRow(group){submit(group)}}
            if(add){item(key="new-group"){
                Field(draft,"新建分组"){draft=it}
                Button(onClick={submit(draft.trim())},enabled=draft.isNotBlank()&&draft.length<=50&&draft.none{it=='\n'||it=='\r'},
                    modifier=Modifier.fillMaxWidth()){Text("新建并加入")}
            }}else if(groups.isNotEmpty())item(key="remove-all"){ListMenuRow("移除全部分组"){submit(null)}}
        }
    }
}

@Composable
private fun SourcePresentationPanel(p:Provider,close:()->Unit,enabled:Boolean,onAdvanced:(()->Unit)?=null,save:(String,List<String>,String)->Unit){
    var name by rememberSaveable(p.id){mutableStateOf(sourceDisplayName(p))}
    var groups by rememberSaveable(p.id){mutableStateOf(sourceGroups(p).joinToString("，"))}
    var remark by rememberSaveable(p.id){mutableStateOf(sourceDisplayRemark(p))}
    CenteredGlassDialog50("编辑图源",close,showClose=false,footer={
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick=close,modifier=Modifier.weight(1f)){Text("取消")}
            Button(onClick={save(name,groups.split('，',',').map(String::trim).filter(String::isNotEmpty),remark)},
                enabled=enabled&&name.isNotBlank(),modifier=Modifier.weight(1f)){Text("保存")}
        }
    }){
        Column(verticalArrangement=Arrangement.spacedBy(7.dp)){
            Field(name,"显示名称"){name=it.take(100)}
            Field(groups,"分组（多个用逗号隔开）"){groups=it.take(1600)}
            OutlinedTextField(remark,{remark=it.take(1000)},modifier=Modifier.fillMaxWidth().testTag("source-edit-remark"),label={Text("备注")},minLines=2,maxLines=5,shape=rounded)
            Text("仅修改显示信息，不改变站点和原始解析规则。",fontSize=12.sp,color=mute)
            onAdvanced?.let{ListMenuRow("编辑原生规则",action=it)}
        }
    }
}

private fun toneTitle(tone:SourceHealthTone):String=when(tone){
    SourceHealthTone.Green->"正常"
    SourceHealthTone.Yellow->"部分可用"
    SourceHealthTone.Red->"不可用"
    SourceHealthTone.Gray->"未校验"
}


@Composable
private fun NativeSourceAiPanel(l:Library,close:()->Unit){
    var input by remember{mutableStateOf("")}
    var description by rememberSaveable{mutableStateOf("")}
    var kindOverride by remember{mutableStateOf<AiSourceKind50?>(null)}
    var advanced by rememberSaveable{mutableStateOf(false)}
    var includeFeedback by rememberSaveable{mutableStateOf(false)}
    var working by remember{mutableStateOf(false)}
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val detected=remember(input){detectAiSourceKind50(input)}
    val kind=kindOverride?:detected
    val matching=remember(input,detected,l.providers,l.sourceInfo){
        if(detected==AiSourceKind50.Website||detected==AiSourceKind50.UnknownLink){
            val host=publicSourceWebsite(Provider(mapOf("bookSourceUrl" to input.trim())))?.let{Uri.parse(it).host}
            host?.let{h->l.providers.singleOrNull{Uri.parse(it.host).host.equals(h,true)}}
                ?.let{p->l.sourceInfo[p.id]}
        }else null
    }
    CenteredGlassDialog50("AI 制源",close,footer={
        Button(onClick={
            if(working)return@Button
            working=true
            val raw=input
            val type=kind
            val profile=if(advanced)AiSourceProfile50.Advanced else AiSourceProfile50.Short
            val note=description
            val diagnostic=if(includeFeedback)aiDiagnosticSummary50(matching) else ""
            scope.launch{
                try{
                    val prompt=withContext(Dispatchers.Default){aiSourcePromptFromInput50(raw,type,profile,note,diagnostic)}
                    val clipboard=ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("雾漫原生制源提示词",prompt))
                    l.notify("制源提示词已复制")
                    close()
                }catch(e:CancellationException){throw e}
                catch(_:Exception){l.notify("无法生成提示词，请检查公开链接或原规则，移除敏感字段并尝试分批")}
                finally{working=false}
            }
        },enabled=!working&&detected!=AiSourceKind50.Invalid&&kind !in setOf(AiSourceKind50.Invalid,AiSourceKind50.UnknownLink),
            modifier=Modifier.fillMaxWidth()){Text(if(working)"正在生成…" else "确定并复制")}
    }){
        Text("粘贴有权访问的网站地址、其他图源链接或原规则。识别类型后本地生成提示词，不自动联网。",color=mute,fontSize=12.sp)
        OutlinedTextField(input,{input=it.take(65_536);kindOverride=null},modifier=Modifier.fillMaxWidth(),
            label={Text("网站地址或图源")},minLines=2,maxLines=4,shape=rounded)
        if(detected==AiSourceKind50.UnknownLink||kindOverride!=null){
            Text("确认链接类型",color=mute,fontSize=12.sp)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                FilterChip(selected=kind==AiSourceKind50.Website,onClick={kindOverride=AiSourceKind50.Website},label={Text("网站")})
                FilterChip(selected=kind==AiSourceKind50.RuleLink,onClick={kindOverride=AiSourceKind50.RuleLink},label={Text("图源链接")})
            }
        }else if(detected==AiSourceKind50.Website||detected==AiSourceKind50.RuleLink){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(if(detected==AiSourceKind50.Website)"已识别为网站" else "已识别为图源链接",fontSize=12.sp,color=mute,
                    modifier=Modifier.weight(1f))
                TextButton(onClick={kindOverride=if(kind==AiSourceKind50.Website)AiSourceKind50.RuleLink else AiSourceKind50.Website}){
                    Text("切换")
                }
            }
        }else if(detected==AiSourceKind50.RulePayload)Text("已识别为原规则，复制前将隔离敏感字段",color=mute,fontSize=12.sp)
        if(input.isNotBlank()&&detected==AiSourceKind50.Invalid)Text("请输入普通公网链接或 JSON 原规则。",color=MaterialTheme.colorScheme.error,fontSize=12.sp)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("完整规则说明",fontSize=13.sp,modifier=Modifier.weight(1f))
            Switch(advanced,{advanced=it})
        }
        if(advanced){
            Field(description,"补充说明（选填）"){description=it.take(500)}
            if(matching!=null)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("附加脱敏诊断阶段",fontSize=13.sp,modifier=Modifier.weight(1f))
                Switch(includeFeedback,{includeFeedback=it})
            }
        }
    }
}

@Composable
private fun SourceAction(icon:androidx.compose.ui.graphics.vector.ImageVector,label:String,modifier:Modifier,
                         enabled:Boolean=true,tint:Color=LocalContentColor.current,invertIcon:Boolean=false,kind:MistHaptic=MistHaptic.Tap,action:()->Unit){
    val feedback=sourceHaptic(kind)
    val ink=if(enabled)tint else mute.copy(.6f)
    Column(modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled=enabled,role=Role.Button,onClick={feedback();action()})
        .padding(vertical=9.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)){
        if(invertIcon)Icon(Icons.Rounded.SwapHoriz,null,tint=ink,modifier=Modifier.size(21.dp))
        else Icon(icon,null,tint=ink,modifier=Modifier.size(21.dp))
        Text(label,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=ink)
    }
}

@Composable
private fun SourceSearchField(value:String,modifier:Modifier=Modifier,onFocus:(Boolean)->Unit={},
    placeholder:String="搜索图源",tag:String="source-search",onSubmit:(()->Unit)?=null,changed:(String)->Unit){
    val focus=LocalFocusManager.current
    val textColor=MaterialTheme.colorScheme.onSurface
    val feedback=sourceHaptic()
    BasicTextField(value,changed,modifier=modifier.height(46.dp).clip(RoundedCornerShape(16.dp))
        .background(card.copy(.85f)).onFocusChanged{onFocus(it.isFocused)}.testTag(tag),singleLine=true,
        textStyle=TextStyle(color=textColor,fontSize=14.sp),cursorBrush=SolidColor(accent),
        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
        keyboardActions=KeyboardActions(onSearch={focus.clearFocus();onSubmit?.invoke()}),
        decorationBox={innerTextField->
            Row(Modifier.fillMaxSize().padding(start=11.dp,end=5.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(7.dp)){
                Icon(Icons.Rounded.Search,null,tint=mute,modifier=Modifier.size(19.dp))
                Box(Modifier.weight(1f),contentAlignment=Alignment.CenterStart){
                    if(value.isEmpty())Text(placeholder,color=mute,fontSize=13.sp,maxLines=1)
                    innerTextField()
                }
                if(value.isNotEmpty())IconButton(onClick={feedback();changed("")},modifier=Modifier.size(35.dp)){
                    Icon(Icons.Rounded.Close,"清除搜索",tint=mute,modifier=Modifier.size(17.dp))
                }
            }
        })
}


private fun sourceStatusLabel(condition:SourceCondition,reason:String?,health:SourceHealth?):String {
    if(condition==SourceCondition.Available)return "校验通过"
    if(condition==SourceCondition.Unchecked)return "未校验"
    if(condition==SourceCondition.NativePending)return reason?.let{auditText(it,65)}?.takeIf{it.isNotBlank()} ?: "原生规则待适配"
    if(condition==SourceCondition.Recheck||condition==SourceCondition.ContentFailure){
        val unsuccessful=setOf("失败","暂不可达","未确认","部分","需要授权","预览")
        val stage=health?.stages?.lastOrNull{it.label!="发现"&&it.outcome in unsuccessful}
            ?:health?.stages?.lastOrNull{it.outcome in unsuccessful}
        if(stage!=null){
            val target=when(stage.label){"目录"->"章节";"发现"->"推荐";else->stage.label}
            return when(stage.outcome){
                "失败"->target+"解析失败"
                "暂不可达"->target+"暂不可达"
                "部分"->target+"部分可用"
                "需要授权"->target+"需要授权"
                "预览"->target+"仅预览"
                else->target+"尚未确认"
            }
        }
    }
    return condition.title
}

@Composable
internal fun SourceListRow(
    p:Provider,reason:String?,health:SourceHealth?,compatible:Boolean,
    selecting:Boolean,checked:Boolean,onTap:()->Unit,onLongPress:()->Unit,interactive:Boolean=true,
    swipeOpen:Boolean=false,onSwipe:(Boolean)->Unit={},canManage:Boolean=false,pinned:Boolean=false,
    onBeginSwipe:()->Unit={},onEdit:()->Unit={},onEnabled:()->Unit={},onMove:()->Unit={},onDelete:()->Unit={}
){
    val condition=sourceCondition(reason,compatible,health)
    val color=conditionColor(condition,health)
    val shape=RoundedCornerShape(17.dp)
    val latestSwipe=rememberUpdatedState(onSwipe)
    val latestBegin=rememberUpdatedState(onBeginSwipe)
    val reduced=ReduceMotion.current
    // Keep the row's height fixed; dragging slides the foreground over actions
    // rather than expanding another row underneath. Horizontal pointer handling
    // leaves vertical scrolling and long press independent.
    BoxWithConstraints(Modifier.fillMaxWidth().clip(shape).background(card.copy(.78f)).testTag("source-row:${p.id}")){
        val revealWidth=(maxWidth*.84f).coerceAtMost(264.dp)
        val revealPx=with(LocalDensity.current){revealWidth.toPx()}
        var dragging by remember(p.id){mutableStateOf(false)}
        var dragOffset by remember(p.id){mutableFloatStateOf(0f)}
        val target=if(selecting)0f else if(dragging)dragOffset else if(swipeOpen)-revealPx else 0f
        val translated by animateFloatAsState(target,
            if(reduced||dragging||selecting)snap() else spring(.88f,560f),label="图源左滑")
        val latestOffset=rememberUpdatedState(translated)
        val wasOpen=rememberUpdatedState(swipeOpen)
        val closeThreshold=with(LocalDensity.current){48.dp.toPx()}
        val gesture=if(interactive&&!selecting)Modifier.pointerInput(p.id,revealPx){
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false)
                val velocity=VelocityTracker()
                velocity.addPosition(down.uptimeMillis,down.position)
                var delta=Offset.Zero
                var locked=false
                val beganOpen=wasOpen.value
                try {
                    while(true){
                        val event=awaitPointerEvent(PointerEventPass.Main)
                        val change=event.changes.firstOrNull{it.id==down.id}?:break
                        if(event.changes.count{it.pressed}>1 || change.isConsumed)break
                        if(!change.pressed){
                            if(locked){
                                val fastClose=beganOpen && delta.x>8.dp.toPx() && velocity.calculateVelocity().x>450.dp.toPx()
                                val open=!fastClose && sourceSwipeSettlesOpen(beganOpen,delta.x,dragOffset,revealPx,closeThreshold)
                                if(open!=beganOpen)latestSwipe.value(open)
                            }
                            break
                        }
                        val movement=change.position-change.previousPosition
                        delta+=movement
                        velocity.addPosition(change.uptimeMillis,change.position)
                        if(!locked){
                            when(sourceSwipeIntent49(delta.x,delta.y,viewConfiguration.touchSlop,beganOpen)){
                                SourceSwipeIntent49.Vertical -> break
                                SourceSwipeIntent49.Pending -> {
                                    // Parent LazyColumn can consume vertical movement in the final pass.
                                    val final=awaitPointerEvent(PointerEventPass.Final)
                                    if(final.changes.any{it.isConsumed})break
                                    continue
                                }
                                SourceSwipeIntent49.Horizontal -> {
                                    locked=true;dragging=true
                                    dragOffset=(latestOffset.value+delta.x).coerceIn(-revealPx,0f)
                                    latestBegin.value()
                                }
                            }
                        }else dragOffset=(dragOffset+movement.x).coerceIn(-revealPx,0f)
                        change.consume()
                    }
                }finally{dragging=false}
            }
        }else Modifier
        Box(Modifier.fillMaxWidth().then(gesture)) {
        if(!selecting&&(swipeOpen||dragging||translated<-.5f)){
            Row(Modifier.align(Alignment.CenterEnd).width(revealWidth)
                // During a drag the buttons should not be separate focusable
                // accessibility targets until the reveal settles.
                .then(if(swipeOpen)Modifier else Modifier.clearAndSetSemantics{})
                .padding(horizontal=3.dp),verticalAlignment=Alignment.CenterVertically){
                SourceAction(Icons.Rounded.Edit,"编辑",Modifier.weight(1f),enabled=canManage&&swipeOpen,action=onEdit)
                SourceAction(if(p.active)Icons.Rounded.PauseCircleOutline else Icons.Rounded.CheckCircleOutline,
                    if(p.active)"停用" else "启用",Modifier.weight(1f),enabled=canManage&&swipeOpen&&(p.active||compatible),action=onEnabled)
                SourceAction(if(pinned)Icons.Rounded.PushPin else Icons.Rounded.VerticalAlignTop,
                    if(pinned)"取消置顶" else "置顶",Modifier.weight(1f),enabled=canManage&&swipeOpen,action=onMove)
                SourceAction(Icons.Rounded.DeleteOutline,"删除",Modifier.weight(1f),enabled=canManage&&swipeOpen,
                    tint=MaterialTheme.colorScheme.error,action=onDelete)
            }
        }
        Row(Modifier.fillMaxWidth().offset{IntOffset(translated.roundToInt(),0)}
            .clip(shape)
            .background(if(checked)accent.copy(.13f)else card)
            .combinedClickable(enabled=interactive,role=Role.Button,
                onClickLabel=if(selecting)"切换选择" else "浏览图源",
                onLongClickLabel="选择图源",onClick=onTap,onLongClick=onLongPress)
            .semantics{
                if(selecting)selected=checked
                stateDescription=condition.title+(if(p.active)"，已启用" else "，已停用")+(if(pinned)"，已置顶" else "")
            }
            .heightIn(min=62.dp).padding(horizontal=12.dp,vertical=8.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(sourceDisplayName(p),fontSize=15.sp,fontWeight=FontWeight.Medium,
                    color=if(p.active)MaterialTheme.colorScheme.onSurface else mute,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(sourceStatusLabel(condition,reason,health),fontSize=11.sp,color=mute,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            if(pinned)Icon(Icons.Rounded.PushPin,"已置顶",tint=mute,modifier=Modifier.size(16.dp))
            Box(Modifier.size(width=28.dp,height=24.dp),contentAlignment=Alignment.Center){
                Box(Modifier.size(9.dp).clip(RoundedCornerShape(50)).background(color)
                    .semantics{contentDescription=condition.title})
            }
            if(!p.active)Icon(Icons.Rounded.PauseCircleOutline,"已停用",tint=mute,modifier=Modifier.size(18.dp))
            if(selecting)Icon(if(checked)Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                if(checked)"已选" else "未选",tint=if(checked)accent else mute,modifier=Modifier.size(22.dp))
        }
    }
    }
}

@Composable
private fun ListMenuRow(label:String,destructive:Boolean=false,enabled:Boolean=true,action:()->Unit){
    val feedback=sourceHaptic()
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled=enabled,role=Role.Button,onClick={feedback();action()})
        .heightIn(min=42.dp).padding(horizontal=6.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
        Text(label,fontSize=14.sp,color=if(!enabled)mute.copy(.55f) else if(destructive)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier=Modifier.weight(1f))
        Icon(Icons.Rounded.ChevronRight,null,tint=mute,modifier=Modifier.size(18.dp))
    }
}

private fun sourceCountLabel(providers:List<Provider>):String {
    return "${providers.size} 个图源"
}


@Composable
private fun SourceCapabilities(p:Provider) {
    val supported=remember(p.rules){
        listOf("搜索" to p.searchUsable,"推荐" to p.discoveryUsable,"目录" to p.catalogUsable,"画页" to p.readUsable)
            .filter{it.second}.joinToString(" · "){it.first}
    }
    Text("图源 · ${p["sourceImportFormat"].ifBlank{"原生 JSON"}}",fontSize=12.sp,color=mute)
    Text("支持：${supported.ifBlank{"无"}}",color=mute,fontSize=12.sp)
    if(!p.readUsable)Hint("不支持原生画页阅读；仅提供资料。")
}

@Composable
fun SourceBrowseScreen(l:Library){
    val p=l.providers.firstOrNull{it.id==l.sourceBrowseId}
    if(p==null){
        Column(Modifier.fillMaxSize().padding(16.dp)){
            Tool(Icons.Rounded.ArrowBack,"返回"){l.back()}
            Hint("图源已删除")
        }
        return
    }
    CompositionLocalProvider(LocalSourceHaptics provides l.touch){SourceBrowse(l,p)}
}

@Composable
private fun SourceBrowse(l:Library,p:Provider){
    val feeds by produceState<List<DiscoveryFeedRule>>(emptyList(),p.rules,p.active){
        value=withContext(Dispatchers.Default){runCatching{discoveryFeeds(p)}.getOrDefault(emptyList())}
    }
    val website=remember(p.rules){publicSourceWebsite(p)}
    var chosenId by rememberSaveable(p.id){mutableStateOf<String?>(null)}
    var search by rememberSaveable(p.id){mutableStateOf("")}
    var submitted by rememberSaveable(p.id){mutableStateOf("")}
    var searchExpanded by rememberSaveable(p.id){mutableStateOf(submitted.isNotBlank())}
    var searchFocused by remember{mutableStateOf(false)}
    var showDiagnostics by remember{mutableStateOf(false)}
    var editing by remember{mutableStateOf(false)}
    var editRules by remember{mutableStateOf(false)}
    var retry by remember(p.id){mutableIntStateOf(0)}
    val chosen=feeds.firstOrNull{it.id==chosenId}?:feeds.firstOrNull()
    val activeFeed=chosen?.id.takeIf{submitted.isBlank()}
    var page by remember(p.id,p.rules,p.active,submitted,activeFeed){mutableIntStateOf(1)}
    var canMore by remember(p.id,p.rules,p.active,submitted,activeFeed){mutableStateOf(false)}
    var pagination by remember(p.id,p.rules,p.active,submitted,activeFeed){mutableStateOf(SourceBrowsePages501())}
    val books=pagination.books
    var busy by remember(p.id,p.rules,p.active,submitted,activeFeed){mutableStateOf(false)}
    var error by remember(p.id,p.rules,p.active,submitted,activeFeed){mutableStateOf("")}
    val gridState=rememberLazyGridState()
    val feedback=sourceHaptic()
    val checked=l.sourceInfo[p.id]
    val canEnable=l.sourceReasons.containsKey(p.id)&&l.sourceReasons[p.id]==null
    val condition=sourceCondition(l.sourceReasons[p.id],canEnable,checked)
    val scope=rememberCoroutineScope()
    val ctx=LocalContext.current
    val focus=LocalFocusManager.current
    val exportAudit=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        uri?.let{l.exportSourceAudit(it)}
    }
    val searchOpen by rememberUpdatedState(searchExpanded)
    val editingSearch by rememberUpdatedState(searchFocused||search.isNotBlank()||submitted.isNotBlank())
    val revealThreshold=with(LocalDensity.current){44.dp.toPx()}
    val reveal=remember(gridState,revealThreshold){
        object:NestedScrollConnection{
            var amount=0f
            override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset{
                if(source!=NestedScrollSource.UserInput||abs(available.x)>abs(available.y)){amount=0f;return Offset.Zero}
                amount=when{
                    !searchOpen&&!gridState.canScrollBackward&&available.y>0f->amount.coerceAtLeast(0f)+available.y
                    searchOpen&&!editingSearch&&available.y<0f->amount.coerceAtMost(0f)+available.y
                    else->0f
                }
                if(amount>=revealThreshold){searchExpanded=true;amount=0f}
                if(amount<=-revealThreshold){searchExpanded=false;amount=0f}
                return Offset.Zero
            }
            override suspend fun onPreFling(available:Velocity):Velocity{amount=0f;return Velocity.Zero}
        }
    }
    fun submit(){
        if(search.isNotBlank()){feedback();focus.clearFocus();page=1;submitted=search.trim();retry++}
    }
    fun closeSearch(){
        focus.clearFocus();search="";submitted="";searchExpanded=false;page=1;retry++
    }
    BackHandler(enabled=searchExpanded&&!showDiagnostics&&!editing&&!editRules){closeSearch()}
    LaunchedEffect(activeFeed,submitted,retry,page,p.rules,p.active){
        val query=submitted.takeIf(String::isNotBlank)
        val requestedPage=page
        if(requestedPage==1){pagination=SourceBrowsePages501();canMore=false;gridState.scrollToItem(0)}
        error="";busy=false
        val feed=chosen
        if(!p.active||(!p.searchUsable&&query!=null)||(!p.discoveryUsable&&query==null)||query==null&&feed==null)return@LaunchedEffect
        busy=true
        try{
            val result=sourceToolNetwork{
                if(query!=null)SourceRouter.searchPage(p,query,requestedPage)
                else requireNotNull(feed).let{selectedFeed->
                    SearchPageResult(SourceRouter.discover(p,selectedFeed,page=requestedPage),discoveryCanRequestPage(p,selectedFeed,requestedPage+1))
                }
            }
            val fresh=withContext(Dispatchers.Default){result.books.mapNotNull(::normalizedComicBook).filter{it.sid==p.id}}
            if(query==null&&feed!=null)l.noteBrowseRecommendation50(p,feed,fresh)
            pagination=pagination.accept(requestedPage,fresh,result.hasNext,
                engineLimitReached=result.limitReached||(query==null&&requestedPage>=10))
            canMore=pagination.stop==SourceBrowseStop501.More
            if(pagination.books.isEmpty())error=if(query==null)"此栏目暂时没有漫画" else "未找到匹配漫画"
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=sourceDiagnostic(e.message);canMore=false}
        finally{busy=false}
    }
    // One overlapping page with a next signal is allowed, even when the
    // displayed count does not change. Two repeats, empty pages, limits and
    // errors stop; explicit retry retains the failed page.
    val draftChanged502=search.trim()!=submitted
    LaunchedEffect(gridState,page,books.size,canMore,busy,editRules,draftChanged502){
        if(!draftChanged502&&!editRules&&canMore&&!busy&&books.isNotEmpty())snapshotFlow{
            val layout=gridState.layoutInfo
            layout.totalItemsCount>=books.size&&
                (layout.visibleItemsInfo.lastOrNull()?.index?:-1)>=books.lastIndex-2
        }.collect{atEnd->if(atEnd&&!busy&&canMore){canMore=false;page++}}
    }
    // Advanced multi-field rules and debugging use the full management
    // viewport instead of enlarging the compact presentation dialog.
    if(editRules){
        SourceDetail(l,p,{editRules=false})
        return
    }
    Column(Modifier.fillMaxSize().testTag("source-browse-page")){
        Row(Modifier.fillMaxWidth().padding(start=9.dp,end=12.dp,top=6.dp,bottom=4.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
            Tool(Icons.Rounded.ArrowBack,"返回"){l.back()}
            Text(sourceDisplayName(p),fontWeight=FontWeight.Bold,fontSize=22.sp,
                modifier=Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
            Bubble(Icons.Rounded.Info,"图源诊断"){showDiagnostics=true}
            HeaderMenu49(Icons.Rounded.MoreHoriz,"更多"){
                buildList{
                    if(p.discoveryUsable&&p.readUsable){
                        val included=l.recommendationIncluded50(p)
                        add(GlassMenuAction(if(included)"移出推荐" else "加入推荐",
                            if(included)Icons.Rounded.RemoveCircleOutline else Icons.Rounded.AddCircleOutline){l.updateRecommendationInclusion50(p,!included)})
                        add(GlassMenuAction("设为首页",Icons.Rounded.Home){l.setHomeRecommendation50(p)})
                    }
                    if(p.active)add(GlassMenuAction("刷新栏目",Icons.Rounded.Refresh){page=1;retry++})
                    add(GlassMenuAction("编辑图源",Icons.Rounded.Edit){editing=true})
                    add(GlassMenuAction("分享图源",Icons.Rounded.Share){
                        scope.launch{
                            try{if(shareNativeSourcePack(ctx,listOf(p),l::noteNativeExport502)==0)l.notify("没有可安全分享的原生图源")}
                            catch(e:CancellationException){throw e}
                            catch(_:Exception){l.notify("分享失败，请尝试导出文件")}
                        }
                    })
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=17.dp,vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(7.dp),
            verticalAlignment=Alignment.CenterVertically){
            if(website!=null)Text(Uri.parse(website).host.orEmpty(),color=mute,fontSize=11.sp,
                maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f,fill=false))
            Text(sourceStatusLabel(condition,l.sourceReasons[p.id],checked),color=conditionColor(condition,checked),fontSize=11.sp,
                maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(l.recommendationLabel50(p),color=mute,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if(!p.active){
            Hint("图源已停用")
            Button(onClick={l.setSourceEnabled(setOf(p.id),true)},enabled=canEnable&&!l.importing&&!l.sourcesSaving,
                modifier=Modifier.fillMaxWidth().padding(16.dp)){Text("启用图源")}
        }else{
            if(p.searchUsable&&searchExpanded){
                Row(Modifier.fillMaxWidth().padding(horizontal=15.dp,vertical=5.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    SourceSearchField(search,Modifier.weight(1f),onFocus={searchFocused=it},
                        placeholder="搜索此图源",tag="source-browse-search",onSubmit={submit()}){search=it.take(120)}
                    Tool(Icons.Rounded.Search,"搜索此图源",feedback=false){submit()}
                    Tool(Icons.Rounded.Close,"收起搜索"){closeSearch()}
                }
            }
            if(draftChanged502&&searchExpanded)Text(
                if(submitted.isBlank())"当前显示栏目内容；点击搜索提交关键词" else "当前结果：$submitted · 点击搜索更新",
                color=mute,fontSize=12.sp,modifier=Modifier.padding(horizontal=17.dp,vertical=4.dp))
            if(submitted.isEmpty()&&feeds.isNotEmpty()&&p.discoveryUsable){
                Box(Modifier.padding(horizontal=13.dp,vertical=3.dp)){
                    Filters(feeds.map{it.title},feeds.indexOfFirst{it.id==chosen?.id}){index->chosenId=feeds[index].id;page=1}
                }
            }
            if(submitted.isEmpty()&&feeds.isEmpty()){
                Row(Modifier.fillMaxWidth().padding(horizontal=17.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(if(p.searchUsable)"此图源没有推荐栏目" else "此图源暂不支持搜索或推荐",
                        color=mute,fontSize=12.sp,modifier=Modifier.weight(1f))
                    if(p.searchUsable&&!searchExpanded)TextButton(onClick={searchExpanded=true}){Text("搜索")}
                }
            }
            LazyVerticalGrid(
                columns=GridCells.Fixed(3),state=gridState,
                modifier=Modifier.fillMaxWidth().weight(1f).testTag("source-browse-grid").nestedScroll(reveal)
                    .semantics{
                        if(p.searchUsable)customActions=listOf(CustomAccessibilityAction(
                            if(searchExpanded)"收起图源内搜索" else "展开图源内搜索"){
                            if(searchExpanded)closeSearch() else searchExpanded=true;true
                        })
                    },
                contentPadding=PaddingValues(start=14.dp,end=14.dp,top=6.dp,bottom=18.dp),
                horizontalArrangement=Arrangement.spacedBy(9.dp),verticalArrangement=Arrangement.spacedBy(13.dp)
            ){
                items(books,key={"${it.sid}|${it.url}"}){book->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).clickable{feedback();l.open(book)},
                        verticalArrangement=Arrangement.spacedBy(5.dp)){
                        Cover(l,book,Modifier.fillMaxWidth().aspectRatio(.72f).clip(RoundedCornerShape(11.dp)))
                        Text(book.title,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium)
                    }
                }
                if(busy)item(span={GridItemSpan(3)}){LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=8.dp))}
                if(error.isNotBlank())item(span={GridItemSpan(3)}){
                    Column(horizontalAlignment=Alignment.CenterHorizontally){
                        Text(error,color=mute,fontSize=13.sp)
                        TextButton(enabled=!draftChanged502,onClick={retry++}){Text("重试")}
                    }
                }
                if(pagination.stop!=SourceBrowseStop501.More&&!busy&&error.isBlank()&&books.isNotEmpty())item(span={GridItemSpan(3)}){
                    Text(pagination.stop.label,color=mute,fontSize=12.sp,modifier=Modifier.fillMaxWidth().padding(vertical=8.dp),
                        textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
    }
    if(showDiagnostics)CenteredGlassDialog50("图源诊断",{showDiagnostics=false}){
        ListMenuRow("导出诊断"){showDiagnostics=false;exportAudit.launch("雾漫画源诊断.json")}
        ListMenuRow("刷新诊断",enabled=l.ready&&p.active){showDiagnostics=false;l.testSources(listOf(p))}
    }
    if(editing)SourcePresentationPanel(p,{editing=false},!l.importing&&!l.sourcesSaving,
        onAdvanced={editing=false;editRules=true}){name,groups,remark->
        l.persistSources(l.providers.map{if(it.id==p.id)sourceWithPresentation(it,name,groups,remark)else it})
        editing=false
    }
}

@Composable
private fun SourceDetail(l:Library,p:Provider,close:()->Unit){
    var edit by remember(p.id){mutableStateOf(true)}
    var debug by remember(p.id){mutableStateOf(false)}
    var ruleKey by remember(p.id){mutableIntStateOf(0)}
    val keys=listOf("ruleSearchUrl","ruleSearchList","ruleSearchName","ruleSearchNoteUrl","ruleSearchCoverUrl",
        "ruleChapterUrl","ruleChapterList","ruleChapterName","ruleContentUrl","ruleBookContent",
        "ruleRecommendUrl","ruleRecommendList","ruleRecommendName","ruleRecommendNoteUrl","ruleRecommendCoverUrl")
    var drafts by remember(p.id){mutableStateOf(keys.associateWith{p[it]})}
    val draftProvider=remember(p,drafts){editedSourceRules(p,drafts)}
    BackHandler{close()}
    Column(Modifier.fillMaxSize().imePadding().testTag("source-rule-editor")){
        Row(Modifier.fillMaxWidth().padding(start=9.dp,end=12.dp,top=6.dp,bottom=4.dp),
            verticalAlignment=Alignment.CenterVertically){
            Tool(Icons.Rounded.ArrowBack,"关闭"){close()}
            Text("编辑原生规则",fontSize=22.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal=18.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text(sourceDisplayName(p),fontSize=16.sp,fontWeight=FontWeight.SemiBold)
            SourceCapabilities(p)
            ListMenuRow(if(edit)"收起规则编辑" else "编辑规则"){edit=!edit}
            if(edit){
                Filters(listOf("搜索地址","搜索列表","标题","链接","封面","目录地址","章节","章节名","章节链接","图片",
                    "推荐地址","推荐列表","推荐标题","推荐链接","推荐封面"),ruleKey){ruleKey=it}
                val key=keys[ruleKey]
                OutlinedTextField(drafts[key].orEmpty(),{drafts=drafts+(key to it)},modifier=Modifier.fillMaxWidth(),
                    label={Text(key)},minLines=3,maxLines=6,shape=rounded)
                Text("已修改 ${keys.count{drafts[it].orEmpty()!=p[it]}} 项；清空字段会同时移除旧别名。",fontSize=12.sp,color=mute)
                Button(onClick={
                    if(draftProvider==p){edit=false;close()}
                    else if(l.providers.any{it.id!=p.id&&it.remoteIdentity==draftProvider.remoteIdentity})l.notify("已存在相同图源")
                    else{l.persistSources(l.providers.map{if(it.id==p.id)draftProvider else it});edit=false;close()}
                },enabled=!l.importing&&!l.sourcesSaving,modifier=Modifier.fillMaxWidth()){Text("保存规则")}
            }
            ListMenuRow(if(debug)"收起制源调试器" else "制源调试器"){debug=!debug}
            if(debug)SourceDebugger(draftProvider)
        }
    }
}

@Composable
private fun SourceDebugger(provider:Provider){
    val scope=rememberCoroutineScope()
    var keyword by remember(provider.id){mutableStateOf("")}
    var job by remember{mutableStateOf<Job?>(null)}
    var stages by remember{mutableStateOf<List<SourceDebugStage>>(emptyList())}
    var running by remember{mutableStateOf(false)}
    LaunchedEffect(provider.rules){job?.cancel();job=null;stages=emptyList();running=false}
    Field(keyword,"测试作品名（留空默认漫画）"){keyword=it}
    Text("仅手动检测当前编辑的原生规则。不执行外部脚本，不绕过登录或付费。",fontSize=11.sp,color=mute)
    if(running){
        LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        TextButton(onClick={job?.cancel();running=false}){Text("停止调试")}
    }else Button(onClick={
        stages=emptyList();running=true
        job=scope.launch{
            try{debugSource(provider,keyword){stage->stages=stages.filterNot{it.label==stage.label}+stage}}
            finally{running=false}
        }
    },modifier=Modifier.fillMaxWidth()){Text("开始分步调试")}
    sourceDebugStageFields.forEach{(label,fields)->
        val result=stages.firstOrNull{it.label==label}
        val ink=when(result?.outcome){
            DebugOutcome.Pass -> accent
            DebugOutcome.Fail -> MaterialTheme.colorScheme.error
            DebugOutcome.Warning -> MaterialTheme.colorScheme.tertiary
            else -> mute
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(card).padding(9.dp),
            verticalArrangement=Arrangement.spacedBy(3.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(label,fontSize=13.sp,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
                Text(result?.outcome?.label ?: "未执行",fontSize=12.sp,color=ink)
            }
            Text(fields,fontSize=10.sp,color=mute)
            if(result!=null)Text(result.detail,fontSize=12.sp,color=ink)
        }
    }
}

/** No launchers, modals or network in a predictive-back underlay. */
@Composable
private fun SourcesPreview(l:Library){
    Column(Modifier.fillMaxSize().padding(horizontal=15.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        Text("图源",fontSize=26.sp,fontWeight=FontWeight.Bold)
        Text(sourceCountLabel(l.providers),color=mute,fontSize=12.sp)
        if(l.providers.isNotEmpty())LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(bottom=108.dp),
            verticalArrangement=Arrangement.spacedBy(5.dp)){
            items(l.providers,key={it.id}){p->
                SourceListRow(p,l.sourceReasons[p.id],l.sourceInfo[p.id],l.sourceReasons.containsKey(p.id)&&l.sourceReasons[p.id]==null,
                    false,false,{},{},interactive=false)
            }
        }else Text("还没有图源",color=mute)
    }
}
