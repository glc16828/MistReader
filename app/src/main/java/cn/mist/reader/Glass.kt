package cn.mist.reader

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.layer.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

/*
 * MistReader original material and motion implementation.
 * Visual research: NEORUAA/Glasmio, https://github.com/NEORUAA/Glasmio
 * (Apache-2.0). Shader, spring values, geometry and components here are
 * independently implemented for this app; no Glasmio source, fonts or assets
 * have been copied or bundled.
 */
private val Backdrop = staticCompositionLocalOf<GraphicsLayer?> { null }
private val Crystal = staticCompositionLocalOf { true }
private val Quality = staticCompositionLocalOf { 0 }
val ReduceMotion = staticCompositionLocalOf { false }

/** Use the selected page background as the actual material base. The default
 * soft white is not tinted pink. Only the floating controls sample live content. */
@Composable
fun sceneBrush(): Brush {
    val colors=MaterialTheme.colorScheme
    return SolidColor(colors.background)
}

@Composable
fun Layered(l: Library, capture:Boolean=true, body: @Composable () -> Unit, overlay: @Composable () -> Unit) {
    val layer=rememberGraphicsLayer()
    // Existing reader layers keep the optical glass. The top-level dock can
    // suspend backdrop recording during rapid list movement and morphing.
    val quality=if(capture)l.host.appearance.quality else 2
    val brush=sceneBrush()
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().drawWithContent {
            // Record exactly one content RenderNode for floating glass. Static page
            // surfaces have no nested RenderEffect, since the page base is flat.
            if(quality!=2&&drawContext.canvas.nativeCanvas.isHardwareAccelerated){
                layer.record {
                    drawRect(brush)
                    this@drawWithContent.drawContent()
                }
                drawLayer(layer)
            }else{
                drawRect(brush)
                drawContent()
            }
        }){
            // Body controls have no live backdrop. Keep their material locals
            // constant while capture toggles; only overlay glass is resampled.
            CompositionLocalProvider(Backdrop provides null,Crystal provides false,Quality provides 2){body()}
        }
        CompositionLocalProvider(
            Backdrop provides if(quality==2)null else layer,
            Crystal provides (l.lens&&quality==0),
            Quality provides quality
        ){overlay()}
    }
}

/** Detached Android dialog windows cannot sample the activity's RenderNode. */
@Composable
fun StaticGlass(content:@Composable ()->Unit){
    CompositionLocalProvider(Backdrop provides null, Crystal provides false, content=content)
}

/**
 * Signed rounded-rectangle distance and normals keep refraction tied to the
 * real glass contour. Channel offsets approximate chromatic dispersion without
 * distorting the foreground labels (only the captured scene is sampled).
 */
private const val OPTIC = """
    uniform shader backdrop;
    uniform float2 extent;
    uniform float radius;
    uniform float optical;
    uniform float shade;
    uniform float clarity;

    half4 main(float2 p) {
        float2 local = p - extent;
        float2 axis = max(extent - float2(radius), float2(0.0));
        float2 q = abs(local) - axis;
        float2 outside = max(q, float2(0.0));
        float d = length(outside) + min(max(q.x, q.y), 0.0) - radius;
        float2 face = q.x >= q.y ? float2(sign(local.x), 0) : float2(0, sign(local.y));
        float2 n = length(outside) > 0.001 ? normalize(outside)*sign(local) : face;
        float depth = max(0.0, -d);
        float rim = 1.0 - smoothstep(0.0, max(2.0, radius*0.55), depth);
        float curve = rim * rim * (1.3 - 0.3 * rim);
        float2 ray = n * optical * curve;
        float2 pos = clamp(p - ray, float2(0.5), extent*2.0-float2(0.5));
        float4 center = float4(backdrop.eval(pos));
        float4 red = float4(backdrop.eval(clamp(pos - ray*0.08, float2(0.5), extent*2.0-float2(0.5))));
        float4 blue = float4(backdrop.eval(clamp(pos + ray*0.08, float2(0.5), extent*2.0-float2(0.5))));
        float3 color = mix(center.rgb, float3(red.r, center.g, blue.b), rim*0.75);
        float lum = dot(color, float3(0.2126, 0.7152, 0.0722));
        // Contrast envelope on dark glass keeps white text readable over bright art.
        float attenuation = 1.0 - shade * lum * 0.74;
        color = mix(float3(lum), color, 1.0 + clarity*0.14) * attenuation;
        float key = max(0.0, dot(n, normalize(float2(-0.36,-0.94))));
        float fill = max(0.0, dot(n, normalize(float2(0.82,0.57))));
        float seam = exp(-depth / max(1.0, radius*0.12));
        color = mix(color, float3(center.a), (key*0.20 + fill*0.065) * seam);
        color = color * (1.0 - (1.0-key)*seam*0.11);
        return half4(clamp(color, float3(0.0), float3(1.0)), center.a);
    }
"""

@android.annotation.TargetApi(33)
private fun frost(w: Float, h: Float, r: Float, strength: Float,
                  shader:android.graphics.RuntimeShader?,
                  dark: Boolean, reader: Boolean, lifted: Boolean): RenderEffect? =
    runCatching {
        val blur = android.graphics.RenderEffect.createBlurEffect(
            strength.coerceAtLeast(0.1f), strength.coerceAtLeast(0.1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        if (shader==null) blur.asComposeRenderEffect()
        else {
            val radius = min(r, min(w,h)/2).coerceAtLeast(1f)
            shader.setFloatUniform("extent", w/2,h/2)
            shader.setFloatUniform("radius", radius)
            shader.setFloatUniform("optical", radius*(if(lifted) .70f else .43f))
            shader.setFloatUniform("shade", if(reader) .78f else if(dark) .48f else 0f)
            shader.setFloatUniform("clarity", if(reader || lifted) 1f else .65f)
            android.graphics.RenderEffect.createChainEffect(
                android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "backdrop"),
                blur,
            ).asComposeRenderEffect()
        }
    }.getOrNull()

@Composable
fun Glass(
    mod: Modifier = Modifier,
    reader: Boolean = false,
    radius: Dp = 32.dp,
    lifted: Boolean = false,
    panel: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val layer = Backdrop.current
    val lens = Crystal.current
    val quality = Quality.current
    val dark = MaterialTheme.colorScheme.background.luminance() < .4f
    val shape = RoundedCornerShape(radius)
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val shader=remember(lens,layer,panel){if(lens&&!panel&&layer!=null&&Build.VERSION.SDK_INT>=33)
        runCatching{android.graphics.RuntimeShader(OPTIC)}.getOrNull() else null}
    var origin by remember { mutableStateOf(Offset.Zero) }
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    val effect =
        remember(bounds, lens, reader, density, radius, dark, lifted, layer, quality,panel) {
            if (!panel && layer != null && quality != 2 && Build.VERSION.SDK_INT >= 33 && bounds.width > 0 && bounds.height > 0)
                frost(
                    bounds.width.toFloat(), bounds.height.toFloat(), density * radius.value,
                    density * (if(panel) 2.6f else if (lifted) 1.4f else if (reader) 3.6f else 5.2f),
                    shader, dark, reader, lifted,
                )
            else null
        }
    val colors=MaterialTheme.colorScheme
    val tint =
        if (reader) Color(0xff111017).copy(alpha = if (effect == null) .78f else if(shader==null) .56f else .25f)
        else (if(panel) colors.surface else if(dark) colors.surfaceVariant else colors.surface).copy(
            alpha=if(panel) .91f else if(effect==null) .88f else if(lifted) .35f else if(dark) .46f else .65f
        )
    Box(
        mod.shadow(if(lifted) 12.dp else if(panel) 1.dp else 5.dp, shape, clip=false,
            ambientColor=Color.Black.copy(.11f), spotColor=Color.Black.copy(.24f))
            .clip(shape)
            .then(if(layer!=null&&!panel&&quality!=2)Modifier.onGloballyPositioned{
                origin=it.positionInRoot();bounds=it.size
            }else Modifier)
    ) {
        if (layer != null && effect != null)
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer { renderEffect=effect; clip=true }
                    .drawBehind {
                        if (drawContext.canvas.nativeCanvas.isHardwareAccelerated)
                            translate(-origin.x,-origin.y) { drawLayer(layer) }
                    }
            )
        Box(Modifier.matchParentSize().background(tint))
        // A barely visible key/fill edge rather than a strong uniform white ring.
        Box(Modifier.matchParentSize().border(
            if(lifted) 0.8.dp else 0.55.dp,
            Brush.linearGradient(
                listOf(Color.White.copy(if(lifted) .66f else .36f), Color.White.copy(.025f),
                    Color.White.copy(.15f),Color.Black.copy(.14f))
            ), shape,
        ))
        content()
    }
}

/** A lightweight edge fade avoids a second full-backdrop blur during scrolling. */
@Composable
fun ProgressiveEdgeVeil(modifier:Modifier,progress:Float){
    val background=MaterialTheme.colorScheme.background
    val alpha=progress.coerceIn(0f,1f)
    Box(modifier.background(Brush.verticalGradient(listOf(background.copy(.82f*alpha),Color.Transparent))))
}

@Composable
fun Tool(
    icon: ImageVector,
    title: String,
    mod: Modifier = Modifier,
    color: Color = LocalContentColor.current,
    action: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val reduced=ReduceMotion.current
    val scale by animateFloatAsState(if(pressed&&!reduced) .88f else 1f, if(reduced)snap()else spring(.92f,550f), label="控件按压")
    IconButton(onClick = action, modifier = mod.size(44.dp).graphicsLayer { scaleX=scale;scaleY=scale },
        interactionSource=source) {
        Icon(icon,title,tint=color,modifier=Modifier.size(23.dp))
    }
}

@Composable
fun Bubble(icon: ImageVector, label: String, action: () -> Unit) {
    Glass(Modifier.size(45.dp)) {
        Tool(icon,label,Modifier.align(Alignment.Center),action=action)
    }
}

@Composable
fun LiquidSwitch(checked:Boolean, change:(Boolean)->Unit, enabled:Boolean=true, interactive:Boolean=true,
                 sharedInteraction:MutableInteractionSource?=null) {
    val ownInteraction=remember{MutableInteractionSource()}
    val interaction=sharedInteraction?:ownInteraction
    val pressed by interaction.collectIsPressedAsState()
    val reduced=ReduceMotion.current
    var drag by remember{mutableStateOf<Float?>(null)}
    var x by remember{mutableFloatStateOf(if(checked)1f else 0f)}
    val target=if(checked)1f else 0f
    val view=androidx.compose.ui.platform.LocalView.current
    val latestChange by rememberUpdatedState(change)
    val latestChecked by rememberUpdatedState(checked)
    val feedback by rememberUpdatedState(FeedbackEnabled.current)
    val commit:(Boolean)->Unit={value->
        if(value!=latestChecked){
            if(feedback)view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            latestChange(value)
        }
    }
    // Seed the spring at the exact displayed position after a drag. There is
    // no secondary lagging animation to switch back to when the finger lifts.
    LaunchedEffect(target,drag!=null,reduced){
        if(drag==null){
            if(reduced)x=target else animate(x,target,animationSpec=spring(.96f,550f)){v,_->if(drag==null)x=v}
        }
    }
    val stretch by animateFloatAsState(if(!reduced&&(pressed||drag!=null))1.16f else 1f,
        if(reduced)snap() else spring(.91f,590f),label="开关按压")
    val primary=MaterialTheme.colorScheme.primary
    // A white theme accent on a white thumb loses the visual state. Neutral
    // silver preserves the dark reader's independent palette and thumb contrast.
    val paleAccent=primary.luminance()>.82f
    val onTrack=if(paleAccent)Color(0xff85868c) else primary
    val offTrack=MaterialTheme.colorScheme.surfaceVariant
    val track=lerp(offTrack,onTrack,x)
    val thumbTop=lerp(Color(0xffdedee2),Color.White,x)
    val thumbBottom=lerp(Color(0xffc7c8cd),Color(0xffefedf0),x)
    val shape=RoundedCornerShape(20.dp)
    Box(
        Modifier.size(50.dp,30.dp).clip(shape).background(track.copy(alpha=if(enabled) 1f else .40f))
            .then(if(interactive&&enabled) Modifier.pointerInput(Unit){
                detectHorizontalDragGestures(
                    onDragStart={drag=x},
                    onDragCancel={drag=null},
                    onDragEnd={val result=x>.5f;commit(result);drag=null}
                ){event,delta->
                    event.consume()
                    x=(x+delta/(size.width*(20f/50f)).coerceAtLeast(1f)).coerceIn(0f,1f)
                    drag=x
                }
            } else Modifier)
            .then(if(interactive) Modifier.toggleable(
                value=checked,enabled=enabled,role=Role.Switch,interactionSource=interaction,indication=null,
                onValueChange=commit
            ) else Modifier),
        contentAlignment=Alignment.CenterStart,
    ) {
        Box(Modifier.offset(x=3.dp+20.dp*x).size(24.dp).graphicsLayer {
            scaleX=stretch; scaleY=2f-stretch
        }.shadow(3.dp,CircleShape).clip(CircleShape)
            .background(Brush.verticalGradient(listOf(thumbTop,thumbBottom))))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiquidSlider(
    value:Float,
    onValueChange:(Float)->Unit,
    modifier:Modifier=Modifier,
    enabled:Boolean=true,
    valueRange:ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished:(()->Unit)?=null,
) {
    val interaction=remember{MutableInteractionSource()}
    val pressed by interaction.collectIsPressedAsState()
    val dragged by interaction.collectIsDraggedAsState()
    val reduced=ReduceMotion.current
    val scale by animateFloatAsState(if(!reduced&&(pressed||dragged))1.19f else 1f,
        if(reduced)snap()else spring(.94f,520f),label="滑块弹性")
    Slider(value=value,onValueChange=onValueChange,modifier=modifier,enabled=enabled,
        valueRange=valueRange,onValueChangeFinished=onValueChangeFinished,interactionSource=interaction,
        thumb={
            Glass(Modifier.size(30.dp,25.dp).graphicsLayer{scaleX=scale;scaleY=scale},radius=14.dp,lifted=pressed||dragged){
                Box(Modifier.matchParentSize().background(Color.White.copy(if(enabled).74f else .42f)))
            }
        })
}

val rootTabs = listOf(Screen.Home, Screen.Shelf, Screen.Sources, Screen.Settings)

/**
 * MeiloX upstream selects SfSymbol.Settings ("gear", not "gearshape").
 * Original radial gear drawing with round joins; no proprietary SF font or glyph.
 */
@Composable
private fun GearGlyph(color:Color,modifier:Modifier=Modifier){
    Canvas(modifier){
        val unit=size.minDimension/24f
        val center=androidx.compose.ui.geometry.Offset(size.width/2,size.height/2)
        val path=Path()
        val teeth=12
        val step=(2.0*PI/teeth).toFloat()
        val profile=listOf(-.50f to 8.0f,-.27f to 8.0f,-.19f to 10.45f,.19f to 10.45f,.27f to 8.0f)
        var first=true
        repeat(teeth){index->
            val angle=index*step-PI.toFloat()/2
            profile.forEach{(offset,r)->
                val a=angle+offset*step
                val p=center+androidx.compose.ui.geometry.Offset(cos(a)*r*unit,sin(a)*r*unit)
                if(first){path.moveTo(p.x,p.y);first=false}else path.lineTo(p.x,p.y)
            }
        }
        path.close()
        drawPath(path,color,style=Stroke(width=1.55f*unit,cap=StrokeCap.Round,join=StrokeJoin.Round))
        drawCircle(color,radius=3.8f*unit,center=center,style=Stroke(width=1.75f*unit))
    }
}

/** The latest real spot drives the middle capsule. Legacy bundled demo
 * entries are not advertised on the Home dock. */
internal fun latestDockSpot(history:List<Spot>):Spot? =
    history.filter { it.book.id !in setOf("s0","s1","s2") || it.book.local || it.book.sid.isNotBlank() }
        .maxByOrNull { it.time }

/** User-input distance hysteresis, not animation state. The target only
 * changes after sustained opposite-direction motion, so a tiny finger jitter
 * cannot expand/collapse repeatedly and a fling cannot reset the dock. */
internal class DockScrollPolicy(private val threshold:Float) {
    private var distance=0f
    var collapsed=false
        private set
    fun reset(){distance=0f;collapsed=false}
    fun consume(delta:Float):Boolean {
        if(!delta.isFinite()||delta==0f)return collapsed
        if((distance>0f&&delta<0f)||(distance<0f&&delta>0f))distance=0f
        distance=(distance+delta).coerceIn(-threshold,threshold)
        if(distance<=-threshold){collapsed=true;distance=0f}
        else if(distance>=threshold){collapsed=false;distance=0f}
        return collapsed
    }
}

@Composable
fun Dock(l: Library, mod: Modifier, compaction: Float = 0f) {
    val target=if(l.host.appearance.compactDock) compaction.coerceIn(0f,1f) else 0f
    val compact by animateFloatAsState(target,
        if(l.reduce)snap()else spring(dampingRatio=.96f,stiffness=510f),label="导航收展")
    val merged=l.host.appearance.mergedSearch
    val color=MaterialTheme.colorScheme.primary
    val p=compact.coerceIn(0f,1f)
    val moving=abs(p-target)>.005f
    val liveLayer=Backdrop.current
    val optics=Crystal.current
    // Geometry changes while the spring is in flight. Sample glass only once
    // settled; static tint and the same border remain visible during motion.
    CompositionLocalProvider(Backdrop provides if(moving)null else liveLayer,
        Crystal provides (!moving&&optics)) {
        BoxWithConstraints(
            mod.widthIn(max=530.dp).fillMaxWidth().navigationBarsPadding().padding(horizontal=13.dp,vertical=9.dp)
                .height(64.dp)
        ) {
            val button=minOf(58.dp,maxWidth*.23f)
            val gap=minOf(9.dp,maxWidth*.025f)
            val expandedWidth=if(merged)maxWidth else maxWidth-button-gap
            val leftWidth=expandedWidth+(button-expandedWidth)*p
            val rightWidth=if(merged)button*p else button
            val firstGap=gap*p
            val lastGap=if(merged)gap*p else gap
            val middleWidth=(maxWidth-leftWidth-rightWidth-firstGap-lastGap).coerceAtLeast(0.dp)
            Glass(Modifier.align(Alignment.CenterStart).width(leftWidth).height(64.dp+(button-64.dp)*p),radius=34.dp){
                if(p<.38f){
                    // Do not squeeze Chinese labels into shrinking tab cells.
                    // Keep expanded geometry, fade and clip as the outer capsule shrinks.
                    Box(Modifier.wrapContentWidth(Alignment.Start,unbounded=true)
                        .requiredWidth(expandedWidth).fillMaxHeight()
                        .graphicsLayer{alpha=(1f-p/.38f).coerceIn(0f,1f)}){
                        ExpandedDockTabs(l,merged)
                    }
                }else{
                    Tool(Icons.Rounded.AutoAwesome,"推荐",Modifier.align(Alignment.Center)
                        .graphicsLayer{alpha=((p-.38f)/.40f).coerceIn(0f,1f)},
                        color=if(l.screen==Screen.Home)color else MaterialTheme.colorScheme.onBackground){
                        if(l.touch&&l.screen!=Screen.Home)l.host.window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        l.go(Screen.Home)
                    }
                }
            }
            if(middleWidth>1.dp){
                val spot=l.dockSpot
                Glass(Modifier.align(Alignment.CenterStart).offset(x=leftWidth+firstGap)
                    .width(middleWidth).height(button),radius=31.dp){
                    // Clip the small transitional shell; don't compose text
                    // into a narrow width or expose duplicate actionable nodes.
                    if(p>.48f&&middleWidth>=64.dp){
                        Row(Modifier.fillMaxSize().graphicsLayer{alpha=((p-.48f)/.42f).coerceIn(0f,1f)}
                            .clip(CircleShape).clickable{
                                if(l.touch)l.host.window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                if(spot==null)l.go(Screen.Shelf)
                                else l.openFromSpot(spot)
                            }.padding(horizontal=10.dp),
                            horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                            if(spot==null){
                                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                                    Text("下一段故事",fontSize=14.sp,fontWeight=FontWeight.Medium,color=mute,maxLines=1,
                                        overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                }
                            }else{
                                if(l.incognito)Icon(Icons.Rounded.AutoStories,"无痕阅读",modifier=Modifier.size(29.dp),tint=accent)
                                else Cover(l,spot.book,Modifier.size(29.dp,39.dp).clip(RoundedCornerShape(7.dp)))
                                Column(Modifier.weight(1f)){
                                    Text("正在阅读",color=accent,fontSize=10.sp,lineHeight=13.sp,maxLines=1)
                                    Text(spot.book.title,fontSize=13.sp,fontWeight=FontWeight.SemiBold,maxLines=1,
                                        overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    Text(spot.chapter.name,color=mute,fontSize=10.sp,lineHeight=12.sp,maxLines=1,
                                        overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            if(rightWidth>1.dp)Glass(Modifier.align(Alignment.CenterEnd).width(rightWidth).height(button),radius=31.dp){
                if(rightWidth>=44.dp)Tool(Icons.Rounded.Search,"搜索",Modifier.align(Alignment.Center)){
                    if(l.touch)l.host.window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    l.go(Screen.Search)
                }
            }
        }
    }
}

@Composable
private fun ExpandedDockTabs(l:Library,merged:Boolean){
    val tabs=listOf(Icons.Rounded.AutoAwesome to "推荐",Icons.Rounded.FavoriteBorder to "收藏",
        Icons.Rounded.Layers to "图源",Icons.Rounded.Settings to "设置")+
        if(merged)listOf(Icons.Rounded.Search to "搜索")else emptyList()
    val count=tabs.size
    val slot=rootTabs.indexOf(l.screen).coerceAtLeast(0)
    var drag by remember { mutableStateOf<Float?>(null) }
    var heldIndex by remember{mutableStateOf<Int?>(null)}
    var x by remember{mutableFloatStateOf(slot.toFloat())}
    val target=heldIndex?.toFloat()?:slot.toFloat()
    LaunchedEffect(target,drag!=null,l.reduce){
        if(drag==null){
            if(l.reduce)x=target else animate(x,target,animationSpec=spring(.97f,540f)){v,_->if(drag==null)x=v}
        }
    }
    val press by animateFloatAsState(if(drag!=null||heldIndex!=null) 1f else 0f,
        if(l.reduce) snap() else spring(.96f,570f),label="选项抬升")
    val color=MaterialTheme.colorScheme.primary
    fun choose(i:Int) {
        if(l.touch && i!=slot) l.host.window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        if(i==4)l.go(Screen.Search) else l.go(rootTabs[i])
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(5.dp).pointerInput(count){
        detectHorizontalDragGestures(
            onDragStart={drag=x},onDragCancel={drag=null;heldIndex=null},
            onDragEnd={drag?.let{choose(it.roundToInt().coerceIn(0,count-1))};drag=null;heldIndex=null}
        ){event,_->
            event.consume()
            val position=(event.position.x*count/size.width.coerceAtLeast(1)-.5f).coerceIn(0f,(count-1).toFloat())
            x=position;drag=position
        }
    }){
        val cell=maxWidth/count
        val lift=if(l.reduce)0.dp else (6*press).dp
        val shape=RoundedCornerShape(29.dp)
        Box(Modifier.offset(x=cell*x.coerceIn(0f,(count-1).toFloat())-lift/2,y=-(press).dp)
            .width(cell+lift).height(maxHeight+(2*press).dp)
            .clip(shape).background(Brush.linearGradient(listOf(color.copy(.13f),color.copy(.055f))))
            .border(.65.dp,Brush.linearGradient(listOf(Color.White.copy(.68f),color.copy(.11f))),shape))
        Row(Modifier.fillMaxSize()){
            tabs.forEachIndexed{i,t->
                val interaction=remember{MutableInteractionSource()}
                val held by interaction.collectIsPressedAsState()
                LaunchedEffect(held){if(held)heldIndex=i else if(heldIndex==i)heldIndex=null}
                val iconScale by animateFloatAsState(
                    if(l.reduce)1f else if(held).90f else if(i==x.roundToInt())1.04f else 1f,
                    if(l.reduce)snap()else spring(.97f,570f),label="导航图标")
                val active=i==x.roundToInt()
                val c=if(active)color else MaterialTheme.colorScheme.onBackground
                Column(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                    .clickable(interactionSource=interaction,indication=null){choose(i)},
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    val iconModifier=Modifier.size(23.dp).graphicsLayer{scaleX=iconScale;scaleY=iconScale}
                    if(i==3)GearGlyph(c,iconModifier) else Icon(t.first,null,tint=c,modifier=iconModifier)
                    Spacer(Modifier.height(2.dp))
                    Text(t.second,fontSize=11.sp,lineHeight=13.sp,color=c,
                        fontWeight=if(active)FontWeight.SemiBold else FontWeight.Medium,maxLines=1)
                }
            }
        }
    }
}
