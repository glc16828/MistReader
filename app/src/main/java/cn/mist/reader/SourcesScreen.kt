@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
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
    var detailId by remember{mutableStateOf<String?>(null)}
    var detailRules by remember{mutableStateOf(false)}
    var editingId by remember{mutableStateOf<String?>(null)}
    var deleteConfirm by remember{mutableStateOf<Set<String>?>(null)}
    var showImport by remember{mutableStateOf(false)}
    var showSubscriptions by remember{mutableStateOf(false)}
    var showBatch by remember{mutableStateOf(false)}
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
    val detail=providers.firstOrNull{it.id==detailId}
    val editing=providers.firstOrNull{it.id==editingId}
    val anyModal=detail!=null||editing!=null||deleteConfirm!=null||showImport||showSubscriptions||
        showBatch||showProgress||manualCheckIds!=null||showAi||groupAction!=null||l.previewImportReport!=null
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
                            else->{feedback();manualFollowup=false;detailId=p.id;detailRules=false}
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
                    SourceAction(Icons.Rounded.MoreHoriz,"更多",Modifier.weight(1f),enabled=selected.isNotEmpty()){showBatch=true}
                }
            }
        }
    }

    if(showImport)Panel("链接导入",{showImport=false}){
        Text("支持雾漫原生 JSON。保存后默认启用。"+if(l.smartSourceValidation)"新增图源会自动后台校验。" else "智能校验已关闭，可手动校验。",color=mute,fontSize=12.sp,modifier=Modifier.padding(bottom=7.dp))
        Field(l.sourceText,"粘贴图源链接"){l.sourceText=it}
        Button(onClick={showImport=false;l.prepareSourceImport()},modifier=Modifier.fillMaxWidth(),
            enabled=mutableSources&&l.sourceText.isNotBlank()){Text("导入")}
    }
    if(showAi)NativeSourceAiPanel(l){showAi=false}
    if(showSubscriptions)Panel("图源订阅",{showSubscriptions=false}){
        SourceSubscriptionManagement(l)
    }
    if(showBatch)Panel("所选图源 · ${selected.size}",{showBatch=false}){
        Column(verticalArrangement=Arrangement.spacedBy(3.dp)){
            ListMenuRow("校验所选",enabled=l.ready&&selected.isNotEmpty()){
                showBatch=false;requestValidation(selected)
            }
            ListMenuRow("启用所选",enabled=mutableSources&&providers.any{it.id in selected&&it.id in compatibleIds&&!it.active}){
                showBatch=false;l.setSourceEnabled(selected,true)
            }
            ListMenuRow("停用所选",enabled=mutableSources&&providers.any{it.id in selected&&it.active}){
                showBatch=false;l.setSourceEnabled(selected,false)
            }
            ListMenuRow("置顶所选",enabled=mutableSources){showBatch=false;move(selected,true)}
            ListMenuRow("置底所选",enabled=mutableSources){showBatch=false;move(selected,false)}
            ListMenuRow("导出所选"){exportIds=selected;showBatch=false;export.launch("雾漫所选图源.json")}
            ListMenuRow("分享所选"){
                showBatch=false
                val items=providers.filter{it.id in selected}
                scope.launch{
                    try{if(shareNativeSourcePack(ctx,items)==0)l.notify("没有可安全分享的原生图源")}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){l.notify("分享失败，请尝试导出文件")}
                }
            }
            ListMenuRow("加入分组",enabled=mutableSources){showBatch=false;groupAction="add"}
            ListMenuRow("移除分组",enabled=mutableSources&&providers.any{it.id in selected&&sourceGroups(it).isNotEmpty()}){
                showBatch=false;groupAction="remove"
            }
        }
    }
    manualCheckIds?.let{ids->
        var keyword by remember(ids){mutableStateOf("")}
        val items=providers.filter{it.id in ids}
        // Avoid stacking dialogs over the source details sheet.
        Panel("校验 ${items.size} 个图源",{manualCheckIds=null},footer={
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={manualCheckIds=null},modifier=Modifier.weight(1f)){Text("取消")}
                Button(onClick={
                    if(l.testSources(items,keyword)){
                        manualFollowup=true;clearSelection();detailId=null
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
        Panel("删除 ${removing.size} 个图源？",{deleteConfirm=null},footer={
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={deleteConfirm=null},modifier=Modifier.weight(1f)){Text("取消")}
                Button(onClick={
                    haptic(l,MistHaptic.Warning);l.deleteSources(removing);deleteConfirm=null;detailId=null;filter="";searchExpanded=false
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
    detail?.takeIf{manualCheckIds==null}?.let{p->
        if(detailRules)SourceDetail(l,p,{detailRules=false},onTest={requestValidation(setOf(p.id))},onDelete={detailId=null;deleteConfirm=setOf(p.id)})
        else SourceBrowse(l,p,{detailId=null},{detailRules=true},{detailId=null;l.open(it)})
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
private fun SourcePresentationPanel(p:Provider,close:()->Unit,enabled:Boolean,save:(String,List<String>,String)->Unit){
    var name by rememberSaveable(p.id){mutableStateOf(sourceDisplayName(p))}
    var groups by rememberSaveable(p.id){mutableStateOf(sourceGroups(p).joinToString("，"))}
    var remark by rememberSaveable(p.id){mutableStateOf(sourceDisplayRemark(p))}
    Panel("编辑图源",close,footer={
        Button(onClick={save(name,groups.split('，',',').map(String::trim).filter(String::isNotEmpty),remark)},
            enabled=enabled&&name.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("保存")}
    }){
        Column(verticalArrangement=Arrangement.spacedBy(7.dp)){
            Field(name,"显示名称"){name=it.take(100)}
            Field(groups,"分组（多个用逗号隔开）"){groups=it.take(1600)}
            OutlinedTextField(remark,{remark=it.take(1000)},modifier=Modifier.fillMaxWidth(),label={Text("备注")},minLines=2,maxLines=5,shape=rounded)
            Text("仅修改显示信息，不改变站点和原始解析规则。",fontSize=12.sp,color=mute)
        }
    }
}

@Composable
fun SourceRecordsPanel(l:Library,close:()->Unit){
    CompositionLocalProvider(LocalSourceHaptics provides l.touch) {
        SourceRecordsBody(l,close)
    }
}
@Composable
private fun SourceRecordsBody(l:Library,close:()->Unit){
    val providers=l.providers
    val health=l.sourceInfo
    val feedback=sourceHaptic()
    var recordTab by rememberSaveable{mutableIntStateOf(1)}
    val exportAudit=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        uri?.let{l.exportSourceAudit(it)}
    }
    Panel("图源与诊断",close,scrollBody=false,footer={
        TextButton(onClick={exportAudit.launch("雾漫画源诊断.json")},modifier=Modifier.fillMaxWidth()){Text("导出诊断报告")}
    }){
        Column(Modifier.heightIn(max=560.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Filters(listOf("导入记录","校验记录"),recordTab){recordTab=it}
            LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false),verticalArrangement=Arrangement.spacedBy(6.dp)){
                if(recordTab==0){
                    if(l.sourceImportAudit.isEmpty())item {
                        val legacy=l.lastImportDiagnostics
                        if(legacy==null)Hint("暂无导入记录")
                        else {
                            Hint("旧版最近导入 · "+legacy.summary)
                            Text("已过滤 ${legacy.rejectedCount} 项",color=mute,fontSize=12.sp)
                            legacy.issues.take(25).forEach{issue->Text("${issue.name} · ${issue.reason}",color=mute,fontSize=12.sp)}
                        }
                    }
                    items(l.sourceImportAudit,key={it.time}){record->ImportAuditCard(record)}
                }else {
                    if(health.isEmpty()&&l.sourceHealthArchive.isEmpty())item{Hint("暂无校验记录")}
                    items(providers.filter{it.id in health},key={it.id}){p->
                        var expanded by remember(p.id){mutableStateOf(false)}
                        val h=health[p.id] ?: return@items
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(card).padding(10.dp)){
                            Row(Modifier.fillMaxWidth().clickable{expanded=!expanded},verticalAlignment=Alignment.CenterVertically){
                                Column(Modifier.weight(1f)){
                                    Text(sourceDisplayName(p),fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                                    Text("${sourceCondition(l.sourceReasons[p.id],l.sourceReasons[p.id]==null,h).title} · ${h.detail}",fontSize=12.sp,color=mute,maxLines=2,overflow=TextOverflow.Ellipsis)
                                }
                                Icon(if(expanded)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,"查看详情",tint=mute)
                            }
                            if(expanded)HealthAuditDetails(h)
                        }
                    }
                    if(l.sourceHealthArchive.isNotEmpty())item{
                        Text("已删除或旧版规则的最近记录",fontWeight=FontWeight.SemiBold,fontSize=13.sp,color=mute)
                    }
                    itemsIndexed(l.sourceHealthArchive,key={i,r->"archived-$i-${r.archivedAt}"}){_,r->
                        var expanded by remember(r){mutableStateOf(false)}
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(card).padding(10.dp)){
                            Row(Modifier.fillMaxWidth().clickable{feedback();expanded=!expanded},verticalAlignment=Alignment.CenterVertically){
                                Column(Modifier.weight(1f)){
                                    Text(r.name,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                                    Text("${r.reason} · ${r.health.status} · ${sourceRecordTime(r.archivedAt)}",color=mute,fontSize=12.sp)
                                }
                                Icon(if(expanded)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,"历史详情",tint=mute)
                            }
                            if(expanded){Text(r.health.detail,color=mute,fontSize=12.sp);HealthAuditDetails(r.health)}
                        }
                    }
                }
            }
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
    var site by rememberSaveable{mutableStateOf("")}
    var description by rememberSaveable{mutableStateOf("")}
    // Do not put a potentially large pasted rule in the saved-instance-state Bundle.
    var originalRules by remember{mutableStateOf("")}
    val ctx=LocalContext.current
    Panel("AI 制源",close,footer={
        Button(onClick={
            runCatching{
                val prompt=nativeSourceAiPrompt(site.trim(),description,originalRules)
                val clipboard=ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("雾漫原生制源提示词",prompt))
            }.onSuccess{l.notify("制源提示词已复制")}.onFailure{l.notify("请检查网站地址与规则，移除账号、凭据等敏感字段后再试")}
        },enabled=site.isNotBlank()||originalRules.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("复制 AI 制源提示词")}
    }){
        Column(verticalArrangement=Arrangement.spacedBy(7.dp)){
            Text("填写有权访问和制作图源的网站，或粘贴不含账号、凭据的原规则。只生成本地提示词，由你自行复制给 AI；不自动联网。生成的原生 JSON 需重新导入校验。",color=mute,fontSize=12.sp)
            Field(site,"网站地址（选填）"){site=it.take(500)}
            Field(description,"补充说明（选填）"){description=it.take(500)}
            OutlinedTextField(originalRules,{originalRules=it.take(65536)},modifier=Modifier.fillMaxWidth(),
                label={Text("原图源规则（选填）")},minLines=3,maxLines=6,shape=rounded)
        }
    }
}

private fun sourceRecordTime(time:Long):String = if(time>0)
    java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.ROOT).format(java.util.Date(time)) else "暂无"

@Composable
private fun ImportAuditCard(report:SourceImportAudit){
    var expanded by remember(report.time){mutableStateOf(false)}
    var page by remember(report.time){mutableIntStateOf(0)}
    val pageSize=25
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(card).padding(10.dp)){
        Row(Modifier.fillMaxWidth().clickable{expanded=!expanded},verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("${report.phase} · ${sourceRecordTime(report.time)}",fontWeight=FontWeight.Medium)
                Text(report.summary,color=mute,fontSize=12.sp)
                if(report.reasonCounts.isNotEmpty())Text(report.reasonCounts.entries.joinToString(" · "){"${it.key} ${it.value}"},color=mute,fontSize=11.sp)
            }
            Icon(if(expanded)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,"查看导入明细",tint=mute)
        }
        if(expanded){
            report.entries.drop(page*pageSize).take(pageSize).forEach{entry->
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(.2f),modifier=Modifier.padding(vertical=3.dp))
                Text("#${entry.index} ${entry.name.ifBlank{"未知图源"}} · ${entry.result}",fontSize=13.sp,fontWeight=FontWeight.Medium)
                Text("${entry.format} · ${entry.detail}",color=mute,fontSize=12.sp)
            }
            if(report.entries.size>pageSize)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton(onClick={page--},enabled=page>0){Text("上一页")}
                TextButton(onClick={page++},enabled=(page+1)*pageSize<report.entries.size){Text("下一页")}
            }
            if(report.total>report.entries.size)Hint("另有 ${report.total-report.entries.size} 条重复或超出本地记录上限，见导入汇总。")
        }
    }
}

@Composable
private fun HealthAuditDetails(health:SourceHealth){
    val verified=maxOf(health.lastVerifiedAt,if(health.status=="正常")health.checkedAt else 0)
    Text("最近校验：${sourceRecordTime(health.checkedAt)} · ${health.ms} ms",color=mute,fontSize=12.sp)
    Text("最近联网样本成功：${sourceRecordTime(verified)}",color=mute,fontSize=12.sp)
    Text("最近缓存解码：${sourceRecordTime(health.lastCachedAt)}",color=mute,fontSize=12.sp)
    // Show the four dimensions even if a check stopped before later stages.
    val dimensions=listOf("搜索" to "搜索","推荐" to "发现","目录" to "目录","画页" to "画页")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        dimensions.forEach{(title,label)->
            val latest=health.stages.filter{it.label==label}
            val outcome=when{
                latest.any{it.outcome=="预览"}->"预览"
                latest.any{it.outcome=="需要授权"}->"需授权"
                latest.any{it.outcome=="通过"}&&latest.any{it.outcome in setOf("失败","部分","暂不可达")}->"部分"
                latest.any{it.outcome=="通过"}->"通过"
                latest.any{it.outcome=="失败"}->"失败"
                latest.any{it.outcome=="跳过"}->"未声明"
                latest.isEmpty()->"未测"
                else->"未确认"
            }
            Column(Modifier.weight(1f).clip(RoundedCornerShape(9.dp)).background(card.copy(.7f)).padding(vertical=6.dp),
                horizontalAlignment=Alignment.CenterHorizontally){
                Text(title,fontSize=11.sp,color=mute)
                Text(outcome,fontSize=11.sp,fontWeight=FontWeight.Medium)
            }
        }
    }
    health.stages.forEach{stage->
        Text("${stage.label} · ${stage.outcome} · ${stage.detail}",color=if(stage.outcome=="失败")MaterialTheme.colorScheme.error else mute,fontSize=12.sp)
    }
    val streak=health.attempts.asReversed().takeWhile(::deterministicContentAttempt).size
    if(streak>0)Text("连续明确解析失败：$streak 次",color=mute,fontSize=12.sp)
    if(health.attempts.size>1){
        Text("最近检测",fontSize=13.sp,fontWeight=FontWeight.Medium,modifier=Modifier.padding(top=5.dp))
        health.attempts.asReversed().drop(1).forEach{attempt->
            Text("${sourceRecordTime(attempt.time)} · ${attempt.status} · ${attempt.detail}",color=mute,fontSize=12.sp)
            attempt.stages.forEach{stage->Text("  ${stage.label} · ${stage.outcome} · ${stage.detail}",color=mute,fontSize=11.sp)}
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
        if(invertIcon)Row(Modifier.height(21.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(2.dp)){
            Icon(Icons.Rounded.RadioButtonChecked,null,tint=ink,modifier=Modifier.size(13.dp))
            Icon(Icons.Rounded.RadioButtonUnchecked,null,tint=ink,modifier=Modifier.size(13.dp))
        }else Icon(icon,null,tint=ink,modifier=Modifier.size(21.dp))
        Text(label,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=ink)
    }
}

@Composable
private fun SourceSearchField(value:String,modifier:Modifier=Modifier,onFocus:(Boolean)->Unit={},changed:(String)->Unit){
    val focus=LocalFocusManager.current
    val textColor=MaterialTheme.colorScheme.onSurface
    val feedback=sourceHaptic()
    BasicTextField(value,changed,modifier=modifier.height(46.dp).clip(RoundedCornerShape(16.dp))
        .background(card.copy(.85f)).onFocusChanged{onFocus(it.isFocused)}.testTag("source-search"),singleLine=true,
        textStyle=TextStyle(color=textColor,fontSize=14.sp),cursorBrush=SolidColor(accent),
        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
        keyboardActions=KeyboardActions(onSearch={focus.clearFocus()}),
        decorationBox={innerTextField->
            Row(Modifier.fillMaxSize().padding(start=11.dp,end=5.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(7.dp)){
                Icon(Icons.Rounded.Search,null,tint=mute,modifier=Modifier.size(19.dp))
                Box(Modifier.weight(1f),contentAlignment=Alignment.CenterStart){
                    if(value.isEmpty())Text("搜索图源",color=mute,fontSize=13.sp,maxLines=1)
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
private fun SourceBrowse(l:Library,p:Provider,close:()->Unit,details:()->Unit,open:(Book)->Unit){
    val feeds by produceState<List<DiscoveryFeedRule>>(emptyList(),p.rules,p.active){
        value=withContext(Dispatchers.Default){runCatching{discoveryFeeds(p)}.getOrDefault(emptyList())}
    }
    val website=remember(p.rules){publicSourceWebsite(p)}
    var chosenId by remember(p.id){mutableStateOf<String?>(null)}
    var search by rememberSaveable(p.id){mutableStateOf("")}
    var submitted by remember(p.id){mutableStateOf("")}
    var retry by remember(p.id){mutableIntStateOf(0)}
    var page by remember(p.id){mutableIntStateOf(1)}
    var canMore by remember(p.id){mutableStateOf(false)}
    var books by remember(p.id){mutableStateOf<List<Book>>(emptyList())}
    var busy by remember(p.id){mutableStateOf(false)}
    var error by remember(p.id){mutableStateOf("")}
    val chosen=feeds.firstOrNull{it.id==chosenId}?:feeds.firstOrNull()
    val listState=rememberLazyListState()
    val feedback=sourceHaptic()
    val checked=l.sourceInfo[p.id]
    val canEnable=l.sourceReasons.containsKey(p.id)&&l.sourceReasons[p.id]==null
    val condition=sourceCondition(l.sourceReasons[p.id],canEnable,checked)
    fun submit(){
        if(search.isNotBlank()){feedback();page=1;submitted=search.trim();retry++}
    }
    LaunchedEffect(chosen?.id,submitted,retry,page,p.rules,p.active){
        if(page==1){books=emptyList();canMore=false}
        error="";busy=false
        val query=submitted.takeIf(String::isNotBlank)
        val feed=chosen
        if(!p.active||(!p.searchUsable&&query!=null)||(!p.discoveryUsable&&query==null)||query==null&&feed==null)return@LaunchedEffect
        busy=true
        try{
            val fresh=sourceToolNetwork{
                if(query!=null)SourceRouter.search(p,query,page)
                else SourceRouter.discover(p,requireNotNull(feed),page=page)
            }
            val oldCount=books.size
            books=(books+fresh).distinctBy{it.sid to it.url}
            canMore=fresh.isNotEmpty()&&books.size>oldCount&&page<20&&
                (query!=null||feed?.let{discoveryCanRequestPage(p,it,page+1)}==true)
            if(books.isEmpty())error=if(query==null)"此栏目暂时没有漫画" else "未找到匹配漫画"
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=sourceDiagnostic(e.message);canMore=false}
        finally{busy=false}
    }
    LaunchedEffect(books.size,page){if(page==1&&books.isNotEmpty())listState.scrollToItem(0)}
    // Only a deliberate scroll into the list end triggers a new page. Avoid eager
    // repeated loads when the first page is shorter than the viewport.
    LaunchedEffect(listState,books.size,canMore,busy){
        if(canMore&&!busy)snapshotFlow{
            listState.isScrollInProgress&&listState.firstVisibleItemIndex>0&&
                (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1)>=books.lastIndex-2
        }.collect{atEnd->if(atEnd&&!busy&&canMore){canMore=false;page++}}
    }
    Panel(sourceDisplayName(p),close,scrollBody=false){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(sourceStatusLabel(condition,l.sourceReasons[p.id],checked),color=conditionColor(condition,checked),fontSize=13.sp,fontWeight=FontWeight.Medium)
                if(website!=null)Text(Uri.parse(website).host.orEmpty(),color=mute,fontSize=11.sp,maxLines=1)
            }
            Tool(Icons.Rounded.MoreHoriz,"规则与诊断"){details()}
        }
        sourceDisplayRemark(p).takeIf{it.isNotBlank()}?.let{
            Text(it,color=mute,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        if(!p.active){
            Hint("图源已停用")
            Button(onClick={l.setSourceEnabled(setOf(p.id),true)},enabled=canEnable&&!l.importing&&!l.sourcesSaving,
                modifier=Modifier.fillMaxWidth().padding(top=8.dp)){Text("启用图源")}
        }else{
            if(p.searchUsable){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Field(search,"在此图源内搜索",Modifier.weight(1f),onEnter={submit()}){search=it.take(120)}
                    Tool(Icons.Rounded.Search,"搜索此图源",feedback=false){submit()}
                }
                if(submitted.isNotEmpty())ListMenuRow("返回栏目"){submitted="";search="";page=1}
            }
            if(submitted.isEmpty()&&feeds.isNotEmpty()&&p.discoveryUsable){
                Filters(feeds.map{it.title},feeds.indexOfFirst{it.id==chosen?.id}){index->chosenId=feeds[index].id;page=1}
            }else if(submitted.isEmpty()&&feeds.isEmpty()){
                Hint(if(p.searchUsable)"此图源没有推荐栏目，可以直接搜索" else "此图源暂不支持搜索或推荐")
            }
            if(books.isNotEmpty()||busy||error.isNotEmpty()){
                LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false).heightIn(max=410.dp),state=listState,
                    verticalArrangement=Arrangement.spacedBy(5.dp)){
                    items(books,key={"${it.sid}|${it.url}"}){book->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).clickable{open(book)}
                            .padding(vertical=4.dp,horizontal=4.dp),verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            Cover(l,book,Modifier.size(width=47.dp,height=64.dp))
                            Column(Modifier.weight(1f)){
                                Text(book.title,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                                if(book.author.isNotBlank())Text(book.author,color=mute,fontSize=12.sp,maxLines=1)
                            }
                            Icon(Icons.Rounded.ChevronRight,null,tint=mute)
                        }
                    }
                    if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=8.dp))}
                    if(error.isNotBlank())item{
                        Text(error,color=mute,fontSize=13.sp)
                        TextButton(onClick={retry++}){Text("重试")}
                    }
                    if(canMore&&!busy)item{
                        TextButton(onClick={canMore=false;page++},modifier=Modifier.fillMaxWidth()){Text("继续浏览")}
                    }
                    if(!canMore&&!busy&&error.isBlank()&&books.isNotEmpty())item{
                        Text("到底了～",color=mute,fontSize=12.sp,modifier=Modifier.fillMaxWidth().padding(vertical=8.dp),textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceDetail(l:Library,p:Provider,close:()->Unit,onTest:()->Unit,onDelete:()->Unit){
    var diagnostics by remember(p.id){mutableStateOf(true)}
    var edit by remember(p.id){mutableStateOf(false)}
    var debug by remember(p.id){mutableStateOf(false)}
    var ruleKey by remember(p.id){mutableIntStateOf(0)}
    val keys=listOf("ruleSearchUrl","ruleSearchList","ruleSearchName","ruleSearchNoteUrl","ruleSearchCoverUrl",
        "ruleChapterUrl","ruleChapterList","ruleChapterName","ruleContentUrl","ruleBookContent",
        "ruleRecommendUrl","ruleRecommendList","ruleRecommendName","ruleRecommendNoteUrl","ruleRecommendCoverUrl")
    var drafts by remember(p.id){mutableStateOf(keys.associateWith{p[it]})}
    val compatible=l.sourceReasons.containsKey(p.id)&&l.sourceReasons[p.id]==null
    val reason=l.sourceReasons[p.id]
    val health=l.sourceInfo[p.id]
    val condition=sourceCondition(reason,compatible,health)
    val discoveryRecords=l.discoveryDiagnostics[p.id].orEmpty()
    val warnings by produceState<List<String>>(emptyList(),p.rules,diagnostics){
        value=if(diagnostics)withContext(Dispatchers.IO){runCatching{p.compatibilityWarnings}.getOrDefault(emptyList())}else emptyList()
    }
    val draftProvider=remember(p,drafts){editedSourceRules(p,drafts)}
    Panel("规则与诊断",close){
        Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text(sourceDisplayName(p),fontSize=16.sp,fontWeight=FontWeight.SemiBold)
            Text(condition.title,color=conditionColor(condition,health),fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            Text(p.host,color=mute,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            originalSourceGroup(p).takeIf(String::isNotBlank)?.let{Text("原始分组：$it",color=mute,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)}
            if(condition==SourceCondition.NativePending)Text("当前原生解析器不支持此规则，不代表网站已失效。",color=mute,fontSize=12.sp)
            SourceCapabilities(p)
            if(compatible)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick=onTest,enabled=l.ready){Text("手动校验图源")}
                TextButton(onClick={l.setSourceEnabled(setOf(p.id),!p.active)},enabled=!l.importing&&!l.sourcesSaving){
                    Text(if(p.active)"停用" else "启用")
                }
            }
            ListMenuRow(if(diagnostics)"收起检测记录" else "检测记录"){diagnostics=!diagnostics}
            if(diagnostics){
                reason?.let{Hint(it)}
                health?.let{Hint("${it.detail} · ${it.ms} ms");HealthAuditDetails(it)}
                if(reason==null&&health==null)Hint("暂无检测记录")
                if(warnings.isNotEmpty())Hint(warnings.joinToString("；",prefix="部分规则被忽略："))
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(.35f))
                Text("推荐栏目诊断",fontSize=13.sp,fontWeight=FontWeight.Medium)
                if(discoveryRecords.isEmpty())Text("暂无推荐检测记录",color=mute,fontSize=12.sp)
                discoveryRecords.take(8).forEach{entry->
                    Text("${entry.title} · ${entry.result}",fontSize=12.sp,color=mute)
                }
                if(p.active&&SourceCapability.DISCOVER in SourceRouter.capabilities(p))
                    TextButton(onClick={l.retryDiscovery(p.id)}){Text("手动重试推荐")}
            }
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
            ListMenuRow("删除此图源",destructive=true,enabled=!l.importing&&!l.sourcesSaving){onDelete()}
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
