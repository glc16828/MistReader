@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

/** Details serve discovery and navigation; progress and downloads remain a
 * quiet visual property of each chapter, not a permanent filter toolbar. */
@Composable
fun Detail(l:Library){
    val b=l.current
    val favorite=l.shelf.any{sameOwnedBook(it,b)}
    val history=l.readingSpotFor(b)
    val read=l.bookMeta[b.id]?.read.orEmpty()
    val chapters=l.chapters
    val downloads=remember(l.saved,b.id,b.sid){l.saved.asSequence().filter{sameOwnedBook(it.book,b)}.map{chapterKey(it.chapter)}.toSet()}
    val currentKey=history?.chapter?.let(::chapterKey)
    val view=LocalView.current
    fun feedback(long:Boolean=false){if(l.touch)view.performHapticFeedback(
        if(long)android.view.HapticFeedbackConstants.LONG_PRESS else android.view.HapticFeedbackConstants.CLOCK_TICK)}
    var reverse by rememberSaveable(b.id){mutableStateOf(false)}
    var searching by rememberSaveable(b.id){mutableStateOf(false)}
    var term by rememberSaveable(b.id){mutableStateOf("")}
    var introExpanded by rememberSaveable(b.id){mutableStateOf(false)}
    var more by remember(b.id){mutableStateOf(false)}
    var chapterMenu by remember(b.id){mutableStateOf<String?>(null)}
    // Bind the system document picker to the work that requested it; a late
    // picker completion must never apply to a newly opened Detail.
    var coverTarget by remember(b.id){mutableStateOf<Book?>(null)}
    val pickCover=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val target=coverTarget;coverTarget=null
        if(target!=null&&uri!=null&&target.id==b.id)changeShelfCover(l,target,uri)
    }
    val indices=remember(chapters,searching,term,reverse){
        detailChapterIndices(chapters,if(searching)term else "",reverse)
    }
    val state=rememberLazyListState()
    val preview=LocalNavigationPreview.current
    val selectedChapter=chapterMenu?.let{key->chapters.indexOfFirst{chapterKey(it)==key}}
        ?.takeIf{it>=0}
    Column(Modifier.fillMaxSize()){
        Row(inset.fillMaxWidth().padding(vertical=8.dp),
            horizontalArrangement=Arrangement.spacedBy(8.dp),
            verticalAlignment=Alignment.CenterVertically){
            Bubble(Icons.Rounded.ArrowBack,"返回"){l.back()}
            Spacer(Modifier.weight(1f))
            Bubble(Icons.Rounded.MoreHoriz,"更多"){more=true}
        }
        LazyColumn(Modifier.weight(1f),state=state,contentPadding=PaddingValues(start=19.dp,end=19.dp,bottom=38.dp),
            verticalArrangement=Arrangement.spacedBy(6.dp)){
            item(key="detail-header"){
                Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally) {
                    val tint=accent
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(
                        Brush.verticalGradient(listOf(tint.copy(alpha=.095f),tint.copy(alpha=.025f),Color.Transparent)))
                        .padding(top=10.dp,bottom=8.dp),contentAlignment=Alignment.Center){
                        Cover(l,b,Modifier.size(128.dp,172.dp).shadow(7.dp,RoundedCornerShape(20.dp))
                            .clip(RoundedCornerShape(20.dp)),LocalCoverRoute.current?.detailKey(b))
                    }
                    Text(b.title,fontSize=21.sp,lineHeight=27.sp,fontWeight=FontWeight.Bold,
                        modifier=Modifier.fillMaxWidth().padding(top=6.dp),
                        textAlign=TextAlign.Center,maxLines=3,overflow=TextOverflow.Ellipsis)
                    // The native book format has no publication-status field.
                    // Do not invent one or confuse "待看" with publication status.
                    val metadata=listOfNotNull(b.author.takeIf{it.isNotBlank()},
                        l.bookMeta[b.id]?.status?.takeIf{it.isNotBlank()&&it!="待看"})
                    if(metadata.isNotEmpty()) Text(metadata.joinToString(" · "),color=mute,fontSize=13.sp,maxLines=2,
                        overflow=TextOverflow.Ellipsis,textAlign=TextAlign.Center,
                        modifier=Modifier.fillMaxWidth().padding(top=4.dp))
                    Row(Modifier.fillMaxWidth().padding(top=15.dp,bottom=10.dp),
                        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
                        Button(onClick={feedback();l.resumeFrom()},enabled=chapters.isNotEmpty(),
                            modifier=Modifier.weight(1f).height(50.dp)){
                            Text(if(currentKey!=null&&chapters.any{chapterKey(it)==currentKey})"继续阅读" else "开始阅读",
                                fontSize=15.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
                        }
                        DetailHeart(favorite){feedback();l.favorite()}
                    }
                    if(b.sid.isNotBlank()||b.source.isNotBlank()){
                        Row(Modifier.fillMaxWidth().heightIn(min=42.dp),verticalAlignment=Alignment.CenterVertically){
                            Text(b.source.ifBlank{"在线图源"},color=mute,fontSize=13.sp,maxLines=1,
                                overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                            if(b.sid.isNotBlank()) TextButton(onClick={feedback();l.sheet="alternatives";l.findAlternatives(b)},
                                enabled=!l.busy){Text("换源",fontSize=13.sp)}
                        }
                    }
                    if(l.progress.isNotEmpty())Link(l.progress){l.go(Screen.Downloads)}
                    if(l.busy)LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical=4.dp))
                    if(l.error.isNotBlank()){Hint(l.error);Link("重试"){l.open(b)}}
                    if(b.intro.isNotBlank()){
                        // Measure actual truncation; don't display expand affordance
                        // for genuinely short descriptions.
                        var overflowing by remember(b.id,b.intro){mutableStateOf(false)}
                        Text(b.intro,fontSize=14.sp,color=mute,lineHeight=20.sp,
                            maxLines=if(introExpanded)Int.MAX_VALUE else 2,
                            overflow=TextOverflow.Ellipsis,modifier=Modifier.fillMaxWidth().padding(top=8.dp),
                            onTextLayout={if(!introExpanded)overflowing=it.hasVisualOverflow})
                        if(overflowing||introExpanded){
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                                Link(if(introExpanded)"收起简介" else "展开简介"){introExpanded=!introExpanded}
                            }
                        }
                    }
                }
            }
            item(key="directory-header"){
                Column(Modifier.fillMaxWidth()){
                    HorizontalDivider(color=mute.copy(alpha=.12f),modifier=Modifier.padding(top=8.dp))
                    Row(Modifier.fillMaxWidth().heightIn(min=49.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("目录 · ${chapters.size}话",modifier=Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=18.sp,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                        if(chapters.isNotEmpty()){
                            IconButton(onClick={feedback();searching=!searching;if(!searching)term=""}){
                                Icon(if(searching)Icons.Rounded.Close else Icons.Rounded.Search,
                                    if(searching)"关闭搜索" else "搜索章节",tint=if(searching)accent else LocalContentColor.current)
                            }
                            TextButton(onClick={feedback();reverse=!reverse}){
                                Text(if(reverse)"正序" else "倒序",fontSize=13.sp,maxLines=1)
                            }
                        }
                    }
                    if(searching)Field(term,"搜索章节名"){term=it}
                    if(searching&&term.isNotBlank()&&indices.isEmpty())Hint("没有匹配的章节")
                }
            }
            items(indices,key={i->"chapter:"+chapterKey(chapters[i])}){
                i->
                val c=chapters[i]
                val key=chapterKey(c)
                val current=key==currentKey
                val saved=key in downloads
                val finished=key in read
                Row(Modifier.fillMaxWidth().heightIn(min=50.dp).clip(RoundedCornerShape(14.dp))
                    .background(if(current)accent.copy(alpha=.10f) else Color.Transparent)
                    .combinedClickable(onLongClickLabel="章节操作",onClick={
                        feedback()
                        if(current)l.resumeFrom() else l.read(i)
                    },onLongClick={feedback(true);chapterMenu=key})
                    .padding(horizontal=12.dp,vertical=10.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Column(Modifier.weight(1f)){
                        Text(c.name,color=if(current)accent else if(finished)mute.copy(alpha=.69f) else LocalContentColor.current,
                            fontSize=14.sp,fontWeight=if(current)FontWeight.SemiBold else FontWeight.Normal,
                            lineHeight=19.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(current&&history!=null)Text("读至第 ${history.page+1} 页",fontSize=11.sp,color=accent.copy(alpha=.80f))
                    }
                    if(saved)Icon(Icons.Rounded.OfflinePin,"已下载",tint=accent,modifier=Modifier.size(18.dp))
                    if(current)Icon(Icons.Rounded.PlayArrow,"当前阅读",tint=accent,modifier=Modifier.size(18.dp))
                    else if(finished)Icon(Icons.Rounded.Check,"已读",tint=mute.copy(alpha=.60f),modifier=Modifier.size(16.dp))
                }
            }
        }
    }
    if(more&&!preview)Panel("更多",{more=false}){
        if(b.sid.isNotBlank())TileRow("下载章节","选择需要离线保存的章节",Icons.Rounded.Download){
            more=false;if(l.offlineOnly)l.go(Screen.Downloads) else l.sheet="download"
        }
        if(favorite){
            TileRow("更换封面","仅在本机替换封面图片",Icons.Rounded.Image){
                more=false;coverTarget=b;pickCover.launch(arrayOf("image/*"))
            }
            if(customCoverFile(l,b.id)!=null)TileRow("恢复原封面","移除自定义封面",Icons.Rounded.Restore){
                resetShelfCover(l,b.id);more=false
            }
        }
        if(b.local)TileRow("删除本地副本","原文件不受影响",Icons.Rounded.DeleteOutline){more=false;l.sheet="local"}
        if(!favorite&&b.sid.isBlank()&&!b.local)Hint("暂无其他操作")
    }
    selectedChapter?.takeUnless{preview}?.let{index->
        val c=chapters[index]
        val key=chapterKey(c)
        Panel(c.name,{chapterMenu=null}){
            val markRead=key !in read
            TileRow(if(markRead)"标记已读" else "标记未读","仅修改此话的阅读状态",
                if(markRead)Icons.Rounded.Check else Icons.Rounded.RemoveCircle){
                l.markChapters(b,listOf(c),markRead);chapterMenu=null
            }
            if(key !in downloads&&b.sid.isNotBlank()&&!l.offlineOnly)TileRow("下载此话","后台加入离线任务",Icons.Rounded.Download){
                l.download(listOf(index));chapterMenu=null
            }
        }
    }
}

@Composable
private fun DetailHeart(favorite:Boolean,click:()->Unit){
    val reduced=ReduceMotion.current
    val pulse=remember{Animatable(1f)}
    var tap by remember{mutableIntStateOf(0)}
    LaunchedEffect(tap,reduced){
        pulse.snapTo(1f)
        if(tap>0&&!reduced){pulse.animateTo(1.12f,tween(110));pulse.animateTo(1f,spring(.65f,620f))}
    }
    OutlinedButton(onClick={tap++;click()},modifier=Modifier.height(50.dp),
        contentPadding=PaddingValues(horizontal=14.dp,vertical=10.dp),
        colors=ButtonDefaults.outlinedButtonColors(contentColor=if(favorite)accent else LocalContentColor.current)){
        Icon(if(favorite)Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if(favorite)"移出收藏" else "加入收藏",modifier=Modifier.size(22.dp).graphicsLayer{scaleX=pulse.value;scaleY=pulse.value})
        Spacer(Modifier.width(5.dp))
        Text(if(favorite)"已收藏" else "收藏",fontSize=13.sp,maxLines=1)
    }
}
