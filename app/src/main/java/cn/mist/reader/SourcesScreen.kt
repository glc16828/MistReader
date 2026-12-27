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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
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
import kotlinx.coroutines.Dispatchers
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

/** Source management remains a compact list. Checking and destructive actions are always manual. */
@Composable
fun Sources(l: Library) {
    if (LocalNavigationPreview.current) {
        SourcesPreview(l)
        return
    }
    val providers = l.providers
    val reasons = l.sourceReasons
    val health = l.sourceInfo
    val allIds = remember(providers) { providers.map { it.id }.toSet() }
    val compatibleIds = remember(providers, reasons) {
        providers.filter { reasons.containsKey(it.id) && reasons[it.id] == null }.map { it.id }.toSet()
    }
    val nativePendingIds = remember(reasons,allIds) { reasons.filterValues { it!=null }.keys.intersect(allIds) }
    val confirmedFailures = remember(health,compatibleIds) {
        health.filterValues { it.status=="失败" || it.status=="检测失败" }.keys.intersect(compatibleIds)
    }
    val enabledCount = remember(providers) { providers.count { it.active } }
    var filter by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableIntStateOf(0) }
    var order by rememberSaveable { mutableIntStateOf(0) }
    var keyword by rememberSaveable { mutableStateOf("") }
    var manualSelection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var detailId by remember { mutableStateOf<String?>(null) }
    var deleteConfirm by remember { mutableStateOf<Set<String>?>(null) }
    var showTools by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var fallbackMenu by remember { mutableStateOf<List<GlassMenuAction>?>(null) }
    var fallbackTitle by remember { mutableStateOf("") }
    var exportIds by remember { mutableStateOf<Set<String>?>(null) }
    val glassMenu=LocalGlassMenu.current
    var menuAnchor by remember { mutableStateOf(Rect.Zero) }
    var filterAnchor by remember { mutableStateOf(Rect.Zero) }

    val selected=remember(manualSelection,allIds){manualSelection.intersect(allIds)}
    val selecting=selected.isNotEmpty()
    val view=remember(providers,nativePendingIds,confirmedFailures,filter,category,order,health) {
        (when(category) {
            1 -> providers.filter{it.active}
            2 -> providers.filter{it.id in nativePendingIds}
            3 -> providers.filter{it.id in confirmedFailures}
            else -> providers
        }).filter {
            "${it.name} ${it.host} ${it["bookSourceGroup"]}".contains(filter.trim(),true)
        }.let{list->
            when(order){
                1->list.sortedBy{natural(it.name)}
                2->list.sortedBy{it["bookSourceGroup"]+"-"+natural(it.name)}
                3->list.sortedBy{health[it.id]?.ms?.takeIf{ms->ms>0}?:Long.MAX_VALUE}
                else->list
            }
        }
    }
    val visibleIds=remember(view){view.map{it.id}.toSet()}
    val mutableSources=!l.importing&&l.ready
    val filterLabels=listOf("全部","已启用","待适配","检测失败")
    fun clearSelection(){manualSelection=emptySet()}
    fun selectOnly(ids:Set<String>){manualSelection=ids}
    fun toggleSelection(id:String){manualSelection=if(id in selected)manualSelection-id else manualSelection+id}
    fun detect(items:List<Provider>){if(items.isNotEmpty()&&!l.testingSources)l.testSources(items,keyword)}
    fun exitPage(){if(selecting)clearSelection()else l.back()}
    fun openMenu(anchor:Rect,title:String,actions:List<GlassMenuAction>){
        if(glassMenu!=null&&anchor.width>0f&&anchor.height>0f)glassMenu.show(anchor,title,actions)
        else{fallbackTitle=title;fallbackMenu=actions}
    }
    fun managementActions():List<GlassMenuAction> = buildList {
        if(l.testingSources)add(GlassMenuAction("停止检测",Icons.Rounded.Stop){l.cancelSourceTests()})
        else if(visibleIds.isNotEmpty()||selecting)add(GlassMenuAction(
            if(selecting)"检测所选" else "检测当前列表",Icons.Rounded.FactCheck){
            detect(if(selecting)providers.filter{it.id in selected}else view)
        })
        if(visibleIds.isNotEmpty())add(GlassMenuAction("选择当前列表",Icons.Rounded.Checklist){selectOnly(visibleIds)})
        if(allIds.isNotEmpty())add(GlassMenuAction("选择全部图源",Icons.Rounded.SelectAll){selectOnly(allIds)})
        if(confirmedFailures.isNotEmpty())add(GlassMenuAction("选择检测失败",Icons.Rounded.ErrorOutline){
            category=3;filter="";selectOnly(confirmedFailures)
        })
        if(selecting)add(GlassMenuAction("取消选择",Icons.Rounded.Close){clearSelection()})
        add(GlassMenuAction("更多管理选项",Icons.Rounded.Tune){showTools=true})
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
    BackHandler(enabled=selecting&&l.screen==Screen.Sources&&!showImport&&!showTools&&fallbackMenu==null&&
        glassMenu?.entry==null&&detailId==null&&deleteConfirm==null&&l.previewSources.isEmpty()){clearSelection()}

    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(start=9.dp,end=10.dp,top=3.dp,bottom=2.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(2.dp)){
            Tool(if(selecting)Icons.Rounded.Close else Icons.Rounded.ArrowBack,
                if(selecting)"退出选择" else "返回",action=::exitPage)
            Text(if(selecting)"已选 ${selected.size} 个图源" else "图源",
                Modifier.weight(1f),fontSize=if(selecting)18.sp else 22.sp,fontWeight=FontWeight.SemiBold,
                maxLines=1,overflow=TextOverflow.Ellipsis)
            if(!selecting&&providers.isNotEmpty())Text("${providers.size} · 启用 $enabledCount",
                color=mute,fontSize=11.sp,maxLines=1,modifier=Modifier.padding(end=4.dp))
            if(!selecting)Tool(Icons.Rounded.Add,"导入图源"){showImport=true}
            Box(Modifier.onGloballyPositioned{menuAnchor=it.boundsInRoot()}){
                Tool(Icons.Rounded.MoreVert,"图源管理菜单"){
                    openMenu(menuAnchor,"图源管理",managementActions())
                }
            }
        }
        if(providers.isNotEmpty()){
            Row(Modifier.fillMaxWidth().padding(horizontal=15.dp,vertical=4.dp),
                horizontalArrangement=Arrangement.spacedBy(7.dp),verticalAlignment=Alignment.CenterVertically){
                SourceSearchField(filter,Modifier.weight(1f)){filter=it}
                val activeCategory=category.coerceIn(filterLabels.indices)
                val filterName=filterLabels[activeCategory]
                Box(Modifier.onGloballyPositioned{filterAnchor=it.boundsInRoot()}){
                    val shape=RoundedCornerShape(13.dp)
                    Row(Modifier.height(42.dp).clip(shape).background(card.copy(.85f))
                        .clickable(role=Role.Button){
                            val names=listOf("全部图源","已启用","原生待适配","检测失败")
                            openMenu(filterAnchor,"筛选图源",names.mapIndexed{i,name->
                                GlassMenuAction(name,if(i==activeCategory)Icons.Rounded.Check else Icons.Rounded.FilterList){category=i}
                            })
                        }.semantics{contentDescription="筛选图源";stateDescription=filterName}.padding(horizontal=11.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
                        Text(filterName,fontSize=12.sp,color=if(activeCategory==0)mute else accent,maxLines=1)
                        Icon(Icons.Rounded.ArrowDropDown,null,modifier=Modifier.size(17.dp),tint=mute)
                    }
                }
            }
        }
        if(l.importing||l.sourcesSaving||l.testingSources){
            Column(Modifier.fillMaxWidth().padding(horizontal=17.dp,vertical=3.dp)){
                if(l.testingSources){
                    LinearProgressIndicator(progress={(l.sourceTestDone.toFloat()/l.sourceTestTotal.coerceAtLeast(1)).coerceIn(0f,1f)},
                        modifier=Modifier.fillMaxWidth().height(2.dp))
                    Row(Modifier.heightIn(min=30.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("手动检测 ${l.sourceTestDone} / ${l.sourceTestTotal}",color=mute,fontSize=11.sp,modifier=Modifier.weight(1f))
                        TextButton(onClick=l::cancelSourceTests,contentPadding=PaddingValues(horizontal=6.dp)){Text("停止检测",fontSize=12.sp)}
                    }
                }else LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        }

        if(providers.isEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth().padding(26.dp),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Icon(Icons.Rounded.Layers,null,tint=accent,modifier=Modifier.size(38.dp))
                    Text("还没有图源",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
                    Text("导入链接或 JSON 文件后即可搜索漫画。",color=mute,fontSize=13.sp)
                    Button(onClick={showImport=true},enabled=mutableSources&&!l.sourcesSaving){
                        Icon(Icons.Rounded.Add,null,Modifier.size(18.dp));Spacer(Modifier.width(4.dp));Text("导入图源")
                    }
                }
            }
        }else if(view.isEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text("没有符合条件的图源",color=mute)
                    TextButton(onClick={category=0;filter=""}){Text("清除筛选")}
                }
            }
        }else{
            Glass(Modifier.weight(1f).fillMaxWidth().padding(horizontal=14.dp,vertical=4.dp),
                radius=19.dp,panel=true){
                LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(vertical=2.dp)){
                    itemsIndexed(view,key={_,p->p.id}){index,p->
                        SourceListRow(p,reasons[p.id],health[p.id],p.id in compatibleIds,
                            selecting,p.id in selected,mutableSources,
                            onTap={if(selecting)toggleSelection(p.id)else detailId=p.id},
                            onLongPress={toggleSelection(p.id)},onToggle={l.setSourceEnabled(setOf(p.id),it)})
                        if(index<view.lastIndex)HorizontalDivider(
                            Modifier.padding(start=if(selecting)48.dp else 13.dp,end=13.dp),
                            color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.35f))
                    }
                }
            }
        }
        if(selecting){
            Glass(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=5.dp),radius=19.dp,lifted=true){
                Column(Modifier.fillMaxWidth().padding(horizontal=5.dp,vertical=3.dp)){
                    if(selected.any{it !in visibleIds})Text("另有 ${selected.count{it !in visibleIds}} 项不在当前列表中",
                        fontSize=10.sp,color=mute,modifier=Modifier.padding(start=8.dp,top=4.dp))
                    Row(horizontalArrangement=Arrangement.spacedBy(2.dp),verticalAlignment=Alignment.CenterVertically){
                        TextButton(modifier=Modifier.weight(1f),onClick={l.setSourceEnabled(selected,true)},
                            enabled=mutableSources&&selected.any{it in compatibleIds}){Text("启用所选",maxLines=1)}
                        TextButton(modifier=Modifier.weight(1f),onClick={l.setSourceEnabled(selected,false)},
                            enabled=mutableSources){Text("停用所选",maxLines=1)}
                        TextButton(modifier=Modifier.weight(1f),onClick={deleteConfirm=selected},enabled=mutableSources,
                            colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)){
                            Text("删除所选",maxLines=1)
                        }
                    }
                }
            }
        }else Spacer(Modifier.height(5.dp))
    }

    fallbackMenu?.let{actions->
        Panel(fallbackTitle,{fallbackMenu=null}){
            Column(Modifier.verticalScroll(rememberScrollState())){
                actions.forEach{action->ListMenuRow(action.label){fallbackMenu=null;action.run()}}
            }
        }
    }
    if(showImport)Panel("导入图源",{showImport=false}){
        Text("兼容图源默认启用；只保存规则，不自动检测。",color=mute,fontSize=12.sp,modifier=Modifier.padding(bottom=7.dp))
        Field(l.sourceText,"粘贴图源链接"){l.sourceText=it}
        Row(Modifier.fillMaxWidth().padding(top=6.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Button(onClick={showImport=false;l.prepareSourceImport()},modifier=Modifier.weight(1f),
                enabled=mutableSources&&!l.sourcesSaving&&l.sourceText.isNotBlank()){Text("链接导入")}
            OutlinedButton(onClick={showImport=false;pick.launch(arrayOf("*/*"))},modifier=Modifier.weight(1f),
                enabled=mutableSources&&!l.sourcesSaving){Text("文件导入")}
        }
    }
    if(showTools)Panel("管理选项",{showTools=false}){
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Small("排序")
            Filters(listOf("导入顺序","名称","分组","检测用时"),order){order=it}
            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(.45f))
            Field(keyword,"检测关键词（留空自动尝试）"){keyword=it}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TextButton(onClick={detect(providers);showTools=false},modifier=Modifier.weight(1f),
                    enabled=!l.testingSources&&providers.isNotEmpty()){Text("检测全部")}
                TextButton(onClick={detect(providers.filter{it.id in selected});showTools=false},modifier=Modifier.weight(1f),
                    enabled=!l.testingSources&&selecting){Text("检测所选")}
            }
            if(health.values.any{it.status=="正常"||it.status=="可用"})
                ListMenuRow("启用检测可用的图源"){if(mutableSources){l.enableHealthySources();showTools=false}}
            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(.45f))
            if(providers.isNotEmpty())ListMenuRow("导出全部"){
                exportIds=null;showTools=false;export.launch("雾漫画源.json")
            }
            if(selecting)ListMenuRow("导出所选"){
                exportIds=selected;showTools=false;export.launch("雾漫所选图源.json")
            }
            ListMenuRow("去搜索漫画"){showTools=false;clearSelection();l.go(Screen.Search)}
            if(mutableSources&&allIds.isNotEmpty())ListMenuRow("清空图源",destructive=true){showTools=false;deleteConfirm=allIds}
        }
    }
    deleteConfirm?.let{ids->
        val removing=ids.intersect(allIds)
        AlertDialog(onDismissRequest={deleteConfirm=null},containerColor=card,
            title={Text("删除 ${removing.size} 个图源？")},
            text={Text("仅移除图源规则，已缓存或下载的章节及阅读记录将保留。")},
            confirmButton={
                TextButton(onClick={
                    l.deleteSources(removing);manualSelection=manualSelection-removing;deleteConfirm=null;detailId=null
                },enabled=removing.isNotEmpty()&&mutableSources){Text("确认删除",color=MaterialTheme.colorScheme.error)}
            },dismissButton={TextButton(onClick={deleteConfirm=null}){Text("取消")}})
    }
    if(l.previewSources.isNotEmpty())Panel("导入图源预览",l::cancelSourceImport){
        Hint(l.importSummary)
        Text("原生待适配不代表网站失效。保存后可自行检测图源。",
            color=mute,fontSize=12.sp,modifier=Modifier.padding(bottom=8.dp))
        Button(onClick=l::confirmSourceImport,enabled=!l.importing&&!l.sourcesSaving,modifier=Modifier.fillMaxWidth()){Text("保存")}
        Link("取消"){l.cancelSourceImport()}
    }
    providers.find{it.id==detailId}?.let{p->
        SourceDetail(l,p,{detailId=null},onTest={detect(listOf(p))},onDelete={detailId=null;deleteConfirm=setOf(p.id)})
    }
}

@Composable
private fun SourceSearchField(value:String,modifier:Modifier=Modifier,changed:(String)->Unit){
    val focus=LocalFocusManager.current
    val textColor=MaterialTheme.colorScheme.onSurface
    BasicTextField(value,changed,modifier=modifier.height(42.dp).clip(RoundedCornerShape(13.dp))
        .background(card.copy(.85f)),singleLine=true,
        textStyle=TextStyle(color=textColor,fontSize=13.sp),cursorBrush=SolidColor(accent),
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
                    Icon(Icons.Rounded.Close,"清除筛选",tint=mute,modifier=Modifier.size(17.dp))
                }
            }
        })
}

@Composable
private fun SourceListRow(
    p:Provider,reason:String?,health:SourceHealth?,compatible:Boolean,
    selecting:Boolean,checked:Boolean,mutableSources:Boolean,
    onTap:()->Unit,onLongPress:()->Unit,onToggle:(Boolean)->Unit,interactive:Boolean=true
){
    val condition=sourceCondition(reason,compatible,health)
    val color=conditionColor(condition)
    Row(Modifier.fillMaxWidth().background(if(checked)accent.copy(.09f)else Color.Transparent)
        .testTag("source-row:${p.id}")
        .combinedClickable(enabled=interactive,role=Role.Button,
            onClickLabel=if(selecting)"切换选择" else "管理图源",
            onLongClickLabel="选择图源",onClick=onTap,onLongClick=onLongPress)
        .semantics{if(selecting)selected=checked}
        .heightIn(min=56.dp).padding(horizontal=13.dp,vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
        if(selecting)Checkbox(checked=checked,onCheckedChange=null,modifier=Modifier.size(24.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(p.name,fontSize=14.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.Ellipsis)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                Box(Modifier.size(5.dp).clip(RoundedCornerShape(3.dp)).background(color.copy(.8f)))
                Text(condition.title,color=color,fontSize=11.sp,maxLines=1)
                val group=p["bookSourceGroup"].trim()
                if(group.isNotEmpty())Text("· $group",color=mute,fontSize=10.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        if(!selecting)LiquidSwitch(p.active,onToggle,enabled=compatible&&mutableSources,interactive=interactive)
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

@Composable
private fun SourceDetail(l:Library,p:Provider,close:()->Unit,onTest:()->Unit,onDelete:()->Unit){
    var diagnostics by remember(p.id){mutableStateOf(false)}
    var edit by remember(p.id){mutableStateOf(false)}
    var group by remember(p.id){mutableStateOf(p["bookSourceGroup"])}
    var ruleKey by remember(p.id){mutableIntStateOf(0)}
    val keys=listOf("ruleSearchList","ruleSearchName","ruleSearchNoteUrl","ruleChapterList","ruleContentUrl","ruleBookContent")
    var drafts by remember(p.id){mutableStateOf(keys.associateWith{p[it]})}
    val compatible=l.sourceReasons.containsKey(p.id)&&l.sourceReasons[p.id]==null
    val reason=l.sourceReasons[p.id]
    val health=l.sourceInfo[p.id]
    val condition=sourceCondition(reason,compatible,health)
    val warnings by produceState<List<String>>(emptyList(),p.rules,diagnostics){
        value=if(diagnostics)withContext(Dispatchers.IO){runCatching{p.compatibilityWarnings}.getOrDefault(emptyList())}else emptyList()
    }
    Panel(p.name,close){
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(5.dp)){
            Text(condition.title,color=conditionColor(condition),fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            Text(p.host,color=mute,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(condition==SourceCondition.NativePending)Text("当前原生解析器不支持此规则，不代表网站已失效。",
                color=mute,fontSize=12.sp)
            if(compatible)TextButton(onClick=onTest,enabled=!l.testingSources){Text("手动检测图源")}
            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(.4f))
            ListMenuRow(if(diagnostics)"收起诊断详情" else "诊断详情"){diagnostics=!diagnostics}
            if(diagnostics){
                reason?.let{Hint(it)}
                health?.let{Hint("${it.detail} · ${it.ms} ms")}
                if(reason==null&&health==null)Hint("暂无检测记录")
                if(warnings.isNotEmpty())Hint(warnings.joinToString("；",prefix="部分规则被忽略："))
            }
            ListMenuRow(if(edit)"收起高级编辑" else "高级编辑"){edit=!edit}
            if(edit){
                Field(group,"图源分组"){group=it}
                Filters(listOf("搜索列表","标题","链接","章节","章节链接","图片"),ruleKey){ruleKey=it}
                val key=keys[ruleKey]
                OutlinedTextField(drafts[key].orEmpty(),{drafts=drafts+(key to it)},
                    modifier=Modifier.fillMaxWidth(),label={Text(key)},minLines=3,maxLines=6,shape=rounded)
                Button(onClick={
                    val updated=p.copy(rules=p.rules+drafts+("bookSourceGroup" to group))
                    l.persistSources(l.providers.map{if(it.id==p.id)updated else it});edit=false;close()
                },enabled=!l.importing,modifier=Modifier.fillMaxWidth()){Text("保存规则")}
            }
            ListMenuRow("删除此图源",destructive=true){if(!l.importing)onDelete()}
        }
    }
}

/** Read-only predictive-back underlay, without launchers, modal panels, checks or back handlers. */
@Composable
private fun SourcesPreview(l:Library){
    val providers=l.providers
    Column(Modifier.fillMaxSize().padding(horizontal=14.dp,vertical=7.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
        Row(Modifier.fillMaxWidth().height(44.dp),verticalAlignment=Alignment.CenterVertically){
            Icon(Icons.Rounded.ArrowBack,null,tint=mute,modifier=Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text("图源",fontSize=22.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
            Text("${providers.size} · 启用 ${providers.count{it.active}}",color=mute,fontSize=11.sp)
        }
        if(providers.isNotEmpty())Glass(Modifier.weight(1f).fillMaxWidth(),radius=19.dp,panel=true){
            LazyColumn(Modifier.fillMaxSize()){
                items(providers,key={it.id}){p->
                    SourceListRow(p,l.sourceReasons[p.id],l.sourceInfo[p.id],
                        l.sourceReasons.containsKey(p.id)&&l.sourceReasons[p.id]==null,
                        false,false,false,{},{},{},interactive=false)
                }
            }
        }else Text("还没有图源",color=mute)
    }
}
