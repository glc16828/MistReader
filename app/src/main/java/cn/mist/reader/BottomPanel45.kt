package cn.mist.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.HapticFeedbackConstants
import android.view.Window
import android.view.WindowInsets as PlatformInsets
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** App route's intended bar visibility, also propagated to a nested panel.
 * Never infer a hidden/visible bar from the new dialog before it is laid out. */
internal data class PanelHostBars(val statusVisible: Boolean, val navigationVisible: Boolean)
internal val LocalPanelHostBars = staticCompositionLocalOf<PanelHostBars?> { null }

private fun Context.panelActivity(): Activity? {
    var context = this
    while (true) {
        if (context is Activity) return context
        if (context !is ContextWrapper || context.baseContext === context) return null
        context = context.baseContext
    }
}

private fun Window.applyPanelChrome(statusVisible: Boolean, navigationVisible: Boolean,
                                    statusDarkIcons: Boolean, navigationDarkIcons: Boolean) {
    // Dialog uses its own Window, not Main's Window. Without explicit chrome,
    // a light status bar background/theme can receive white icon defaults.
    WindowCompat.setDecorFitsSystemWindows(this, false)
    statusBarColor = android.graphics.Color.TRANSPARENT
    navigationBarColor = android.graphics.Color.TRANSPARENT
    isStatusBarContrastEnforced = false
    isNavigationBarContrastEnforced = false
    setDimAmount(0f)
    val controller = WindowCompat.getInsetsController(this, decorView)
    controller.isAppearanceLightStatusBars = statusDarkIcons
    controller.isAppearanceLightNavigationBars = navigationDarkIcons
    if (!statusVisible || !navigationVisible) {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    } else controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
    if (statusVisible) controller.show(WindowInsetsCompat.Type.statusBars())
    else controller.hide(WindowInsetsCompat.Type.statusBars())
    if (navigationVisible) controller.show(WindowInsetsCompat.Type.navigationBars())
    else controller.hide(WindowInsetsCompat.Type.navigationBars())
}

/**
 * Detached, bounded secondary sheet. The one scroller belongs only to the
 * body (or to an explicitly scrollable caller). Header and optional action
 * footer are measured before the weighted body, so a large list, the IME,
 * landscape, or a large font cannot push primary buttons below the window.
 * Only the handle owns a dismiss gesture; list overscroll isn't intercepted.
 *
 * A lazy list/grid or custom scrollable child must use scrollBody=false,
 * since nesting a lazy vertical list in an unbounded outer scroll is invalid.
 * Use footer for fixed confirmation/save/cancel actions after long content.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Panel(
    title: String,
    close: () -> Unit,
    containerColor: Color? = null,
    contentColor: Color? = null,
    colorScheme: ColorScheme? = null,
    scrollBody: Boolean = true,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val feedback = FeedbackEnabled.current
    val ownerView = LocalView.current
    val reduced = ReduceMotion.current
    val latestClose by rememberUpdatedState(close)
    val ownerDialogWindow = (ownerView.parent as? DialogWindowProvider)?.window
    val ownerWindow = ownerDialogWindow ?: ownerView.context.panelActivity()?.window
    val hostBars = LocalPanelHostBars.current
    val ownerInsets = ownerView.rootWindowInsets
    val statusVisible = hostBars?.statusVisible ?: ownerInsets?.isVisible(PlatformInsets.Type.statusBars()) ?: true
    val navigationVisible = hostBars?.navigationVisible ?: ownerInsets?.isVisible(PlatformInsets.Type.navigationBars()) ?: true
    // The status bar lies over the underlying page and dim layer, not the
    // reader panel's color scheme. Preserve the owning window's contrast.
    val fallbackDarkIcons = MaterialTheme.colorScheme.background.luminance() > .55f
    val ownerController = ownerWindow?.let { WindowCompat.getInsetsController(it, it.decorView) }
    // A regular app page has a known theme background. For immersive reader
    // pages or a nested dialog, use the live owner's contrast instead.
    val inheritContrast = ownerDialogWindow != null || hostBars?.navigationVisible == false
    val statusDarkIcons = if (inheritContrast)
        ownerController?.isAppearanceLightStatusBars ?: fallbackDarkIcons else fallbackDarkIcons
    val navigationDarkIcons = if (inheritContrast)
        ownerController?.isAppearanceLightNavigationBars ?: fallbackDarkIcons else fallbackDarkIcons

    Dialog(
        onDismissRequest = { latestClose() },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false, // Explicit scrim; full-window Dialog.
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        fun dismissWithFeedback() {
            if (feedback) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            latestClose()
        }
        SideEffect { view.isHapticFeedbackEnabled = feedback }
        // Apply only when the target chrome changes. Reassert after the Dialog
        // gains focus: Dialog's own Window setup runs before these preferences.
        LaunchedEffect(window, statusVisible, navigationVisible, statusDarkIcons, navigationDarkIcons) {
            window?.applyPanelChrome(statusVisible, navigationVisible, statusDarkIcons, navigationDarkIcons)
            withFrameNanos { }
            window?.applyPanelChrome(statusVisible, navigationVisible, statusDarkIcons, navigationDarkIcons)
        }
        MaterialTheme(colorScheme = colorScheme ?: MaterialTheme.colorScheme) {
            StaticGlass {
                val interaction = remember { MutableInteractionSource() }
                val threshold = with(LocalDensity.current) { 72.dp.toPx() }
                val gesture = remember(threshold) { PanelHandleDrag45(threshold) }
                var dragOffset by remember { mutableFloatStateOf(0f) }
                var dragging by remember { mutableStateOf(false) }
                val translation by animateFloatAsState(
                    dragOffset,
                    if (reduced || dragging) snap() else spring(.96f, 560f),
                    label = "面板拖拽返回",
                )
                var entered by remember { mutableStateOf(reduced) }
                LaunchedEffect(Unit) { entered = true }

                Box(Modifier.fillMaxSize()) {
                    // A sibling scrim, not a clickable ancestor: list and
                    // panel input cannot bubble into outside-dismiss actions.
                    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .34f))
                        .clickable(interactionSource = interaction, indication = null) {
                            dismissWithFeedback()
                        }.semantics { contentDescription = "关闭面板" })
                    // Measure in the dialog's ACTUAL remaining viewport, not
                    // the Activity's configured screen height. Union all
                    // system and IME insets once so they are never double-
                    // counted; reserve the transient navigation gesture area
                    // even for immersive reader sheets.
                    val safe = WindowInsets.safeDrawing.union(WindowInsets.ime)
                        .union(WindowInsets.navigationBarsIgnoringVisibility)
                        .union(WindowInsets.statusBarsIgnoringVisibility)
                    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(safe).clipToBounds()) {
                        val topGap = if (maxHeight >= 200.dp) 12.dp else 0.dp
                        val maxPanelHeight = (maxHeight - topGap).coerceAtLeast(0.dp)
                        val compact = maxPanelHeight < 240.dp
                        val handleHeight = if (compact) 18.dp else 32.dp
                        val bottomPadding = if (compact) 5.dp else 14.dp
                        AnimatedVisibility(
                            visible = entered,
                            modifier = Modifier.align(Alignment.BottomCenter),
                            enter = if (reduced) EnterTransition.None else slideInVertically(
                                animationSpec = tween(220), initialOffsetY = { it },
                            ) + fadeIn(tween(170)),
                            exit = ExitTransition.None,
                        ) {
                            val shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp,
                                bottomStart = 24.dp, bottomEnd = 24.dp)
                            Surface(
                                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                                    .heightIn(max = maxPanelHeight)
                                    .testTag("panel-surface")
                                    .graphicsLayer { translationY = translation }
                                    // Inert panel areas also block hits to the sibling scrim.
                                    // Never consume here: interactive children own their input.
                                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                                color = containerColor ?: MaterialTheme.colorScheme.surface.copy(alpha = .98f),
                                contentColor = contentColor ?: MaterialTheme.colorScheme.onSurface,
                                tonalElevation = 0.dp,
                                shape = shape,
                                border = if (containerColor == null) null else BorderStroke(
                                    .6.dp, (contentColor ?: MaterialTheme.colorScheme.onSurface).copy(alpha = .18f),
                                ),
                            ) {
                                Column(Modifier.fillMaxWidth().padding(bottom = bottomPadding)) {
                                    Box(
                                        Modifier.fillMaxWidth().height(handleHeight)
                                            .pointerInput(gesture) {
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
                                                        if (shouldDismiss) dismissWithFeedback()
                                                    },
                                                    onVerticalDrag = { change, amount ->
                                                        change.consume()
                                                        dragOffset = gesture.move(amount)
                                                    },
                                                )
                                            }
                                            .semantics { contentDescription = "下滑关闭" },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            Modifier.width(34.dp).height(4.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .55f)),
                                        )
                                    }
                                    Row(inset.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            title,
                                            Modifier.weight(1f),
                                            fontSize = if (compact) 18.sp else 20.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Tool(Icons.Rounded.Close, "关闭", action = ::dismissWithFeedback)
                                    }
                                    // Column measures non-weight children (header and footer)
                                    // first. The scrolling interior gets only the leftover
                                    // finite height. fill=false retains compact short panels.
                                    Column(
                                        Modifier.weight(1f, fill = false).fillMaxWidth()
                                            .testTag("panel-body")
                                            .padding(horizontal = 19.dp)
                                            .then(if (scrollBody) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                                        content = body,
                                    )
                                    if (footer != null) {
                                        // A footer should usually be only one or two
                                        // controls. In an extreme low letterboxed
                                        // viewport it remains scrollable rather than cut off.
                                        Column(Modifier.fillMaxWidth().testTag("panel-footer")
                                            .padding(horizontal = 19.dp)
                                            .heightIn(max = (maxPanelHeight - handleHeight - 44.dp - bottomPadding)
                                                .coerceAtLeast(0.dp))
                                            .verticalScroll(rememberScrollState()), content = footer)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
