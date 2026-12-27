package cn.mist.reader

import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.layer.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

private val Backdrop = staticCompositionLocalOf<GraphicsLayer?> { null }
private val Crystal = staticCompositionLocalOf { true }

@Composable
fun Layered(l: Library, body: @Composable () -> Unit, overlay: @Composable () -> Unit) {
    val layer = rememberGraphicsLayer()
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().drawWithContent {
                // Software canvases (screenshots and low-end devices) cannot draw RenderNodes.
                if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                } else drawContent()
            }
        ) {
            body()
        }
        CompositionLocalProvider(Backdrop provides layer, Crystal provides (l.lens && !l.reduce)) {
            overlay()
        }
    }
}

@android.annotation.TargetApi(31)
private fun frost(w: Float, h: Float, r: Float, strength: Float, lens: Boolean): RenderEffect? =
    runCatching {
            val blur =
                android.graphics.RenderEffect.createBlurEffect(
                    strength,
                    strength,
                    android.graphics.Shader.TileMode.CLAMP,
                )
            if (Build.VERSION.SDK_INT >= 33 && lens) {
                val shader =
                    android.graphics.RuntimeShader(
                        """
            uniform shader backdrop;
            uniform float2 extent;
            uniform float radius;
            half4 main(float2 p) {
                float2 local=p-extent;
                float2 axis=max(extent-float2(radius),float2(0.0));
                float2 rim=local-clamp(local,-axis,axis);
                float t=length(rim)/max(radius,1.0);
                float2 n=rim/max(1.0,length(rim));
                float edge=smoothstep(0.45,1.0,t);
                half4 c=backdrop.eval(p-n*edge*radius*0.39);
                float light=max(dot(n,float2(-0.54,-0.84)),0.0);
                return half4(mix(c.rgb,half3(c.a),half(light*edge*0.27)),c.a);
            }
        """
                    )
                shader.setFloatUniform("extent", w / 2, h / 2)
                shader.setFloatUniform("radius", min(r, min(w, h) / 2))
                android.graphics.RenderEffect.createChainEffect(
                        android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "backdrop"),
                        blur,
                    )
                    .asComposeRenderEffect()
            } else blur.asComposeRenderEffect()
        }
        .getOrNull()

@Composable
fun Glass(
    mod: Modifier = Modifier,
    reader: Boolean = false,
    radius: Dp = 32.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val layer = Backdrop.current
    val lens = Crystal.current
    val dark = MaterialTheme.colorScheme.background.luminance() < .4f
    val shape = RoundedCornerShape(radius)
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    var origin by remember { mutableStateOf(Offset.Zero) }
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    val effect =
        remember(bounds, lens, reader, density) {
            if (Build.VERSION.SDK_INT >= 31 && bounds.width > 0)
                frost(
                    bounds.width.toFloat(),
                    bounds.height.toFloat(),
                    density * radius.value,
                    density * (if (reader) 6f else 10f),
                    lens,
                )
            else null
        }
    val tint =
        if (reader) Color(0xff101322).copy(alpha = if (effect == null) .59f else .38f)
        else
            (if (dark) Color(0xff292934) else Color.White).copy(
                alpha = if (effect == null) .87f else .61f
            )
    Box(
        mod.shadow(9.dp, shape, ambientColor = Color(0x40261630), spotColor = Color(0x362a2035))
            .clip(shape)
            .onGloballyPositioned {
                origin = it.positionInRoot()
                bounds = it.size
            }
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(Color.White.copy(.72f), Color.White.copy(.10f), Color.White.copy(.45f))
                ),
                shape,
            )
    ) {
        if (layer != null && effect != null)
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer {
                        renderEffect = effect
                        clip = true
                    }
                    .drawBehind {
                    if (drawContext.canvas.nativeCanvas.isHardwareAccelerated)
                        translate(-origin.x, -origin.y) { drawLayer(layer) }
                }
            )
        Box(
            Modifier.matchParentSize()
                .background(tint)
                .background(
                    Brush.linearGradient(
                        listOf(Color.White.copy(.16f), Color.Transparent, Color(0x0ae9faff))
                    )
                )
        )
        content()
    }
}

@Composable
fun Tool(
    icon: ImageVector,
    title: String,
    mod: Modifier = Modifier,
    color: Color = LocalContentColor.current,
    action: () -> Unit,
) {
    IconButton(onClick = action, modifier = mod.size(44.dp)) {
        Icon(icon, title, tint = color, modifier = Modifier.size(23.dp))
    }
}

@Composable
fun Bubble(icon: ImageVector, label: String, action: () -> Unit) {
    Glass(Modifier.size(45.dp)) {
        Tool(icon, label, Modifier.align(Alignment.Center), action = action)
    }
}

val rootTabs = listOf(Screen.Home, Screen.Shelf, Screen.History, Screen.Settings)

@Composable
fun Dock(l: Library, mod: Modifier) {
    val tabs =
        listOf(
            Icons.Rounded.Home to "首页",
            Icons.Rounded.CollectionsBookmark to "书架",
            Icons.Rounded.History to "历史",
            Icons.Rounded.Settings to "设置",
        )
    val slot = rootTabs.indexOf(l.screen)
    var drag by remember { mutableStateOf<Float?>(null) }
    val x by
        animateFloatAsState(
            drag ?: slot.toFloat(),
            if (l.reduce) snap() else spring(.68f, 520f),
            label = "浮动选项",
        )
    val stretch by
        animateFloatAsState(
            if (drag != null) 1.13f else 1f,
            if (l.reduce) snap() else spring(.6f, 410f),
            label = "按压",
        )
    val color = MaterialTheme.colorScheme.primary
    fun choose(i: Int) {
        if (l.touch && i != slot)
            l.host.window.decorView.performHapticFeedback(
                android.view.HapticFeedbackConstants.VIRTUAL_KEY
            )
        l.go(rootTabs[i])
    }
    Column(
        mod.widthIn(max = 540.dp)
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        l.history.firstOrNull()?.let { r ->
            Glass(Modifier.fillMaxWidth(), radius = 23.dp) {
                Row(
                    Modifier.fillMaxWidth().clickable { l.open(r.book, true) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Cover(l, r.book, Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)))
                    Column(Modifier.weight(1f)) {
                        Line(r.book.title, true)
                        Small("继续阅读 · ${r.chapter.name} · 第 ${r.page+1} 页")
                    }
                    Icon(Icons.Rounded.MenuBook, "继续阅读", Modifier.padding(end = 10.dp))
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Glass(Modifier.weight(1f).height(66.dp)) {
                BoxWithConstraints(
                    Modifier.fillMaxSize().padding(5.dp).pointerInput(slot) {
                        detectHorizontalDragGestures(
                            onDragCancel = { drag = null },
                            onDragEnd = {
                                drag?.let { choose(it.roundToInt().coerceIn(0, 3)) }
                                drag = null
                            },
                        ) { e, _ ->
                            e.consume()
                            drag = (e.position.x * 4 / size.width - .5f).coerceIn(0f, 3f)
                        }
                    }
                ) {
                    val cell = maxWidth / 4
                    Box(
                        Modifier.offset(x = cell * x)
                            .width(cell)
                            .fillMaxHeight()
                            .graphicsLayer {
                                scaleX =
                                    if (l.reduce) 1f else stretch + min(.18f, abs(x - slot) * .12f)
                                scaleY = if (l.reduce) 1f else 2f - stretch
                            }
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        Color.White.copy(.28f),
                                        color.copy(.16f),
                                        color.copy(.08f),
                                    )
                                )
                            )
                            .border(.8.dp, Color.White.copy(.42f), CircleShape)
                    )
                    Row(Modifier.fillMaxSize()) {
                        tabs.forEachIndexed { i, t ->
                            val active = i == (drag?.roundToInt() ?: slot)
                            val c = if (active) color else MaterialTheme.colorScheme.onBackground
                            Column(
                                Modifier.weight(1f).fillMaxHeight().clip(CircleShape).clickable {
                                    choose(i)
                                },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Icon(t.first, null, tint = c, modifier = Modifier.size(23.dp))
                                Text(
                                    t.second,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = c,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
            Glass(Modifier.size(60.dp)) {
                Tool(Icons.Rounded.Search, "搜索", Modifier.align(Alignment.Center)) {
                    l.go(Screen.Search)
                }
            }
        }
    }
}
