@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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

private enum class SourceCondition(val title:String) {
    Unchecked("未检测"), Available("样本可读"), NativePending("原生规则待适配"), RulePending("规则待确认"),
    Network("网络异常"), NoMatch("暂无匹配"), AccessRestricted("访问受限"), Authorization("需要授权"), Preview("仅预览"), Recheck("部分可用 / 未确认"), ContentFailure("检测失败")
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
private fun sourceHaptic():()->Unit {
    val enabled=LocalSourceHaptics.current
    val view=androidx.compose.ui.platform.LocalView.current
    return { if(enabled)view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }
}

/** Tap to browse. Management only appears after a deliberate long press.
 * Root suppresses its normal Dock while our selection bar or a modal is active. */
@Composable
fun Sources(l: Library, onSelectionModeChanged: (Boolean)->Unit = {}) {
    CompositionLocalProvider(LocalSourceHaptics provides l.touch){SourcesBody(l,onSelectionModeChanged)}
}
@Composable
private fun SourcesBody(l: Library,onSelectionModeChanged:(Boolean)->Unit) {
    if (LocalNavigationPreview.current) {
        SourcesPreview(l)
        return
    }
    val providers=l.providers
    val reasons=l.sourceReasons
    val health=l.sourceInfo
    val compatibleIds=remember(providers,reasons) {
        providers.filter{reasons.containsKey(it.id)&&reasons[it.id]==null}.map{it.id}.toSet()
    }
    val allIds=remember(providers){providers.map{it.id}.toSet()}
    // Only verified content/rule failures; never select transient DNS/TLS/timeout,
    // missing matches or unsupported rules as failures to be deleted.
    val confirmedFailures=remember(health,allIds,l.failedSourceIds) {
        l.failedSourceIds.intersect(allIds).filter{health[it]?.tone==SourceHealthTone.Red}.toSet()
    }
    var searchExpanded by rememberSaveable{mutableStateOf(false)}
    var filter by rememberSaveable{mutableStateOf("")}
    var keyword by rememberSaveable{mutableStateOf("")}
    var selection by remember{mutableStateOf<Set<String>>(emptySet())}
    var detailId by remember{mutableStateOf<String?>(null)}
    var detailRules by remember{mutableStateOf(false)}
    var deleteConfirm by remember{mutableStateOf<Set<String>?>(null)}
    var showImport by remember{mutableStateOf(false)}
    var showSubscriptions by remember{mutableStateOf(false)}
    var showTools by remember{mutableStateOf(false)}
    var showCheck by remember{mutableStateOf(false)}
    var showAi by remember{mutableStateOf(false)}
    var statusFilter by rememberSaveable{mutableStateOf<SourceHealthTone?>(null)}
    var collapsedGroups by remember{mutableStateOf<Set<String>>(emptySet())}
    var checkIds by remember{mutableStateOf<Set<String>>(emptySet())}
    var seenCompletion by remember{mutableIntStateOf(l.sourceTestCompletion)}
    LaunchedEffect(l.sourceTestCompletion) {
        if(l.sourceTestCompletion!=seenCompletion){
            seenCompletion=l.sourceTestCompletion
            if(confirmedFailures.isNotEmpty()){
                filter="";statusFilter=SourceHealthTone.Red;selection=confirmedFailures
                collapsedGroups=emptySet()
            } else selection=emptySet()
        }
    }
    var exportIds by remember{mutableStateOf<Set<String>?>(null)}

    val selected=remember(selection,allIds){selection.intersect(allIds)}
    val selecting=selected.isNotEmpty()
    val tones=remember(providers,reasons,health,compatibleIds){providers.associate{p->
        p.id to sourceTone(sourceCondition(reasons[p.id],p.id in compatibleIds,health[p.id]),health[p.id])
    }}
    val counts=remember(tones){tones.values.groupingBy{it}.eachCount()}
    val view=remember(providers,filter,statusFilter,tones) {
        providers.filter{p->(statusFilter==null||tones[p.id]==statusFilter)&&
            "${p.name} ${p.host} ${p["bookSourceGroup"]}".contains(filter.trim(),true)}
    }
    val visibleIds=remember(view){view.map{it.id}.toSet()}
    val siteKeys=remember(providers){providers.associate{it.id to sourceDomainKey(it)}}
    val variantLabels=remember(providers,siteKeys){
        providers.groupBy{siteKeys[it.id] ?: "source:${it.id}"}.values.filter{it.size>1}
            .flatMap{variants->variants.mapIndexed{index,p->p.id to "版本 ${index+1}"}}.toMap()
    }
    val siteGroups=remember(view,siteKeys,tones,health,l.testingSources){
        view.groupBy{siteKeys[it.id] ?: "source:${it.id}"}.mapValues{(_,variants)->
            if(l.testingSources)variants else variants.sortedWith(compareBy<Provider>{if(tones[it.id]==SourceHealthTone.Green)0 else 1}
                .thenBy{health[it.id]?.ms?.takeIf{ms->ms>0} ?: Long.MAX_VALUE})
        }
    }
    val mutableSources=!l.importing&&l.ready&&!l.sourcesSaving&&!l.testingSources
    val detail=providers.firstOrNull{it.id==detailId}
    val anyModal=detail!=null||deleteConfirm!=null||showImport||showSubscriptions||
        showTools||showCheck||showAi||l.previewImportReport!=null
    val updateDock=rememberUpdatedState(onSelectionModeChanged)
    SideEffect{updateDock.value(selecting||anyModal)}
    DisposableEffect(Unit){onDispose{updateDock.value(false)}}
    val haptic=LocalHapticFeedback.current
    val feedback=sourceHaptic()
    fun clearSelection(){feedback();selection=emptySet()}
    fun toggle(id:String){
        if(l.touch)haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        selection=if(id in selected)selected-id else selected+id
    }
    fun detect(items:List<Provider>,word:String=""){
        if(items.isNotEmpty()&&!l.testingSources)l.testSources(items,word)
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        uri?.let{l.prepareSourceImport(it)}
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        uri?.let{
            val ids=exportIds
            l.exportSources(it,if(ids==null)l.providers else l.providers.filter{p->p.id in ids})
        }
        exportIds=null
    }
    BackHandler(enabled=l.screen==Screen.Sources&&!anyModal&&(selecting||searchExpanded)){
        when{
            selecting -> clearSelection()
            searchExpanded -> {searchExpanded=false;filter=""}
        }
    }

    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(start=16.dp,end=10.dp,top=8.dp,bottom=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
            Column(Modifier.weight(1f)){
                Text(if(selecting)"已选 ${selected.size} 个图源" else "图源",
                    fontSize=if(selecting)19.sp else 26.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(!selecting)Text(sourceCountLabel(providers)+" · ${counts[SourceHealthTone.Green]?:0} 可读"+(statusFilter?.let{" · "+toneTitle(it)}.orEmpty()),color=mute,fontSize=12.sp)
            }
            if(selecting){
                TextButton(onClick={feedback();showTools=true},contentPadding=PaddingValues(horizontal=6.dp)){Text("选择",maxLines=1,fontSize=13.sp)}
                Tool(Icons.Rounded.Close,"退出选择"){clearSelection()}
            }else{
                Tool(Icons.Rounded.FilterList,"筛选与管理"){showTools=true}
                Tool(Icons.Rounded.Search,if(searchExpanded)"收起搜索" else "搜索图源"){
                    searchExpanded=!searchExpanded
                    if(!searchExpanded)filter=""
                }
                Tool(Icons.Rounded.Add,"导入图源"){showImport=true}
            }
        }
        if(searchExpanded)SourceSearchField(filter,Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=5.dp),autofocus=true){filter=it}
        if(l.importing||l.sourcesSaving||l.testingSources){
            Column(Modifier.fillMaxWidth().padding(horizontal=17.dp,vertical=3.dp)){
                if(l.testingSources){
                    LinearProgressIndicator(progress={(l.sourceTestDone.toFloat()/l.sourceTestTotal.coerceAtLeast(1)).coerceIn(0f,1f)},
                        modifier=Modifier.fillMaxWidth().height(2.dp))
                    Row(Modifier.heightIn(min=30.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("校验 ${l.sourceTestDone} / ${l.sourceTestTotal}",color=mute,fontSize=12.sp,modifier=Modifier.weight(1f))
                        TextButton(onClick=l::cancelSourceTests,contentPadding=PaddingValues(horizontal=6.dp)){Text("停止",fontSize=12.sp)}
                    }
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                    Row(Modifier.heightIn(min=30.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(if(l.importing)l.sourceImportPhase.ifBlank{"正在处理…"} else "正在保存…",color=mute,fontSize=12.sp,modifier=Modifier.weight(1f))
                        if(l.sourceImportCancelable)TextButton(onClick=l::cancelPendingSourceImport,contentPadding=PaddingValues(horizontal=6.dp)){Text("取消",fontSize=12.sp)}
                    }
                }
            }
        }
        if(providers.isNotEmpty()&&!selecting&&!searchExpanded){
            Row(Modifier.fillMaxWidth().padding(horizontal=17.dp,vertical=2.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                SourceLegend(SourceHealthTone.Green,"样本可读")
                SourceLegend(SourceHealthTone.Gray,"未检")
                SourceLegend(SourceHealthTone.Yellow,"待确认")
                SourceLegend(SourceHealthTone.Red,"失败")
            }
        }
        if(providers.isEmpty()){
            if(l.importing||l.sourcesSaving)Spacer(Modifier.weight(1f))
            else Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp).padding(bottom=90.dp),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Icon(Icons.Rounded.Layers,null,tint=accent,modifier=Modifier.size(42.dp))
                    Text("还没有图源",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                    Text("支持原生图源 JSON 与外部规则转换，无默认接入。",color=mute,fontSize=13.sp)
                    Button(onClick={showImport=true},enabled=mutableSources&&!l.sourcesSaving){
                        Icon(Icons.Rounded.Add,null,Modifier.size(18.dp));Spacer(Modifier.width(4.dp));Text("导入图源")
                    }
                }
            }
        } else if(view.isEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text("没有匹配的图源",color=mute)
                    TextButton(onClick={filter="";statusFilter=null}){Text("清除筛选")}
                }
            }
        } else{
            val listState=rememberLazyListState()
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=listState,
                contentPadding=PaddingValues(start=15.dp,end=15.dp,top=3.dp,bottom=if(selecting)5.dp else 108.dp),
                verticalArrangement=Arrangement.spacedBy(5.dp)){
                for((site,variants) in siteGroups){
                    if(variants.size>1)item(key="source-group:$site"){
                        val collapsed=site in collapsedGroups
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable{
                            feedback();collapsedGroups=if(collapsed)collapsedGroups-site else collapsedGroups+site
                        }.padding(horizontal=10.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text(site.removePrefix("site:"),fontSize=13.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
                                Text("${variants.size} 个版本 · ${variants.count{tones[it.id]==SourceHealthTone.Green}} 可读"+
                                    (if(selecting)" · ${variants.count{it.id in selected}} 已选" else ""),fontSize=11.sp,color=mute)
                            }
                            Icon(if(collapsed)Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                                if(collapsed)"展开同站版本" else "收起同站版本",tint=mute)
                        }
                    }
                    if(variants.size==1||site !in collapsedGroups)items(variants,key={it.id}){p->
                        SourceListRow(p,reasons[p.id],health[p.id],p.id in compatibleIds,selecting,p.id in selected,
                            onTap={if(selecting)toggle(p.id)else{feedback();detailId=p.id;detailRules=false}},
                            onLongPress={toggle(p.id)},variantLabel=variantLabels[p.id])
                    }
                }
            }
        }
        if(selecting){
            Glass(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=7.dp),radius=22.dp,lifted=true){
                Column(Modifier.fillMaxWidth().padding(horizontal=4.dp,vertical=5.dp)){
                    if(selected.any{it !in visibleIds})Text("另有 ${selected.count{it !in visibleIds}} 项不在当前筛选结果中",
                        fontSize=11.sp,color=mute,modifier=Modifier.padding(start=12.dp,top=3.dp))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(0.dp),verticalAlignment=Alignment.CenterVertically){
                        SourceAction(Icons.Rounded.FactCheck,"校验",Modifier.weight(1f),
                            enabled=!l.testingSources&&l.ready){checkIds=selected;showCheck=true}
                        SourceAction(Icons.Rounded.CheckCircleOutline,"启用",Modifier.weight(1f),
                            enabled=mutableSources&&providers.any{it.id in selected&&it.id in compatibleIds&&!it.active}){
                            l.setSourceEnabled(selected,true)
                        }
                        SourceAction(Icons.Rounded.RemoveCircleOutline,"停用",Modifier.weight(1f),
                            enabled=mutableSources&&providers.any{it.id in selected&&it.active}){
                            l.setSourceEnabled(selected,false)
                        }
                        SourceAction(Icons.Rounded.DeleteOutline,"删除",Modifier.weight(1f),enabled=mutableSources,
                            tint=MaterialTheme.colorScheme.error){deleteConfirm=selected}
                    }
                }
            }
        }
    }
    if(showImport)Panel("导入图源",{showImport=false}){
        Text("支持图源 JSON 和外部规则原生转换。确认保存后默认启用，不自动校验。",color=mute,fontSize=12.sp,modifier=Modifier.padding(bottom=7.dp))
        Field(l.sourceText,"粘贴图源链接"){l.sourceText=it}
        Row(Modifier.fillMaxWidth().padding(top=6.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Button(onClick={showImport=false;l.prepareSourceImport()},modifier=Modifier.weight(1f),
                enabled=mutableSources&&!l.sourcesSaving&&l.sourceText.isNotBlank()){Text("链接导入")}
            OutlinedButton(onClick={showImport=false;pick.launch(arrayOf("*/*"))},modifier=Modifier.weight(1f),
                enabled=mutableSources&&!l.sourcesSaving){Text("文件导入")}
        }
        ListMenuRow("图源订阅"){showImport=false;showSubscriptions=true}
        ListMenuRow("AI 制源"){showImport=false;showAi=true}
    }
    if(showAi)NativeSourceAiPanel(l){showAi=false}
    if(showSubscriptions)Panel("图源订阅",{showSubscriptions=false}){
        Column(Modifier.verticalScroll(rememberScrollState())){SourceSubscriptionManagement(l)}
    }
    if(showTools)Panel(if(selecting)"选择图源" else "筛选与管理",{showTools=false}){
        Column(Modifier.heightIn(max=520.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(3.dp)){
            fun choose(ids:Set<String>,tone:SourceHealthTone?=null){
                filter="";statusFilter=tone;selection=ids;showTools=false
            }
            if(selecting){
                ListMenuRow("全选所有图源 (${allIds.size})"){choose(allIds)}
                ListMenuRow("反选当前结果"){selection=(selected-visibleIds)+(visibleIds-selected);showTools=false}
                for(tone in listOf(SourceHealthTone.Yellow,SourceHealthTone.Red,SourceHealthTone.Gray,SourceHealthTone.Green)){
                    ListMenuRow("选择${toneTitle(tone)} (${counts[tone]?:0})"){
                        choose(tones.filterValues{it==tone}.keys,tone)
                    }
                }
                ListMenuRow("取消选择"){selection=emptySet();statusFilter=null;showTools=false}
                ListMenuRow("导出所选"){exportIds=selected;showTools=false;export.launch("雾漫所选图源.json")}
            }else{
                ListMenuRow("全部 (${allIds.size})"){statusFilter=null;showTools=false}
                for(tone in listOf(SourceHealthTone.Green,SourceHealthTone.Yellow,SourceHealthTone.Red,SourceHealthTone.Gray)){
                    ListMenuRow("${toneTitle(tone)} (${counts[tone]?:0})"){
                        statusFilter=tone;showTools=false
                    }
                }
                if(visibleIds.isNotEmpty())ListMenuRow("批量管理当前结果"){selection=visibleIds;showTools=false}
                ListMenuRow("导出所有图源"){exportIds=null;showTools=false;export.launch("雾漫画源.json")}
            }
        }
    }
    if(showCheck)Panel("校验所选图源",{showCheck=false}){
        Text("手动检查 ${checkIds.size} 个图源；每源最多55秒。搜索、推荐、目录及画页独立记录；样本解码通过不代表完整章节。完成后自动选择本次确认失败源，不自动删除。超时、访问限制和无搜索结果不会视为失效。",color=mute,fontSize=12.sp)
        Spacer(Modifier.height(8.dp))
        Field(keyword,"检测关键词（留空使用图源默认词）"){keyword=it}
        Button(onClick={showCheck=false;detect(providers.filter{it.id in checkIds},keyword)},
            modifier=Modifier.fillMaxWidth().padding(top=8.dp),enabled=!l.testingSources&&checkIds.isNotEmpty()){
            Text("开始校验")
        }
    }
    deleteConfirm?.let{ids->
        val removing=ids.intersect(allIds)
        Panel("删除 ${removing.size} 个图源？",{deleteConfirm=null}){
            Text("仅移除图源规则，已缓存或下载的章节及阅读记录将保留。",color=mute,fontSize=13.sp)
            Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={deleteConfirm=null},modifier=Modifier.weight(1f)){Text("取消")}
                Button(onClick={
                    l.deleteSources(removing);selection=selection-removing;deleteConfirm=null;detailId=null
                },modifier=Modifier.weight(1f),enabled=removing.isNotEmpty()&&mutableSources,
                    colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error)){Text("确认删除")}
            }
        }
    }
    // During saving close preview and show exactly one phase indicator.
    l.previewImportReport?.takeUnless{l.importing||l.sourcesSaving}?.let{report->
        Panel("导入预览",l::cancelSourceImport){
            Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Hint("读取 ${report.total} 条 · 可导入 ${report.accepted.size} 条 · 待适配 ${report.rejected.size} 条")
                Text("可保存 ${report.accepted.size} 项 · 重复 ${report.duplicateCount} 项",fontSize=13.sp)
                if(l.importMetadataOnlyCount>0) {
                    ListMenuRow(if(l.importKeepMetadataOnly)"仅保留原生可读图源" else "高级：保留 ${l.importMetadataOnlyCount} 个仅资料图源"){
                        l.changeImportKeepMetadataOnly(!l.importKeepMetadataOnly)
                    }
                }
                if(report.catalogOnly>0 || report.searchOnly>0)
                    Hint("仅资料图源不能在雾漫原生阅读，不参与推荐或搜索结果。")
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
                }
                if(l.rebuildTargetCount>0){
                    Text("仍有可尝试网页重建的来源。仅对你有权访问并制源的公开网站进行有限检查，每次最多8站；不会绕过登录或访问限制，也不会自动保存。",fontSize=11.sp,color=mute)
                    OutlinedButton(onClick=l::rebuildSkippedSources,enabled=!l.importing&&!l.rebuildingSources,
                        modifier=Modifier.fillMaxWidth()){Text("尝试网页重建（${l.rebuildTargetCount} 个候选）")}
                }
                Text("兼容性判断仅检查格式，不等于站点在线或具备全部功能。保存后可自行校验。",color=mute,fontSize=12.sp)
            }
            Button(onClick=l::confirmSourceImport,enabled=l.previewSources.isNotEmpty()&&!l.importing&&!l.sourcesSaving,
                modifier=Modifier.fillMaxWidth().padding(top=8.dp)){Text("保存")}
            Link("取消"){l.cancelSourceImport()}
        }
    }
    detail?.let{p->
        if(detailRules)SourceDetail(l,p,{detailRules=false},onTest={detect(listOf(p))},onDelete={detailId=null;deleteConfirm=setOf(p.id)})
        else SourceBrowse(l,p,{detailId=null},{detailRules=true},{detailId=null;l.open(it)})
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
    Panel("图源与诊断",close){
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
                                    Text(p.name,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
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
            TextButton(onClick={exportAudit.launch("雾漫画源诊断.json")},modifier=Modifier.fillMaxWidth()){Text("导出诊断报告")}
        }
    }
}

private fun toneTitle(tone:SourceHealthTone):String=when(tone){
    SourceHealthTone.Green->"可用（绿色）"
    SourceHealthTone.Yellow->"待确认（橙色）"
    SourceHealthTone.Red->"失败（红色）"
    SourceHealthTone.Gray->"未检验（灰色）"
}

@Composable
private fun NativeSourceAiPanel(l:Library,close:()->Unit){
    var site by rememberSaveable{mutableStateOf("")}
    var description by rememberSaveable{mutableStateOf("")}
    val ctx=LocalContext.current
    Panel("AI 制源",close){
        Text("填写有权访问和制作图源的公开网站。复制提示词到外部 AI，要求给出原生规则与失败原因；生成结果需重新导入校验，不等于已经可读。",color=mute,fontSize=12.sp)
        Spacer(Modifier.height(6.dp))
        Field(site,"网站地址"){site=it}
        Field(description,"补充说明（选填）"){description=it}
        Button(onClick={
            runCatching{
                val prompt=nativeSourceAiPrompt(site.trim(),description)
                val clipboard=ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("雾漫原生制源提示词",prompt))
            }.onSuccess{l.notify("制源提示词已复制")}.onFailure{l.notify("无法生成提示词，请检查公开网站地址")}
        },enabled=site.isNotBlank(),modifier=Modifier.fillMaxWidth().padding(top=8.dp)){Text("复制 AI 制源提示词")}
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
                         enabled:Boolean=true,tint:Color=LocalContentColor.current,action:()->Unit){
    val feedback=sourceHaptic()
    Column(modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled=enabled,role=Role.Button,onClick={feedback();action()})
        .padding(vertical=9.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)){
        Icon(icon,null,tint=if(enabled)tint else mute.copy(.6f),modifier=Modifier.size(21.dp))
        Text(label,fontSize=11.sp,maxLines=1,color=if(enabled)tint else mute.copy(.6f))
    }
}

@Composable
private fun SourceSearchField(value:String,modifier:Modifier=Modifier,autofocus:Boolean=false,changed:(String)->Unit){
    val focus=LocalFocusManager.current
    val focusRequester=remember{FocusRequester()}
    val textColor=MaterialTheme.colorScheme.onSurface
    LaunchedEffect(autofocus){if(autofocus)focusRequester.requestFocus()}
    BasicTextField(value,changed,modifier=modifier.height(46.dp).clip(RoundedCornerShape(16.dp))
        .background(card.copy(.85f)).focusRequester(focusRequester).testTag("source-search"),singleLine=true,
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
                if(value.isNotEmpty())IconButton(onClick={changed("")},modifier=Modifier.size(35.dp)){
                    Icon(Icons.Rounded.Close,"清除搜索",tint=mute,modifier=Modifier.size(17.dp))
                }
            }
        })
}

@Composable
private fun SourceListRow(
    p:Provider,reason:String?,health:SourceHealth?,compatible:Boolean,
    selecting:Boolean,checked:Boolean,onTap:()->Unit,onLongPress:()->Unit,interactive:Boolean=true,variantLabel:String?=null
){
    val condition=sourceCondition(reason,compatible,health)
    val color=conditionColor(condition,health)
    val shape=RoundedCornerShape(17.dp)
    Row(Modifier.fillMaxWidth().clip(shape)
        .background(if(checked)accent.copy(.13f)else card.copy(.64f))
        .testTag("source-row:${p.id}")
        .combinedClickable(enabled=interactive,role=Role.Button,
            onClickLabel=if(selecting)"切换选择" else "浏览图源",
            onLongClickLabel="选择图源",onClick=onTap,onLongClick=onLongPress)
         .semantics{
            if(selecting)selected=checked
            stateDescription=condition.title+(if(p.active)"，已启用" else "，已停用")
        }
        .heightIn(min=54.dp).padding(horizontal=12.dp,vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)){
        if(!selecting)Icon(Icons.Rounded.Language,null,tint=if(p.active)accent else mute,modifier=Modifier.size(21.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(p.name,fontSize=15.sp,fontWeight=FontWeight.Medium,
                color=if(p.active)MaterialTheme.colorScheme.onSurface else mute,
                maxLines=1,overflow=TextOverflow.Ellipsis)
            if(sourceTone(condition,health) in setOf(SourceHealthTone.Yellow,SourceHealthTone.Red)){
                val stage=health?.stages?.lastOrNull{it.label!="发现" && it.outcome in setOf("失败","暂不可达","未确认","部分","需要授权","预览")} ?: health?.stages?.lastOrNull{it.outcome in setOf("失败","暂不可达","未确认","部分","需要授权","预览")}
                val label=reason ?: stage?.let{"${it.label}：${it.detail}"} ?: health?.detail?.takeIf{it.isNotBlank()} ?: condition.title
                Text((variantLabel?.let{"$it · "}.orEmpty())+condition.title+" · "+auditText(label,150)+(health?.attempts?.size?.takeIf{it>0}?.let{" · 近 $it 次"}.orEmpty()),
                    fontSize=11.sp,color=mute,maxLines=2,overflow=TextOverflow.Ellipsis)
            }else if(variantLabel!=null){
                Text("$variantLabel · ${condition.title}",fontSize=11.sp,color=mute,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.size(width=32.dp,height=24.dp),contentAlignment=Alignment.Center){
            Box(Modifier.size(9.dp).clip(RoundedCornerShape(50)).background(color)
                .semantics{contentDescription=condition.title})
        }
        if(!p.active)Icon(Icons.Rounded.PauseCircleOutline,"已停用",tint=mute,modifier=Modifier.size(18.dp))
        if(selecting)Icon(if(checked)Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            if(checked)"已选" else "未选",tint=if(checked)accent else mute,modifier=Modifier.size(22.dp))
        if(!selecting)Icon(Icons.Rounded.ChevronRight,null,tint=mute,modifier=Modifier.size(20.dp))
    }
}

@Composable
private fun SourceLegend(tone:SourceHealthTone,label:String){
    val condition=when(tone){
        SourceHealthTone.Green->SourceCondition.Available
        SourceHealthTone.Gray->SourceCondition.Unchecked
        SourceHealthTone.Yellow->SourceCondition.Recheck
        SourceHealthTone.Red->SourceCondition.NativePending
    }
    val color=if(tone==SourceHealthTone.Green){
        if(LocalContentColor.current.luminance()>.5f)Color(0xff79D9A1) else Color(0xff27874D)
    }else conditionColor(condition)
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
        Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(color))
        Text(label,color=mute,fontSize=10.sp,maxLines=1)
    }
}

@Composable
private fun ListMenuRow(label:String,destructive:Boolean=false,action:()->Unit){
    val feedback=sourceHaptic()
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role=Role.Button,onClick={feedback();action()})
        .heightIn(min=42.dp).padding(horizontal=6.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
        Text(label,fontSize=14.sp,color=if(destructive)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier=Modifier.weight(1f))
        Icon(Icons.Rounded.ChevronRight,null,tint=mute,modifier=Modifier.size(18.dp))
    }
}

private fun sourceCountLabel(providers:List<Provider>):String {
    return "${providers.size} 个图源"
}

private fun SourceCapability.title():String=when(this){
    SourceCapability.SEARCH->"搜索"
    SourceCapability.DISCOVER->"推荐"
    SourceCapability.CATALOG->"目录"
    SourceCapability.PAGES->"画页"
    SourceCapability.ACCOUNT->"账号"
}

@Composable
private fun SourceCapabilities(p:Provider) {
    val manifest=remember(p.rules){MistPluginManifest.ofProvider(p)}
    val capabilities=remember(p.rules){SourceRouter.capabilities(p)}
    Text("图源 · ${if(manifest!=null)"旧版规则" else p["sourceImportFormat"].ifBlank{"JSON"}}",fontSize=12.sp,color=mute)
    val supported=capabilities.filter{it!=SourceCapability.ACCOUNT}.joinToString(" · "){it.title()}
    Text("支持：${supported.ifBlank{"无"}}",color=mute,fontSize=12.sp)
    if(manifest!=null&&SourceCapability.ACCOUNT in manifest.capabilities)
        Hint("旧版规则声明账号功能，当前不提供该功能。")
    if(SourceCapability.PAGES !in capabilities)
        Hint("不支持原生画页阅读；仅提供资料。")
}

@Composable
private fun SourceBrowse(l:Library,p:Provider,close:()->Unit,details:()->Unit,open:(Book)->Unit){
    val feeds by produceState<List<DiscoveryFeedRule>>(emptyList(),p.rules,p.active){
        value=withContext(Dispatchers.Default){runCatching{discoveryFeeds(p)}.getOrDefault(emptyList())}
    }
    val website=remember(p.rules){publicSourceWebsite(p)}
    val compatible=remember(p.rules){SourceCapability.DISCOVER in SourceRouter.capabilities(p)}
    var chosen by remember(p.id){mutableStateOf<DiscoveryFeedRule?>(null)}
    var retry by remember(p.id){mutableIntStateOf(0)}
    var books by remember(p.id){mutableStateOf<List<Book>>(emptyList())}
    var busy by remember(p.id){mutableStateOf(false)}
    var error by remember(p.id){mutableStateOf("")}
    LaunchedEffect(chosen,retry,p.rules,p.active){
        books=emptyList();error="";busy=false
        val feed=chosen?:return@LaunchedEffect
        if(!p.active||!compatible){error="请先启用兼容图源";return@LaunchedEffect}
        busy=true
        try{
            books=sourceToolNetwork{SourceRouter.discover(p,feed)}
            if(books.isEmpty())error="此栏目暂时没有漫画"
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=sourceDiagnostic(e.message)}
        finally{busy=false}
    }
    Panel(p.name,close){
        Column(Modifier.heightIn(max=540.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(7.dp)){
            if(website!=null)Text(Uri.parse(website).host.orEmpty(),color=mute,fontSize=12.sp,maxLines=1)
            SourceCapabilities(p)
            val checked=l.sourceInfo[p.id]
            val canEnable=l.sourceReasons.containsKey(p.id)&&l.sourceReasons[p.id]==null
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    val condition=sourceCondition(l.sourceReasons[p.id],canEnable,checked)
                    Text(condition.title,color=conditionColor(condition,checked),fontWeight=FontWeight.Medium)
                    checked?.let{Text(it.detail,color=mute,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)}
                }
                LiquidSwitch(checked=p.active,change={l.setSourceEnabled(setOf(p.id),it)},enabled=canEnable&&!l.importing&&!l.sourcesSaving&&!l.testingSources)
            }
            if(!p.active)Hint("已停用，启用后才可使用受支持的功能。")
            else if(!compatible)Hint("未提供兼容的推荐栏目，仍可使用受支持的功能。")
            if(feeds.isNotEmpty()&&compatible&&p.active){
                Text("站点栏目",fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                val index=feeds.indexOf(chosen)
                Filters(feeds.map{it.title},index){chosen=feeds[it]}
                when{
                    busy->LinearProgressIndicator(Modifier.fillMaxWidth())
                    error.isNotBlank()->{
                        Text(error,color=mute,fontSize=13.sp)
                        TextButton(onClick={retry++}){Text("重试")}
                    }
                    books.isNotEmpty()->books.forEach{book->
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
                    else -> Text("选择一个分类、排行或推荐栏目进行浏览。",color=mute,fontSize=12.sp)
                }
            }else if(compatible&&p.active)Text("此图源未提供独立浏览栏目。",color=mute,fontSize=12.sp)
            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(.35f))
            ListMenuRow("规则与诊断"){details()}
        }
    }
}

@Composable
private fun SourceDetail(l:Library,p:Provider,close:()->Unit,onTest:()->Unit,onDelete:()->Unit){
    var diagnostics by remember(p.id){mutableStateOf(false)}
    var edit by remember(p.id){mutableStateOf(false)}
    var debug by remember(p.id){mutableStateOf(false)}
    var group by remember(p.id){mutableStateOf(p["bookSourceGroup"])}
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
    val plugin=remember(p.rules){MistPluginManifest.ofProvider(p)}
    val draftProvider=p.copy(rules=p.rules+drafts+("bookSourceGroup" to group))
    Panel("规则与诊断",close){
        Column(Modifier.heightIn(max=570.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text(condition.title,color=conditionColor(condition,health),fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            Text(p.host,color=mute,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(condition==SourceCondition.NativePending)Text("当前原生解析器不支持此规则，不代表网站已失效。",color=mute,fontSize=12.sp)
            SourceCapabilities(p)
            if(compatible)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick=onTest,enabled=!l.testingSources){Text("手动校验图源")}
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
            if(plugin==null)ListMenuRow(if(edit)"收起规则编辑" else "编辑规则"){edit=!edit}
            if(edit&&plugin==null){
                Field(group,"图源分组"){group=it}
                Filters(listOf("搜索地址","搜索列表","标题","链接","封面","目录地址","章节","章节名","章节链接","图片",
                    "推荐地址","推荐列表","推荐标题","推荐链接","推荐封面"),ruleKey){ruleKey=it}
                val key=keys[ruleKey]
                OutlinedTextField(drafts[key].orEmpty(),{drafts=drafts+(key to it)},modifier=Modifier.fillMaxWidth(),
                    label={Text(key)},minLines=3,maxLines=6,shape=rounded)
                Button(onClick={
                    if(l.providers.any{it.id!=p.id&&it.id==draftProvider.id})l.notify("已存在相同图源")
                    else{l.persistSources(l.providers.map{if(it.id==p.id)draftProvider else it});edit=false;close()}
                },enabled=!l.importing,modifier=Modifier.fillMaxWidth()){Text("保存规则")}
            }
            ListMenuRow(if(debug)"收起制源调试器" else "制源调试器"){debug=!debug}
            if(debug)SourceDebugger(if(plugin!=null)p else draftProvider)
            ListMenuRow("删除此图源",destructive=true){if(!l.importing)onDelete()}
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
    Text("仅手动检测当前编辑的规则。使用内置安全 GET 请求，不执行脚本或登录。",fontSize=11.sp,color=mute)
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
    SourceScriptPreview()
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
