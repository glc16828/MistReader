package cn.mist.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.graphics.layer.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class PanelRequest(
    val title: String,
    val close: () -> Unit,
    val containerColor: Color?,
    val contentColor: Color?,
    val colorScheme: ColorScheme?,
    val scrollBody: Boolean,
    val centered: Boolean,
    val heightFraction: Float?,
    val footer: (@Composable ColumnScope.() -> Unit)?,
    val showClose:Boolean,
    val closeDescription:String,
    val bodySpacing:Int,
    val body: @Composable ColumnScope.() -> Unit,
    // Reader uses its neutral dark theme and source screens have their own
    // haptics scope. Preserve the caller's locals even when hosted above Root.
    val locals: CompositionLocalContext,
)

private class PanelEntry(val request: State<PanelRequest>, val parent: PanelEntry?) {
    fun descendsFrom(other: PanelEntry): Boolean {
        var ancestor = parent
        while (ancestor != null) {
            if (ancestor === other) return true
            ancestor = ancestor.parent
        }
        return false
    }
}

private class PanelCoordinator {
    val entries = mutableStateListOf<PanelEntry>()
    fun register(entry: PanelEntry) {
        if (entry.parent == null || entry.parent in entries) entries.add(entry)
    }
    fun unregister(entry: PanelEntry) {
        // A route can disappear while one of its nested choice sheets is open.
        // Remove both atomically; never leave a stale nested panel over a new route.
        entries.removeAll { it === entry || it.descendsFrom(entry) }
    }
}

private val LocalPanelCoordinator = staticCompositionLocalOf<PanelCoordinator?> { null }
private val LocalPanelParent = staticCompositionLocalOf<PanelEntry?> { null }

/**
 * One activity-root popup layer instead of a second Window/Compose Dialog.
 * The old full-screen Dialog had independent size/inset and pointer routing
 * on recent Android releases. In this host the sheet's actual visible
 * viewport, touch coordinates, keyboard and underlying page share one
 * layout tree, and the sheet is a sibling of (never a child of) root scroll.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PanelOverlayHost(glassEnabled:Boolean=true,content: @Composable () -> Unit) {
    val coordinator = remember { PanelCoordinator() }
    val entries = coordinator.entries.toList()
    val active = entries.lastOrNull()
    val capture=glassEnabled&&active?.request?.value?.centered==true&&LocalView.current.isHardwareAccelerated
    // Release the GPU layer when the modal closes; it must never retain a
    // previous artwork or cover scene across normal navigation.
    val backdrop=if(capture)rememberGraphicsLayer() else null
    val cadence=remember(active){GlassCaptureCadence49()}
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val previous = remember { arrayOfNulls<PanelEntry>(1) }
    LaunchedEffect(active) {
        // Actions can close a sheet directly, not just through its close button.
        // Do not retain focus/keyboard from a dismissed or covered sheet.
        if (active != null || previous[0] != null) {
            focus.clearFocus(force = true)
            keyboard?.hide()
        }
        previous[0] = active
    }

    CompositionLocalProvider(LocalPanelCoordinator provides coordinator, LocalPanelParent provides null) {
        Box(Modifier.fillMaxSize().testTag("panel-host")) {
            Box(Modifier.fillMaxSize().then(if(backdrop!=null)Modifier.drawWithContent{
                // Record only while a centered modal is open, never during
                // ordinary reading/scrolling. The live background is drawn
                // normally between samples, and no separate window is used.
                val hardware=drawContext.canvas.nativeCanvas.isHardwareAccelerated
                if(cadence.shouldRecord(hardware,true,android.os.SystemClock.uptimeMillis(),
                        size.width.toInt(),size.height.toInt())){
                    backdrop.record { this@drawWithContent.drawContent() }
                    drawLayer(backdrop)
                }else drawContent()
            }else Modifier).then(
                if (active == null) Modifier
                else Modifier.clearAndSetSemantics { }
                    .focusProperties { enter = { FocusRequester.Cancel } }
                    .focusGroup()
            )) {
                // Existing Dock/reader backdrop capture uses static fallback
                // while the modal owns capture, avoiding nested display lists.
                CompositionLocalProvider(ModalBackdropCapture501 provides capture){content()}
            }
            // Retain covered panels in composition (their search/scroll state
            // must survive closing a nested chooser); only the top can receive
            // back, accessibility focus, scrim clicks or handle drag.
            for (entry in entries) key(entry) {
                val request = entry.request.value
                CompositionLocalProvider(request.locals) {
                    CompositionLocalProvider(LocalPanelParent provides entry) {
                        PanelLayer(request, entry === active,glassEnabled,backdrop)
                    }
                }
            }
        }
    }
}

/**
 * Declare a sheet at its logical call site; render it through PanelOverlayHost.
 * [scrollBody] false means caller supplies its own bounded LazyColumn/grid or
 * other scroller, never nested inside an unbounded outer vertical scroll.
 * Use [footer] for confirmation/save/cancel buttons that must stay visible.
 */
@Composable
fun Panel(
    title: String,
    close: () -> Unit,
    containerColor: Color? = null,
    contentColor: Color? = null,
    colorScheme: ColorScheme? = null,
    scrollBody: Boolean = true,
    centered: Boolean = false,
    heightFraction: Float? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    showClose:Boolean=true,
    closeDescription:String="关闭",
    bodySpacing:Int=0,
    body: @Composable ColumnScope.() -> Unit,
) {
    val coordinator = checkNotNull(LocalPanelCoordinator.current) { "Panel requires PanelOverlayHost" }
    val parent = LocalPanelParent.current
    val request = rememberUpdatedState(
        PanelRequest(title, close, containerColor, contentColor, colorScheme, scrollBody, centered, heightFraction,
            footer,showClose,closeDescription,bodySpacing,body, currentCompositionLocalContext)
    )
    val entry = remember(coordinator, parent) { PanelEntry(request, parent) }
    DisposableEffect(coordinator, entry) {
        coordinator.register(entry)
        onDispose { coordinator.unregister(entry) }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun PanelLayer(request: PanelRequest, active: Boolean,glassEnabled:Boolean,backdrop:GraphicsLayer?) {
    val feedback = FeedbackEnabled.current
    val reduced = ReduceMotion.current
    val view = LocalView.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val inputMode = LocalInputModeManager.current
    val latestClose by rememberUpdatedState(request.close)
    val closeFocus = remember { FocusRequester() }
    fun dismiss() {
        if (!active) return
        haptic(view,feedback)
        focus.clearFocus(force = true)
        keyboard?.hide()
        latestClose()
    }
    BackHandler(enabled = active) { dismiss() }
    LaunchedEffect(active) {
        // In touch mode avoid stealing focus from a subsequently tapped field.
        // With hardware keyboard navigation start inside the modal and trap exit.
        if (active && inputMode.inputMode == InputMode.Keyboard) {
            withFrameNanos { }
            if(request.showClose)closeFocus.requestFocus() else focus.moveFocus(FocusDirection.Next)
        }
    }

    MaterialTheme(colorScheme = request.colorScheme ?: MaterialTheme.colorScheme) {
        ModalGlassBackdrop501(if(request.centered&&glassEnabled)backdrop else null) {
            val interaction = remember { MutableInteractionSource() }
            val threshold = with(LocalDensity.current) { 72.dp.toPx() }
            val gesture = remember(threshold) { PanelHandleDrag45(threshold) }
            var dragOffset by remember { mutableFloatStateOf(0f) }
            var dragging by remember { mutableStateOf(false) }
            val translation by animateFloatAsState(dragOffset,
                if (reduced || dragging) snap() else spring(.96f, 560f),
                label = "面板拖拽返回")
            var entered by remember { mutableStateOf(reduced) }
            LaunchedEffect(Unit) { entered = true }
            val opacity by animateFloatAsState(if (entered) 1f else 0f,
                if (reduced) snap() else tween(140), label = "面板淡入")

            Box(Modifier.fillMaxSize().then(
                if (active) Modifier
                else Modifier.clearAndSetSemantics { }
                    .focusProperties { enter = { FocusRequester.Cancel } }
                    .focusGroup()
            )) {
                // A sibling scrim, not a gesture modifier on the panel parent.
                // It covers the full real activity (including screen gutters).
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .34f))
                    .focusProperties { canFocus = false }
                    .clickable(interactionSource = interaction, indication = null, enabled = active) {
                        dismiss()
                    }
                    .semantics { contentDescription = "关闭面板" }
                    .testTag("panel-scrim"))
                // The host is outside page safeDrawingPadding. Apply one union
                // here; actual window/IME constraints decide the body's size.
                // During immersive reading reserve transient bar gesture area
                // too, to prevent the last row from lying behind system UI.
                val safe = WindowInsets.safeDrawing.union(WindowInsets.ime)
                    .union(WindowInsets.navigationBarsIgnoringVisibility)
                    .union(WindowInsets.statusBarsIgnoringVisibility)
                BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(safe)
                    .clipToBounds().testTag(if (active) "panel-viewport" else "covered-panel-viewport")) {
                    val topGap = if (maxHeight >= 220.dp) 12.dp else 0.dp
                    val maxPanelHeight = (maxHeight - topGap).coerceAtLeast(0.dp)
                    val compact = maxPanelHeight < 240.dp
                    val handleHeight = if (compact) 16.dp else 30.dp
                    val bottomPadding = if (compact) 4.dp else if(request.centered) 18.dp else 12.dp
                    val horizontalPadding=if(request.centered) (if(compact)16.dp else 24.dp) else 19.dp
                    val shape = if(request.centered) RoundedCornerShape(28.dp) else RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp,
                        bottomStart = 24.dp, bottomEnd = 24.dp)
                    ModalPanelSurface501(
                        modifier = Modifier.align(if(request.centered) Alignment.Center else Alignment.BottomCenter)
                            .then(if(request.centered) Modifier.padding(horizontal=22.dp,vertical=6.dp).widthIn(max=400.dp) else Modifier.widthIn(max=640.dp))
                            .fillMaxWidth().then(request.heightFraction?.let { fraction ->
                                // A fixed reader viewport on ordinary screens; leave legible space
                                // for controls in short landscape/IME viewports.
                                val target=(maxHeight*fraction.coerceIn(.4f,.9f))
                                    .coerceAtLeast(minOf(maxPanelHeight,220.dp)).coerceAtMost(maxPanelHeight)
                                Modifier.height(target)
                            } ?: Modifier.heightIn(max = maxPanelHeight))
                            .testTag(if (active) "panel-surface" else "covered-panel-surface")
                            .semantics { if (active) paneTitle = request.title }
                            .focusProperties { exit = { FocusRequester.Cancel } }
                            .focusGroup()
                            // No sliding entrance/ancestor hit filter. Displayed
                            // bounds and gesture hit bounds match from opening.
                            // Only explicit handle drag applies a translation.
                            .graphicsLayer { translationY = translation; alpha = opacity },
                        request=request,glassEnabled=glassEnabled,shape=shape,
                    ) {
                        val actions = request.footer
                        val footerContent: (@Composable () -> Unit)? = if (actions == null) null else {
                            {
                                Column(Modifier.fillMaxWidth().clipToBounds().testTag("panel-footer")
                                    .padding(horizontal = horizontalPadding)
                                    .verticalScroll(rememberScrollState()), content = actions)
                            }
                        }
                        PanelLanes(
                            modifier = Modifier.fillMaxWidth().padding(bottom = bottomPadding),
                            centered=request.centered,
                            header = {
                                Column(Modifier.fillMaxWidth().testTag("panel-header")) {
                                    if(!request.centered) Box(Modifier.fillMaxWidth().height(handleHeight)
                                        .pointerInput(gesture, active) {
                                            if (!active) return@pointerInput
                                            detectVerticalDragGestures(
                                                onDragStart = {
                                                    gesture.start()
                                                    dragOffset = 0f
                                                    dragging = true
                                                },
                                                onDragCancel = {
                                                    gesture.end(cancelled = true)
                                                    dragging = false
                                                    dragOffset = 0f
                                                },
                                                onDragEnd = {
                                                    val shouldDismiss = gesture.end()
                                                    dragging = false
                                                    dragOffset = 0f
                                                    if (shouldDismiss) dismiss()
                                                },
                                                onVerticalDrag = { change, amount ->
                                                    change.consume()
                                                    dragOffset = gesture.move(amount)
                                                },
                                            )
                                        }.semantics { contentDescription = "下滑关闭" },
                                        contentAlignment = Alignment.Center) {
                                        Box(Modifier.width(34.dp).height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .55f)))
                                    }
                                    Row(Modifier.fillMaxWidth().padding(
                                        start=horizontalPadding,end=horizontalPadding,
                                        top=if(!request.centered)0.dp else if(compact)6.dp else 24.dp,
                                        bottom=if(!request.centered)0.dp else if(compact)8.dp else 16.dp
                                    ), verticalAlignment = Alignment.CenterVertically) {
                                        Text(request.title, Modifier.weight(1f),
                                            fontSize = if (compact) 18.sp else 20.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines=if(!request.centered)1 else if(compact)2 else 3,
                                            overflow = TextOverflow.Ellipsis)
                                        if(request.showClose)Tool(Icons.Rounded.Close,request.closeDescription,
                                            mod = Modifier.focusRequester(closeFocus), feedback=false, action = ::dismiss)
                                    }
                                }
                            },
                            body = {
                                // A single scroller, measured against the exact
                                // remaining finite lane. Its tail padding is
                                // inside the scroll, so the final row clears the
                                // rounded edge rather than ending under it.
                                Column(Modifier.fillMaxWidth().clipToBounds().testTag("panel-body")
                                    .padding(horizontal = horizontalPadding)
                                    .then(if (request.scrollBody) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                                    .padding(bottom = if (compact) 6.dp else if(request.centered) 8.dp else 12.dp),
                                    verticalArrangement=Arrangement.spacedBy(request.bodySpacing.dp),
                                    content = request.body)
                            },
                            footer = footerContent,
                        )
                    }
                }
            }
        }
    }
}

/** A centered confirmation is actual shared glass when enabled. Explicitly
 * suppress empty-area hit-through (Surface supplies this automatically for
 * ordinary sheets) so tapping unused modal space cannot dismiss it. */
@Composable
private fun ModalPanelSurface501(
    modifier:Modifier,request:PanelRequest,glassEnabled:Boolean,
    shape:RoundedCornerShape,content:@Composable ()->Unit,
){
    if(request.centered&&glassEnabled&&request.containerColor==null){
        CompositionLocalProvider(LocalContentColor provides
            (request.contentColor?:MaterialTheme.colorScheme.onSurface)){
            Glass(modifier.pointerInput(Unit){
                awaitPointerEventScope{while(true)awaitPointerEvent()}
            },radius=28.dp,panel=true,modal=true,content={Box(Modifier.fillMaxWidth().testTag("centered-glass-material")){content()}})
        }
    }else{
        Surface(modifier=modifier,
            color=request.containerColor?:MaterialTheme.colorScheme.surface.copy(
                alpha=if(request.centered||!glassEnabled)1f else .98f),
            contentColor=request.contentColor?:MaterialTheme.colorScheme.onSurface,
            tonalElevation=0.dp,shape=shape,
            border=if(request.containerColor==null)null else BorderStroke(
                .6.dp,(request.contentColor?:MaterialTheme.colorScheme.onSurface).copy(alpha=.18f)),
            content={if(request.centered)Box(Modifier.fillMaxWidth().testTag("centered-solid-material")){content()} else content()})
    }
}

/**
 * Measure fixed header/footer first, then the actual bounded scroll body.
 * Unlike nested Column weights/heightIn inside a second Window, this
 * explicitly reserves a body lane even in a short keyboard viewport.
 * The whole sheet wraps compact content, and never exceeds the provided
 * height. Large footer content can itself scroll in extreme short windows.
 */
@Composable
private fun PanelLanes(
    modifier: Modifier,
    centered:Boolean,
    header: @Composable () -> Unit,
    body: @Composable () -> Unit,
    footer: (@Composable () -> Unit)?,
) {
    Layout(
        modifier = modifier,
        content = {
            Box(Modifier.fillMaxWidth()) { header() }
            Box(Modifier.fillMaxWidth()) { body() }
            if (footer != null) Box(Modifier.fillMaxWidth()) { footer() }
        },
    ) { measurables, constraints ->
        require(constraints.hasBoundedHeight && constraints.hasBoundedWidth) { "Panel host must provide a viewport" }
        val width = constraints.maxWidth
        val available = constraints.maxHeight
        fun lane(height: Int) = Constraints(minWidth = width, maxWidth = width,
            minHeight = 0, maxHeight = height.coerceAtLeast(0))
        // Long titles wrap, but reserve room for body/actions on short,
        // large-font or IME-reduced screens so the modal stays operable.
        val headerMax=if(centered)
            (available-minOf(88.dp.roundToPx(),available/2)).coerceAtLeast(0)
            else available
        val head = measurables[0].measure(lane(headerMax))
        val remaining = (available - head.height).coerceAtLeast(0)
        val minBody = minOf(44.dp.roundToPx(), remaining / 3)
        val foot = if (measurables.size == 3) measurables[2].measure(lane(remaining - minBody)) else null
        val middle = measurables[1].measure(lane(remaining - (foot?.height ?: 0)))
        val height = (head.height + middle.height + (foot?.height ?: 0))
            .coerceIn(constraints.minHeight, available)
        layout(width, height) {
            head.placeRelative(0, 0)
            middle.placeRelative(0, head.height)
            foot?.placeRelative(0, head.height + middle.height)
        }
    }
}
