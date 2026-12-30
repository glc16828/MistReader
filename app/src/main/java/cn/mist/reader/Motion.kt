package cn.mist.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.util.lerp
import kotlin.math.*

/** Only the clicked occurrence is matched. A layout-independent drawable overlay
 * animates actual measured rectangles rather than relying on hardware-only
 * SharedBoundsNode (which cannot draw to Android software Canvas).
 */
data class CoverFlight(val id:Long,val book:Book,val from:Rect,val source:String,val destination:String)
private data class CoverAnchor(val rect:Rect,val token:Any)

class CoverRoute {
    private val anchors=mutableStateMapOf<String,CoverAnchor>()
    private var selected:String?=null
    private var bookId:String?=null
    private var sourceRect:Rect?=null
    private var previousPage:Screen?=null
    private var pending=false
    private var generation=0L
    private var currentFrame:Rect?=null
    var flight by mutableStateOf<CoverFlight?>(null)
        private set
    var visible by mutableStateOf(false)
        private set

    fun select(key:String?,book:Book){
        selected=key;bookId=book.id;sourceRect=key?.let{anchors[it]?.rect}
        pending=true
        cancelFlight()
    }
    fun detailKey(book:Book)=selected?.takeIf{bookId==book.id}?.let{"detail/$it"}

    fun register(key:String,rect:Rect,token:Any){
        if(rect.width<=0f||rect.height<=0f||!rect.left.isFinite()||!rect.top.isFinite())return
        val old=anchors[key]
        if(old?.rect!=rect||old?.token!==token)anchors[key]=CoverAnchor(rect,token)
    }
    fun unregister(key:String,token:Any){if(anchors[key]?.token===token)anchors.remove(key)}
    fun position(key:String)=anchors[key]?.rect
    fun hide(key:String):Boolean=visible&&flight?.let{key==it.source||key==it.destination}==true
    fun ready(id:Long){if(flight?.id==id)visible=true}
    fun frame(id:Long,rect:Rect){if(flight?.id==id)currentFrame=rect}
    fun finish(id:Long){if(flight?.id==id)cancelFlight()}
    private fun cancelFlight(){flight=null;visible=false;currentFrame=null}

    fun navigate(page:Screen,book:Book,reduced:Boolean){
        val old=previousPage
        previousPage=page
        if(reduced){pending=false;cancelFlight();return}
        val source=selected
        val detail=detailKey(book)
        if(page==Screen.Detail&&pending){
            pending=false
            val rect=sourceRect
            cancelFlight()
            if(source!=null&&detail!=null&&rect!=null)
                flight=CoverFlight(++generation,book,rect,source,detail)
        }else if(old==Screen.Detail&&source!=null&&detail!=null&&page.name==source.substringBefore('/')){
            val rect=currentFrame?:anchors[detail]?.rect
            cancelFlight()
            if(rect!=null)flight=CoverFlight(++generation,book,rect,detail,source)
        }else {
            pending=false
            cancelFlight()
        }
    }
}

val LocalCoverRoute=staticCompositionLocalOf<CoverRoute?>{null}
val LocalCoverPage=staticCompositionLocalOf<String?>{null}

@Composable
fun coverKey(book:Book,area:String):String?=LocalCoverPage.current?.let{"$it/$area/${book.id}"}

@Composable
fun sharedCoverModifier(key:String?):Modifier {
    val route=LocalCoverRoute.current?:return Modifier
    if(key==null||ReduceMotion.current)return Modifier
    val token=remember(key){Any()}
    DisposableEffect(key,route){onDispose{route.unregister(key,token)}}
    return Modifier.onGloballyPositioned{ coords->
        // Unclipped actual root coordinates (a lazy cover may be partly clipped
        // or on the incoming sliding page). No image/RenderNode is captured.
        val pos=coords.localToRoot(Offset.Zero)
        route.register(key,Rect(pos,Size(coords.size.width.toFloat(),coords.size.height.toFloat())),token)
    }.drawWithContent{if(!route.hide(key))drawContent()}
}

@Composable
fun CoverMorph(l:Library,route:CoverRoute,modifier:Modifier=Modifier){
    val flight=route.flight?:return
    val motion=remember(flight.id){Animatable(0f)}
    var destination by remember(flight.id){mutableStateOf<Rect?>(null)}
    LaunchedEffect(flight.id){
        val end=withTimeoutOrNull(420L){snapshotFlow{route.position(flight.destination)}.filterNotNull().first()}
        if(end==null){route.finish(flight.id);return@LaunchedEffect}
        destination=end
        route.ready(flight.id)
        motion.animateTo(1f,spring(dampingRatio=.96f,stiffness=410f))
        route.finish(flight.id)
    }
    if(!route.visible)return
    val target=route.position(flight.destination)?:destination?:return
    val p=motion.value.coerceIn(0f,1f)
    val current=Rect(lerp(flight.from.left,target.left,p),lerp(flight.from.top,target.top,p),
        lerp(flight.from.right,target.right,p),lerp(flight.from.bottom,target.bottom,p))
    SideEffect{route.frame(flight.id,current)}
    val density=LocalDensity.current
    val w=with(density){current.width.toDp()}.coerceAtLeast(1.dp)
    val h=with(density){current.height.toDp()}.coerceAtLeast(1.dp)
    // Draw the same source cover directly, scaling to the interpolated bounds;
    // this works with software snapshots and every hardware rendering backend.
    Box(modifier.fillMaxSize().clearAndSetSemantics{}){
        Box(Modifier.absoluteOffset(with(density){current.left.toDp()},with(density){current.top.toDp()})
            .size(w,h).shadow(7.dp,RoundedCornerShape(17.dp)).clip(RoundedCornerShape(17.dp))){
            Cover(l,flight.book,Modifier.fillMaxSize())
        }
    }
}

data class GlassMenuAction(
    val label:String,val icon:ImageVector,val detail:String?=null,val selected:Boolean=false,
    val run:()->Unit
)
data class GlassMenuEntry(val generation:Long,val anchor:Rect,val title:String,val actions:List<GlassMenuAction>, val compact:Boolean=false, val tag:String="glass-menu-list")
class GlassMenuHost {
    var entry by mutableStateOf<GlassMenuEntry?>(null)
        private set
    var showing by mutableStateOf(false)
        private set
    private var generation=0L
    private var after: (()->Unit)?=null

    fun show(anchor:Rect,title:String,actions:List<GlassMenuAction>,compact:Boolean=false,tag:String="glass-menu-list"){
        if(anchor.width<=0f||anchor.height<=0f||actions.isEmpty())return
        after=null
        entry=GlassMenuEntry(++generation,anchor,title,actions,compact,tag)
        showing=true
    }
    fun dismiss(action:(()->Unit)?=null){
        if(!showing)return
        after=action
        showing=false
    }
    fun finishDismiss(id:Long){
        if(showing||entry?.generation!=id)return
        entry=null
        val callback=after
        after=null
        callback?.invoke()
    }
    fun clear(){
        ++generation;entry=null;showing=false;after=null
    }
}
val LocalGlassMenu=staticCompositionLocalOf<GlassMenuHost?>{null}

fun bookActions(l:Library,b:Book,key:String?,route:CoverRoute?,select:(()->Unit)?=null):List<GlassMenuAction>{
    val last=if(l.incognito)null else l.history.find{it.book.id==b.id}
    return buildList {
        add(GlassMenuAction("查看详情",Icons.Rounded.AutoStories){route?.select(key,b);l.open(b)})
        if(last!=null)add(GlassMenuAction("继续阅读",Icons.Rounded.PlayArrow){route?.select(key,b);l.open(b,true)})
        if(select!=null)add(GlassMenuAction("多选漫画",Icons.Rounded.CheckCircle,run=select))
        if(l.shelf.none{it.id==b.id})add(GlassMenuAction("加入书架",Icons.Rounded.Add){
            l.addFavoriteBook49(b)
        }) else {
            listOf("待看","在看","已完结").forEach{status->add(GlassMenuAction("标为$status",Icons.Rounded.Bookmark){
                l.setStatus(listOf(b),status)
            })}
        }
    }
}

/**
 * Menu lives inside the Layered overlay (not a separate Popup window), so its
 * changing silhouette samples the *actual* backdrop beneath the cover. The
 * rounded liquid panel expands from the cover center; text fades in after
 * geometry is underway and is never optically warped. Back cancels, and an
 * item callback runs only after the menu has finished collapsing.
 */
@Composable
fun AnchoredGlassMenu(host:GlassMenuHost,modifier:Modifier=Modifier){
    val entry=host.entry?:return
    val reduced=ReduceMotion.current
    val motion=remember(entry.generation){Animatable(0f)}
    LaunchedEffect(entry.generation,host.showing,reduced){
        if(host.showing){
            if(reduced)motion.snapTo(1f)else motion.animateTo(1f,spring(.96f,480f))
        }else{
            if(reduced)motion.snapTo(0f)else motion.animateTo(0f,tween(195,easing=FastOutSlowInEasing))
            host.finishDismiss(entry.generation)
        }
    }
    BackHandler(enabled=true){host.dismiss()}
    val p=motion.value.coerceIn(0f,1f)
    val density=LocalDensity.current
    val feedback=FeedbackEnabled.current
    val view=androidx.compose.ui.platform.LocalView.current
    val safe=WindowInsets.safeDrawing.asPaddingValues()
    val surface=MaterialTheme.colorScheme.surface
    BoxWithConstraints(modifier.fillMaxSize()) {
        val viewportW=maxWidth
        val viewportH=maxHeight
        val margin=14.dp
        val left=margin
        val right=(viewportW-margin).coerceAtLeast(left)
        val top=safe.calculateTopPadding()+margin
        val bottom=(viewportH-safe.calculateBottomPadding()-margin).coerceAtLeast(top)
        val finalW=(right-left).coerceAtMost(if(entry.compact)244.dp else 276.dp).coerceAtLeast(1.dp)
        val rowHeight=if(entry.compact)44.dp else 48.dp
        val titleHeight=if(entry.title.isNotBlank())36.dp else 0.dp
        val wantedH=18.dp + titleHeight + rowHeight*entry.actions.size
        // Header menus are deliberately compact even for hundreds of source names.
        val viewportLimit=(bottom-top).coerceAtLeast(1.dp)
        val finalH=wantedH.coerceAtMost(if(entry.compact)minOf(viewportLimit,292.dp)else viewportLimit)
        val cx=with(density){entry.anchor.center.x.toDp()}.coerceIn(left,right)
        val cy=with(density){entry.anchor.center.y.toDp()}.coerceIn(top,bottom)
        val anchorTop=with(density){entry.anchor.top.toDp()}
        val anchorBottom=with(density){entry.anchor.bottom.toDp()}
        val anchorRight=with(density){entry.anchor.right.toDp()}
        val destX=(if(entry.compact)anchorRight-finalW else cx-finalW/2f).coerceIn(left,(right-finalW).coerceAtLeast(left))
        val destY=when {
            anchorBottom+8.dp+finalH<=bottom -> anchorBottom+8.dp
            anchorTop-8.dp-finalH>=top -> anchorTop-8.dp-finalH
            else -> (cy-finalH/2f).coerceIn(top,(bottom-finalH).coerceAtLeast(top))
        }
        val startW=finalW.coerceAtMost(62.dp)
        val startH=finalH.coerceAtMost(46.dp)
        val startX=(cx-startW/2f).coerceIn(left,(right-startW).coerceAtLeast(left))
        val startY=(cy-startH/2f).coerceIn(top,(bottom-startH).coerceAtLeast(top))
        val width=lerp(startW.value,finalW.value,p).dp
        val height=lerp(startH.value,finalH.value,p).dp
        val x=lerp(startX.value,destX.value,p).dp
        val y=lerp(startY.value,destY.value,p).dp
        val backdropInteraction=remember{MutableInteractionSource()}
        Box(Modifier.matchParentSize().background(Color.Black.copy((if(entry.compact).035f else .16f)*p))
            .semantics{contentDescription="关闭快捷菜单"}
            .clickable(interactionSource=backdropInteraction,indication=null){host.dismiss()})
        // Offset uses absolute pixel coordinates from boundsInRoot, independent of RTL layout.
        Glass(Modifier.absoluteOffset(x=x,y=y).size(width,height).testTag("glass-menu-surface")
            .graphicsLayer{alpha=(p*2f).coerceIn(0f,1f)},
            radius=lerp(24f,23f,p).dp,lifted=true) {
            Box(Modifier.matchParentSize().background(surface.copy(.64f)))
            Column(Modifier.requiredSize(finalW,finalH).graphicsLayer{
                alpha=((p-.28f)/.72f).coerceIn(0f,1f)
            }.padding(9.dp)){
                if(entry.title.isNotBlank())Text(entry.title,maxLines=1,overflow=TextOverflow.Ellipsis,
                    modifier=Modifier.height(titleHeight).padding(horizontal=9.dp,vertical=7.dp),
                    fontSize=13.sp,fontWeight=FontWeight.SemiBold,color=mute)
                LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag(entry.tag)){
                    items(entry.actions){action->
                        val ink=if(entry.compact)MaterialTheme.colorScheme.onSurface else accent
                        Row(Modifier.fillMaxWidth().height(rowHeight).clip(RoundedCornerShape(13.dp))
                            .clickable(enabled=host.showing&&p>.70f){
                                haptic(view,feedback)
                                host.dismiss(action.run)
                            }
                            .padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Icon(action.icon,null,modifier=Modifier.size(if(entry.compact)18.dp else 22.dp),tint=ink)
                            Text(action.label,Modifier.weight(1f),fontSize=14.sp,fontWeight=FontWeight.Medium,
                                maxLines=1,overflow=TextOverflow.Ellipsis)
                            action.detail?.let{Text(it,fontSize=11.sp,color=mute,maxLines=1)}
                            if(action.selected)Icon(Icons.Rounded.Check,"当前选中",modifier=Modifier.size(17.dp),tint=ink)
                        }
                    }
                }
            }
        }
    }
}

/** A neutral toolbar affordance; the existing root overlay anchors its compact menu.
 * Ownership is retained across composition by the host, never by a detached Popup. */
@Composable
internal fun HeaderMenu49(
    icon:ImageVector,label:String,display:String?=null,title:String="",tag:String="glass-menu-list",
    actions:()->List<GlassMenuAction>
){
    val menu=LocalGlassMenu.current
    var anchor by remember{mutableStateOf(Rect.Zero)}
    val latest by rememberUpdatedState(actions)
    val feedback=FeedbackEnabled.current
    val view=androidx.compose.ui.platform.LocalView.current
    val ink=MaterialTheme.colorScheme.onSurface
    val activate={
        menu?.show(anchor,title,latest(),compact=true,tag=tag)
        Unit
    }
    if(display==null){
        Box(Modifier.onGloballyPositioned{anchor=it.boundsInRoot()}){
            Bubble(icon,label,activate)
        }
    }else{
        Glass(Modifier.height(45.dp).widthIn(max=142.dp).onGloballyPositioned{anchor=it.boundsInRoot()},radius=22.dp){
            Row(Modifier.fillMaxHeight().clip(RoundedCornerShape(22.dp))
                .semantics{contentDescription=label}
                .clickable{haptic(view,feedback);activate()}
                .padding(horizontal=11.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(3.dp)){
                Text(display,fontSize=13.sp,color=ink,fontWeight=FontWeight.Medium,maxLines=1,
                    overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f,fill=false))
                Icon(icon,null,modifier=Modifier.size(18.dp),tint=ink)
            }
        }
    }
}
