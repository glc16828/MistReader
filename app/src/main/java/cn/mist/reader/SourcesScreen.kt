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
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SourceCondition(val title:String) {
    Unchecked("未检测"), Available("可用"), NativePending("原生规则待适配"), RulePending("规则待确认"),
    Network("网络异常"), NoMatch("暂无匹配"), AccessRestricted("访问受限"), Recheck("待复查"), ContentFailure("检测失败")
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

@Composable
private fun conditionColor(condition:SourceCondition):Color = when(condition) {
    SourceCondition.Available -> accent
    SourceCondition.ContentFailure -> MaterialTheme.colorScheme.error
    SourceCondition.Network,SourceCondition.AccessRestricted -> MaterialTheme.colorScheme.tertiary
    else -> mute
}

/** Tap to browse. Management only appears after a deliberate long press.
 * Root suppresses its normal Dock while our selection bar or a modal is active. */
@Composable
fun Sources(l: Library, onSelectionModeChanged: (Boolean)->Unit = {}) {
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
    val confirmedFailures=remember(health,compatibleIds) {
        health.filterValues{it.status in setOf("失败","检测失败")}.keys.intersect(compatibleIds)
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
    var showEnable by remember{mutableStateOf(false)}
    var showCheck by remember{mutableStateOf(false)}
    var exportIds by remember{mutableStateOf<Set<String>?>(null)}

    val selected=remember(selection,allIds){selection.intersect(allIds)}
    val selecting=selected.isNotEmpty()
    val view=remember(providers,filter) {
        providers.filter{"${it.name} ${it.host} ${it["bookSourceGroup"]} ${if(it["mistPluginId"].isNotBlank())"插件" else "图源"}".contains(filter.trim(),true)}
    }
    val visibleIds=remember(view){view.map{it.id}.toSet()}
    val mutableSources=!l.importing&&l.ready
    val detail=providers.firstOrNull{it.id==detailId}
    val anyModal=detail!=null||deleteConfirm!=null||showImport||showSubscriptions||
        showTools||showEnable||showCheck||l.previewImportReport!=null
    val updateDock=rememberUpdatedState(onSelectionModeChanged)
    SideEffect{updateDock.value(selecting||anyModal)}
    DisposableEffect(Unit){onDispose{updateDock.value(false)}}
    val haptic=LocalHapticFeedback.current
    fun clearSelection(){selection=emptySet()}
    fun toggle(id:String){
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        selection=if(id in selected)selected-id else selected+id
    }
    fun detect(items:List<Provider>){
        if(items.isNotEmpty()&&!l.testingSources)l.testSources(items,keyword)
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
            if(selecting) Tool(Icons.Rounded.Close,"退出选择"){clearSelection()}
            Column(Modifier.weight(1f)){
                Text(if(selecting)"已选 ${selected.size} 个图源" else "图源",
                    fontSize=if(selecting)19.sp else 26.sp,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(!selecting)Text(sourceCountLabel(providers),color=mute,fontSize=12.sp)
            }
            if(selecting)Tool(Icons.Rounded.MoreVert,"管理选项"){showTools=true}
            else{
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
                        Text("校验 ${l.sourceTestDone} / ${l.sourceTestTotal}",color=mute,fontSize=11.sp,modifier=Modifier.weight(1f))
                        TextButton(onClick=l::cancelSourceTests,contentPadding=PaddingValues(horizontal=6.dp)){Text("停止",fontSize=12.sp)}
                    }
                } else LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        }else if(confirmedFailures.isNotEmpty()){
            Row(Modifier.fillMaxWidth().padding(horizontal=17.dp),verticalAlignment=Alignment.CenterVertically){
                Text("${confirmedFailures.size} 个源校验失败",color=mute,fontSize=11.sp,modifier=Modifier.weight(1f))
                TextButton(onClick={filter="";selection=confirmedFailures},contentPadding=PaddingValues(horizontal=7.dp)){
                    Text("选择失败源",fontSize=12.sp)
                }
            }
        }
        if(providers.isEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp).padding(bottom=90.dp),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Icon(Icons.Rounded.Layers,null,tint=accent,modifier=Modifier.size(42.dp))
                    Text("还没有图源",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                    Text("支持图源 JSON 和雾漫插件文件，无默认接入。",color=mute,fontSize=13.sp)
                    Button(onClick={showImport=true},enabled=mutableSources&&!l.sourcesSaving){
                        Icon(Icons.Rounded.Add,null,Modifier.size(18.dp));Spacer(Modifier.width(4.dp));Text("导入图源")
                    }
                }
            }
        } else if(view.isEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text("没有匹配的图源",color=mute)
                    TextButton(onClick={filter=""}){Text("清除搜索")}
                }
            }
        } else{
            val listState=rememberLazyListState()
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=listState,
                contentPadding=PaddingValues(start=15.dp,end=15.dp,top=3.dp,bottom=if(selecting)5.dp else 108.dp),
                verticalArrangement=Arrangement.spacedBy(5.dp)){
                items(view,key={it.id}){p->
                    SourceListRow(p,reasons[p.id],health[p.id],p.id in compatibleIds,selecting,p.id in selected,
                        onTap={if(selecting)toggle(p.id)else{detailId=p.id;detailRules=false}},
                        onLongPress={toggle(p.id)})
                }
            }
        }
        if(selecting){
            Glass(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=7.dp),radius=22.dp,lifted=true){
                Column(Modifier.fillMaxWidth().padding(horizontal=4.dp,vertical=5.dp)){
                    if(selected.any{it !in visibleIds})Text("另有 ${selected.count{it !in visibleIds}} 项不在当前搜索结果中",
                        fontSize=11.sp,color=mute,modifier=Modifier.padding(start=12.dp,top=3.dp))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(0.dp),verticalAlignment=Alignment.CenterVertically){
                        SourceAction(Icons.Rounded.SelectAll,if(selected.containsAll(allIds))"取消全选" else "全选",Modifier.weight(1f)){
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if(selected.containsAll(allIds))clearSelection() else selection=allIds
                        }
                        SourceAction(Icons.Rounded.FactCheck,"校验",Modifier.weight(1f),
                            enabled=!l.testingSources&&l.ready){showCheck=true}
                        SourceAction(Icons.Rounded.PowerSettingsNew,"启停",Modifier.weight(1f),enabled=mutableSources){showEnable=true}
                        SourceAction(Icons.Rounded.DeleteOutline,"删除",Modifier.weight(1f),enabled=mutableSources,
                            tint=MaterialTheme.colorScheme.error){deleteConfirm=selected}
                    }
                }
            }
        }
    }
    if(showImport)Panel("导入图源",{showImport=false}){
        Text("支持普通 JSON 图源及 .mistplugin 插件。导入时过滤不支持的规则，确认保存后默认启用，不自动校验。",color=mute,fontSize=12.sp,modifier=Modifier.padding(bottom=7.dp))
        Field(l.sourceText,"粘贴图源或插件链接"){l.sourceText=it}
        Row(Modifier.fillMaxWidth().padding(top=6.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Button(onClick={showImport=false;l.prepareSourceImport()},modifier=Modifier.weight(1f),
                enabled=mutableSources&&!l.sourcesSaving&&l.sourceText.isNotBlank()){Text("链接导入")}
            OutlinedButton(onClick={showImport=false;pick.launch(arrayOf("*/*"))},modifier=Modifier.weight(1f),
                enabled=mutableSources&&!l.sourcesSaving){Text("文件导入")}
        }
        ListMenuRow("图源订阅"){showImport=false;showSubscriptions=true}
    }
    if(showSubscriptions)Panel("图源订阅",{showSubscriptions=false}){
        Column(Modifier.verticalScroll(rememberScrollState())){SourceSubscriptionManagement(l)}
    }
    if(showTools)Panel("管理选项",{showTools=false}){
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(4.dp)){
            if(visibleIds.isNotEmpty())ListMenuRow("选择当前搜索结果"){selection=visibleIds;showTools=false}
            if(confirmedFailures.isNotEmpty())ListMenuRow("选择校验失败的图源"){
                selection=confirmedFailures;filter="";showTools=false
            }
            if(health.values.any{it.status in setOf("正常","可用")})
                ListMenuRow("启用校验通过的图源"){if(mutableSources){l.enableHealthySources();showTools=false}}
            ListMenuRow("图源订阅"){showTools=false;showSubscriptions=true}
            ListMenuRow("导出所有图源"){exportIds=null;showTools=false;export.launch("雾漫画源.json")}
            ListMenuRow("导出所选"){exportIds=selected;showTools=false;export.launch("雾漫所选图源.json")}
            ListMenuRow("清空图源",destructive=true){if(mutableSources){showTools=false;deleteConfirm=allIds}}
        }
    }
    if(showEnable)Panel("启停所选图源",{showEnable=false}){
        Text("已选 ${selected.size} 个；仅启用具有受支持功能的图源或插件。",color=mute,fontSize=12.sp)
        Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Button(onClick={l.setSourceEnabled(selected,true);showEnable=false},modifier=Modifier.weight(1f),
                enabled=mutableSources&&selected.any{it in compatibleIds}){Text("启用所选")}
            OutlinedButton(onClick={l.setSourceEnabled(selected,false);showEnable=false},modifier=Modifier.weight(1f),
                enabled=mutableSources){Text("停用所选")}
        }
    }
    if(showCheck)Panel("校验所选图源",{showCheck=false}){
        Text("手动检查 ${selected.size} 个图源。超时、访问限制和无搜索结果不会被视为确认失效。",color=mute,fontSize=12.sp)
        Spacer(Modifier.height(8.dp))
        Field(keyword,"检测关键词（留空自动尝试）"){keyword=it}
        Button(onClick={showCheck=false;detect(providers.filter{it.id in selected})},
            modifier=Modifier.fillMaxWidth().padding(top=8.dp),enabled=!l.testingSources&&selected.isNotEmpty()){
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
    l.previewImportReport?.let{report->
        Panel("导入预览",l::cancelSourceImport){
            Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Hint(l.importSummary)
                val plugins=l.previewSources.count{it["mistPluginId"].isNotBlank()}
                Text("可保存 ${report.accepted.size} 项 · 插件 $plugins 项 · 重复 ${report.duplicateCount} 项",fontSize=13.sp)
                if(report.catalogOnly>0 || report.searchOnly>0)
                    Hint("部分功能：目录 ${report.catalogOnly} 项、搜索/推荐 ${report.searchOnly} 项；无可用画页规则时可打开原网站。")
                if(report.rejected.isNotEmpty()){
                    Text("已过滤 ${report.rejected.size} 项",fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=MaterialTheme.colorScheme.error)
                    report.rejected.take(6).forEach{issue->
                        Text("#${issue.index} ${issue.name.ifBlank{"未知图源"}} · ${issue.format}",fontSize=12.sp,fontWeight=FontWeight.Medium)
                        Text(issue.reason,color=mute,fontSize=12.sp,modifier=Modifier.padding(bottom=3.dp))
                    }
                    if(report.rejected.size>6)Text("另有 ${report.rejected.size-6} 项未显示",color=mute,fontSize=11.sp)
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
private fun SourceAction(icon:androidx.compose.ui.graphics.vector.ImageVector,label:String,modifier:Modifier,
                         enabled:Boolean=true,tint:Color=LocalContentColor.current,action:()->Unit){
    Column(modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled=enabled,role=Role.Button,onClick=action)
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
    selecting:Boolean,checked:Boolean,onTap:()->Unit,onLongPress:()->Unit,interactive:Boolean=true
){
    val condition=sourceCondition(reason,compatible,health)
    val color=conditionColor(condition)
    val plugin=remember(p.rules){MistPluginManifest.ofProvider(p)}
    val shape=RoundedCornerShape(17.dp)
    Row(Modifier.fillMaxWidth().clip(shape)
        .background(if(checked)accent.copy(.13f)else card.copy(.64f))
        .testTag("source-row:${p.id}")
        .combinedClickable(enabled=interactive,role=Role.Button,
            onClickLabel=if(selecting)"切换选择" else "浏览图源",
            onLongClickLabel="选择图源",onClick=onTap,onLongClick=onLongPress)
        .semantics{if(selecting)selected=checked}
        .heightIn(min=61.dp).padding(horizontal=12.dp,vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)){
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(13.dp)).background(accent.copy(.09f)),contentAlignment=Alignment.Center){
            if(selecting)Checkbox(checked=checked,onCheckedChange=null,modifier=Modifier.size(24.dp))
            else Icon(if(plugin!=null)Icons.Rounded.Extension else Icons.Rounded.Language,null,tint=if(p.active)accent else mute,modifier=Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(p.name,fontSize=15.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                Box(Modifier.size(6.dp).clip(RoundedCornerShape(4.dp)).background(color.copy(.8f)))
                val status=if(plugin==null)condition.title else "插件 · ${condition.title}"
                Text(status,color=color,fontSize=11.sp,maxLines=1)
                if(!p.active)Text("· 停用",color=mute,fontSize=11.sp,maxLines=1)
                else if(plugin!=null)Text("· 已启用",color=mute,fontSize=11.sp,maxLines=1)
            }
        }
        if(!selecting)Icon(Icons.Rounded.ChevronRight,null,tint=mute,modifier=Modifier.size(20.dp))
    }
}

@Composable
private fun ListMenuRow(label:String,destructive:Boolean=false,action:()->Unit){
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role=Role.Button,onClick=action)
        .heightIn(min=42.dp).padding(horizontal=6.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
        Text(label,fontSize=14.sp,color=if(destructive)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier=Modifier.weight(1f))
        Icon(Icons.Rounded.ChevronRight,null,tint=mute,modifier=Modifier.size(18.dp))
    }
}

private fun sourceCountLabel(providers:List<Provider>):String {
    val plugins=providers.count{it["mistPluginId"].isNotBlank()}
    return if(plugins==0)"${providers.size} 个图源" else "${providers.size-plugins} 个图源 · $plugins 个插件"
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
    if(manifest!=null)Text("已安装插件 · v${manifest.version}",fontSize=13.sp,fontWeight=FontWeight.Medium)
    else Text("普通图源 · ${p["sourceImportFormat"].ifBlank{"JSON"}}",fontSize=12.sp,color=mute)
    val supported=capabilities.filter{it!=SourceCapability.ACCOUNT}.joinToString(" · "){it.title()}
    Text("支持：${supported.ifBlank{"无"}}",color=mute,fontSize=12.sp)
    if(manifest!=null&&SourceCapability.ACCOUNT in manifest.capabilities)
        Hint("此插件声明账号功能，但当前版本没有可用的授权登录接口。")
    if(SourceCapability.PAGES !in capabilities)
        Hint("不支持原生画页阅读；可通过原网站访问内容。")
}

@Composable
private fun SourceBrowse(l:Library,p:Provider,close:()->Unit,details:()->Unit,open:(Book)->Unit){
    val feeds by produceState<List<DiscoveryFeedRule>>(emptyList(),p.rules){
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
            if(website!=null)ListMenuRow("打开原网站"){
                runCatching{l.host.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(website)).addCategory(Intent.CATEGORY_BROWSABLE))}
                    .onFailure{l.notify("没有可打开网站的浏览器")}
            }
            SourceCapabilities(p)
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
    val plugin=remember(p.rules){MistPluginManifest.ofProvider(p)}
    val discoveryRecords=l.discoveryDiagnostics[p.id].orEmpty()
    val warnings by produceState<List<String>>(emptyList(),p.rules,diagnostics){
        value=if(diagnostics)withContext(Dispatchers.IO){runCatching{p.compatibilityWarnings}.getOrDefault(emptyList())}else emptyList()
    }
    val draftProvider=p.copy(rules=p.rules+drafts+("bookSourceGroup" to group))
    Panel("规则与诊断",close){
        Column(Modifier.heightIn(max=570.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text(condition.title,color=conditionColor(condition),fontSize=14.sp,fontWeight=FontWeight.SemiBold)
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
                health?.let{Hint("${it.detail} · ${it.ms} ms")}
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
            ListMenuRow(if(plugin!=null)"卸载此插件" else "删除此图源",destructive=true){if(!l.importing)onDelete()}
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
