@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs

@Composable
internal fun CacheManagementScreen50(l:Library){
    Column(Modifier.fillMaxSize()){
        Row(inset.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Bubble(Icons.Rounded.ArrowBack,"返回"){l.back()}
            Column(Modifier.weight(1f)){
                Text("缓存章节",fontSize=24.sp,fontWeight=FontWeight.Bold)
                Text(l.current.title,color=mute,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            Bubble(Icons.Rounded.FolderOpen,"全部缓存"){l.go(Screen.Downloads)}
        }
        ChapterCacheContent50(l,Modifier.weight(1f).fillMaxWidth().padding(horizontal=16.dp))
    }
}

/** Both the full page and reader panel use the same chapter keys, range selection,
 * pull-down reveal and explicit queue actions. The only nested gesture consumer
 * is a long-press drag; normal vertical scroll is never repurposed as selection. */
@Composable
internal fun ChapterCacheContent50(l:Library,modifier:Modifier=Modifier){
    val book=l.current
    val chapters=l.chapters
    val keys=remember(chapters){chapters.map(::chapterKey)}
    val saved=remember(book,l.saved){l.saved.filter{sameOwnedBook(it.book,book)}.associateBy{chapterKey(it.chapter)}}
    val queued=remember(book,l.queue){l.queue.filter{sameOwnedBook(it.book,book)}.associateBy{chapterKey(it.chapter)}}
    val integrity=l.cacheIntegrity501
    val confirmed=saved.keys.filterTo(mutableSetOf()){saved[it]?.folder?.let{folder->integrity[folder]}==true}
    val damaged=saved.keys.filterTo(mutableSetOf()){saved[it]?.folder?.let{folder->integrity[folder]}==false}
    var checkRevision by remember(book.id){mutableIntStateOf(0)}
    var checking by remember(book.id){mutableStateOf(false)}
    var checkedRevision by remember(book.id){mutableIntStateOf(-1)}
    LaunchedEffect(saved,checkRevision){
        checking=true
        try{
            l.checkCacheRecords501(saved.values.toList(),all=checkedRevision!=checkRevision)
            checkedRevision=checkRevision
        }finally{checking=false}
    }
    var searching by rememberSaveable(book.id){mutableStateOf(false)}
    var term by rememberSaveable(book.id){mutableStateOf("")}
    var selected by remember(book.id){mutableStateOf(emptySet<String>())}
    var showMore by remember(book.id){mutableStateOf(false)}
    var deleteKeys by remember(book.id){mutableStateOf<Set<String>?>(null)}
    val display=remember(chapters,term){chapters.indices.filter{chapters[it].name.contains(term.trim(),ignoreCase=true)}}
    val visibleKeys=remember(display,keys){display.map{keys[it]}}
    val visibleSet=remember(visibleKeys){visibleKeys.toSet()}
    val selectedVisible=selected.intersect(visibleSet)
    val savedSelected=selectedVisible.intersect(saved.keys+queued.keys)
    val playingFolders=remember(l.pages){l.pages.asSequence().filter{it.startsWith("/local/")}
        .map{it.removePrefix("/local/").substringBefore('/')}.toSet()}
    val currentCachePlaying=l.screen==Screen.Reader&&savedSelected.any{key->saved[key]?.folder in playingFolders}
    val canCache=!l.cacheMutationBusy501&&book.sid.isNotBlank()&&l.providers.any{it.id==book.sid&&it.active&&it.readUsable}
    val toCache=selectedVisible.filterTo(mutableSetOf()){it !in confirmed && (queued[it]==null || queued[it]?.status in setOf("失败","已暂停"))}
    val state=rememberLazyListState()
    val focus=LocalFocusManager.current
    val revealThreshold=with(LocalDensity.current){44.dp.toPx()}
    val edge=with(LocalDensity.current){42.dp.toPx()}
    val step=with(LocalDensity.current){9.dp.toPx()}
    var dragY by remember { mutableStateOf<Float?>(null) }
    var dragHeight by remember { mutableIntStateOf(0) }
    var anchor by remember { mutableStateOf<String?>(null) }
    var baseline by remember { mutableStateOf(emptySet<String>()) }
    var addRange by remember { mutableStateOf(true) }
    val latestKeys by rememberUpdatedState(visibleKeys)
    val latestSelected by rememberUpdatedState(selectedVisible)
    val latestSearching by rememberUpdatedState(searching)
    val latestDrag by rememberUpdatedState(dragY)
    fun updateDrag(y:Float){
        val key=state.layoutInfo.visibleItemsInfo.firstOrNull{y>=it.offset&&y<it.offset+it.size}?.key as? String
        val start=anchor?:return
        if(key!=null)selected=cacheSelectRange50(latestKeys,start,key,baseline,addRange)
    }
    fun finishDrag(){dragY=null;anchor=null}
    val reveal=remember(state,revealThreshold){
        object:NestedScrollConnection{
            var amount=0f
            override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset{
                if(source!=NestedScrollSource.UserInput||latestSearching||latestDrag!=null||
                    state.canScrollBackward||available.y<=0f||abs(available.x)>abs(available.y)){
                    amount=0f;return Offset.Zero
                }
                amount+=available.y
                if(amount>=revealThreshold){searching=true;amount=0f}
                return Offset.Zero
            }
            override suspend fun onPreFling(available:Velocity):Velocity{amount=0f;return Velocity.Zero}
        }
    }
    LaunchedEffect(visibleSet){selected=selected.intersect(visibleSet)}
    LaunchedEffect(term){if(display.isNotEmpty())state.scrollToItem(0)}
    // Enable continuous selection over a long directory: only the active long
    // press owns this bounded, cancellable edge scroll.
    LaunchedEffect(dragY!=null,edge,step){
        while(isActive&&dragY!=null){
            val y=dragY?:break
            val amount=when{y<edge && state.canScrollBackward -> -step
                y>dragHeight-edge && state.canScrollForward -> step
                else -> 0f}
            if(amount!=0f){
                state.scrollBy(amount)
                updateDrag(y.coerceIn(1f,(dragHeight-1).coerceAtLeast(1).toFloat()))
            }
            delay(16)
        }
    }
    fun toggle(key:String){
        if(key in visibleSet){
            haptic(l,MistHaptic.Confirm)
            selected=if(key in selectedVisible)selectedVisible-key else selectedVisible+key
        }
    }
    fun requestCache(){
        val newIndices=display.filter{keys[it] in toCache&&keys[it] !in queued}
        val retryIds=toCache.mapNotNull{queued[it]?.id}
        if(newIndices.isNotEmpty())l.download(newIndices)
        if(retryIds.isNotEmpty())l.retryDownloads50(retryIds.toSet())
        selected=emptySet()
    }
    BackHandler(enabled=l.screen==Screen.Cache&&!showMore&&deleteKeys==null&&(searching||selectedVisible.isNotEmpty())){
        if(selectedVisible.isNotEmpty())selected=emptySet()
        else {searching=false;term="";focus.clearFocus()}
    }
    Column(modifier.fillMaxWidth().testTag("chapter-cache-content"),verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row(Modifier.fillMaxWidth().heightIn(min=36.dp),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("${chapters.size} 话 · 已缓存 ${confirmed.size} 话"+(if(damaged.isNotEmpty())" · 待修复 ${damaged.size}" else ""),
                    fontWeight=FontWeight.Medium,fontSize=13.sp)
                if(checking)Text("正在检查缓存…",fontSize=11.sp,color=mute)
                if(selectedVisible.isNotEmpty())Text("已选 ${selectedVisible.size} 话",color=mute,fontSize=11.sp)
            }
            if(queued.isNotEmpty())TextButton(onClick={
                haptic(l)
                if(queued.values.any{it.status in setOf("下载中","等待")})l.pauseDownloads() else l.resumeDownloads()
            }){Text(if(queued.values.any{it.status in setOf("下载中","等待")})"暂停" else "继续",fontSize=12.sp)}
            Tool(if(searching)Icons.Rounded.Close else Icons.Rounded.Search,
                if(searching)"收起搜索" else "搜索章节"){
                searching=!searching;if(!searching){term="";focus.clearFocus()}
            }
        }
        if(searching)Field(term,"搜索章节",Modifier.testTag("cache-search")){term=it.take(160)}
        if(display.isEmpty()){
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                Text(if(l.busy)"正在加载章节…" else "没有可显示的章节",color=mute,fontSize=13.sp)
            }
        }else LazyColumn(
            Modifier.weight(1f).fillMaxWidth().testTag("cache-chapter-list").nestedScroll(reveal)
                .pointerInput(book.id,state){
                    detectDragGesturesAfterLongPress(
                        onDragStart={point->
                            val key=state.layoutInfo.visibleItemsInfo.firstOrNull{
                                point.y>=it.offset&&point.y<it.offset+it.size
                            }?.key as? String
                            if(key!=null && key in latestKeys){
                                anchor=key;baseline=latestSelected;addRange=key !in baseline
                                dragHeight=size.height;dragY=point.y
                                selected=cacheSelectRange50(latestKeys,key,key,baseline,addRange)
                                haptic(l,MistHaptic.Confirm)
                            }
                        },
                        onDragEnd={finishDrag()},
                        onDragCancel={finishDrag()},
                        onDrag={change,_->if(anchor!=null){
                            change.consume();dragY=change.position.y;updateDrag(change.position.y)
                        }}
                    )
                },
            state=state,
            verticalArrangement=Arrangement.spacedBy(4.dp)
        ){
            items(display,key={keys[it]}){index->
                val chapter=chapters[index]
                val key=keys[index]
                val itemSaved=key in confirmed
                val itemDamaged=key in damaged
                val stored=saved[key]
                val task=queued[key]
                val chosen=key in selectedVisible
                val ink=if(itemSaved)mute else LocalContentColor.current
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(if(chosen)accent.copy(.13f)else Color.Transparent)
                    .clickable(role=Role.Checkbox){toggle(key)}
                    .semantics{this.selected=chosen;onLongClick("选择连续章节"){toggle(key);true}}
                    .testTag("cache-row-$index").padding(horizontal=8.dp,vertical=10.dp),
                    horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                    Icon(if(chosen)Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        if(chosen) "已选择" else "未选择",tint=if(chosen)accent else mute,modifier=Modifier.size(20.dp))
                    Column(Modifier.weight(1f)){
                        Text(chapter.name,color=ink,fontSize=14.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(itemDamaged)Text("缓存不完整",fontSize=11.sp,color=MaterialTheme.colorScheme.error)
                        else if(stored!=null&&!itemSaved)Text("待检查缓存",fontSize=11.sp,color=mute)
                        if(task!=null){
                            Text(cacheStatus50(task.status)+(if(task.total>0) " · ${task.completed}/${task.total} 页" else ""),
                                fontSize=11.sp,color=if(task.status=="失败")MaterialTheme.colorScheme.error else mute)
                            if(task.total>0)LinearProgressIndicator(progress={
                                (task.completed.toFloat()/task.total).coerceIn(0f,1f)
                            },modifier=Modifier.fillMaxWidth().padding(top=4.dp).height(2.dp))
                            if(task.error.isNotBlank())Text(task.error.replace("下载","缓存"),fontSize=11.sp,color=mute,
                                maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                    }
                    if(itemSaved)Icon(Icons.Rounded.OfflinePin,"已缓存",tint=mute,modifier=Modifier.size(19.dp))
                    else if(itemDamaged&&task==null&&stored!=null)TextButton(onClick={l.repairCachedChapter501(stored)},enabled=canCache){
                        Text("修复本话",fontSize=11.sp,maxLines=1)
                    }
                    else if(task?.status in setOf("失败","已暂停"))IconButton(onClick={
                        if(task!=null)l.retryDownloads50(setOf(task.id))
                    },modifier=Modifier.size(36.dp)){
                        Icon(Icons.Rounded.Refresh,"重试缓存",tint=accent,modifier=Modifier.size(20.dp))
                    }
                }
            }
        }
        Surface(shape=RoundedCornerShape(22.dp),color=MaterialTheme.colorScheme.surfaceVariant.copy(.56f)){
            Row(Modifier.fillMaxWidth().padding(2.dp),horizontalArrangement=Arrangement.spacedBy(1.dp)){
                val all=visibleSet.isNotEmpty()&&visibleSet.all(selectedVisible::contains)
                CacheAction50(if(all)Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    if(all)"取消全选" else "全选",Modifier.weight(1f),visibleSet.isNotEmpty()){
                    haptic(l,MistHaptic.Confirm);selected=if(all)emptySet()else visibleSet
                }
                CacheAction50(Icons.Rounded.SwapHoriz,"反选",Modifier.weight(1f),visibleSet.isNotEmpty()){
                    haptic(l,MistHaptic.Confirm);selected=visibleSet-selectedVisible
                }
                CacheAction50(Icons.Rounded.Download,"缓存",Modifier.weight(1f),canCache&&toCache.isNotEmpty()){
                    haptic(l,MistHaptic.Confirm);requestCache()
                }
                CacheAction50(Icons.Rounded.MoreHoriz,"更多",Modifier.weight(1f),visibleSet.isNotEmpty()){
                    haptic(l);showMore=true
                }
            }
        }
    }
    if(showMore)Panel("缓存操作",{showMore=false},centered=true){
        TextButton(onClick={selected=visibleSet.intersect(confirmed);showMore=false},
            modifier=Modifier.fillMaxWidth(),enabled=visibleSet.any(confirmed::contains)){Text("选择已缓存")}
        TextButton(onClick={selected=visibleSet-confirmed;showMore=false},
            modifier=Modifier.fillMaxWidth(),enabled=visibleSet.any{it !in confirmed}){Text("选择未缓存")}
        TextButton(onClick={checkRevision++;showMore=false},modifier=Modifier.fillMaxWidth(),
            enabled=saved.isNotEmpty()&&!checking){Text("检查缓存")}
        TextButton(onClick={deleteKeys=savedSelected;showMore=false},
            modifier=Modifier.fillMaxWidth(),enabled=savedSelected.isNotEmpty()&&!currentCachePlaying&&!l.cacheMutationBusy501){
            Text("清除缓存",color=if(currentCachePlaying)mute else MaterialTheme.colorScheme.error)
        }
        if(currentCachePlaying)Text("正在阅读的缓存请退出阅读器后清理。",fontSize=11.sp,color=mute)
    }
    deleteKeys?.let{removing->
        Panel("清除所选缓存？",{deleteKeys=null},centered=true,showClose=false,footer={
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(onClick={deleteKeys=null},modifier=Modifier.weight(1f)){Text("取消")}
                Button(onClick={
                    l.clearBookCaches(listOf(book),removing)
                    selected=selected-removing;deleteKeys=null
                },modifier=Modifier.weight(1f),colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error)){
                    Text("清除")
                }
            }
        }){
            Text("将移除所选 ${removing.size} 话的离线缓存及关联缓存任务，不影响阅读进度、本地导入和临时图片缓存。",
                fontSize=13.sp,color=mute)
        }
    }
}

@Composable
private fun CacheAction50(icon:ImageVector,label:String,modifier:Modifier,enabled:Boolean,action:()->Unit){
    val ink=if(enabled)LocalContentColor.current else mute.copy(.6f)
    Column(modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled=enabled,role=Role.Button,onClick=action)
        .padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)){
        Icon(icon,null,tint=ink,modifier=Modifier.size(21.dp))
        Text(label,fontSize=11.sp,maxLines=1,color=ink,overflow=TextOverflow.Ellipsis)
    }
}
