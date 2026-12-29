package cn.mist.reader

import android.view.HapticFeedbackConstants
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/**
 * Stable secondary sheet: a detached dialog provides back/focus handling and
 * bounds. The panel itself has no nested-scroll connection or parent swipeable
 * modifier. A LazyColumn/scrollable child is always free to scroll to either
 * boundary without resizing or dismissing its parent. Only the handle drags.
 *
 * Keep the detached material static: the activity RenderNode is not available
 * to this window, and live sampling while list items scroll wastes GPU work.
 */
@Composable
fun Panel(
    title: String,
    close: () -> Unit,
    containerColor: Color? = null,
    contentColor: Color? = null,
    colorScheme: ColorScheme? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val feedback = FeedbackEnabled.current
    val ownerView = LocalView.current
    val reduced = ReduceMotion.current
    val latestClose by rememberUpdatedState(close)
    fun dismissWithFeedback() {
        if (feedback) ownerView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        latestClose()
    }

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
        SideEffect {
            view.isHapticFeedbackEnabled = feedback
            // The explicit scrim below provides exactly one dim layer.
            window?.setDimAmount(0f)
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
                    BoxWithConstraints(
                        Modifier.fillMaxSize().statusBarsPadding().imePadding(),
                    ) {
                        // Leave a small outside-dismiss target even for long
                        // lists and landscape; the body gets bounded height.
                        val maxPanelHeight = (maxHeight - 16.dp).coerceAtLeast(0.dp)
                        AnimatedVisibility(
                            visible = entered,
                            modifier = Modifier.align(Alignment.BottomCenter),
                            enter = if (reduced) EnterTransition.None else slideInVertically(
                                animationSpec = tween(220), initialOffsetY = { it },
                            ) + fadeIn(tween(170)),
                            exit = ExitTransition.None,
                        ) {
                            val shape = RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp)
                            Surface(
                                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                                    .heightIn(max = maxPanelHeight)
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
                                Column(Modifier.fillMaxWidth()) {
                                    Box(
                                        Modifier.fillMaxWidth().height(32.dp)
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
                                    Column(
                                        inset.fillMaxWidth()
                                            .navigationBarsPadding().padding(bottom = 20.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                title,
                                                Modifier.weight(1f),
                                                fontSize = 21.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Tool(Icons.Rounded.Close, "关闭", action = ::dismissWithFeedback)
                                        }
                                        body()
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
