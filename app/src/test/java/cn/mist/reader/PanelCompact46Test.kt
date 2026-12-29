package cn.mist.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Large and short viewports both need a real bounded content lane. The fixed
 * action row must never be measured below the scrollable content. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h460dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelCompact46Test {
    @get:Rule val ui = createComposeRule()

    @Test
    fun longBatchMenuScrollsWithFixedGeometryAndDeleteFooter() {
        ui.setContent {
            var shown by remember { mutableStateOf(true) }
            MaterialTheme(colorScheme = lightColorScheme()) {
                CompositionLocalProvider(ReduceMotion provides true) {
                    PanelOverlayHost {
                    if (shown) Panel(
                        "所选图源 · 20",
                        { shown = false },
                        footer = {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { shown = false }, modifier = Modifier.weight(1f)) { Text("取消") }
                                Button(onClick = { shown = false }, modifier = Modifier.weight(1f)) { Text("确认删除") }
                            }
                        },
                    ) {
                        repeat(24) {
                            Text("批量操作 $it", Modifier.fillMaxWidth().height(53.dp))
                        }
                    } else Text("处理完毕")
                    }
                }
            }
        }
        val surface = ui.onNodeWithTag("panel-surface")
        val footer = ui.onNodeWithTag("panel-footer")
        val title = ui.onNodeWithText("所选图源 · 20")
        title.assertIsDisplayed()
        footer.assertIsDisplayed()
        ui.onNodeWithText("确认删除").assertIsDisplayed()
        val initial = surface.getUnclippedBoundsInRoot()
        ui.onNodeWithText("批量操作 23").performScrollTo().assertIsDisplayed()
        title.assertIsDisplayed()
        footer.assertIsDisplayed()
        assertTrue(surface.getUnclippedBoundsInRoot() == initial)
        assertTrue(footer.getUnclippedBoundsInRoot().bottom <= initial.bottom)
        ui.onNodeWithText("批量操作 0").performScrollTo().assertIsDisplayed()
        repeat(2) { ui.onNodeWithTag("panel-body").performTouchInput { swipeDown() } }
        title.assertIsDisplayed()
        ui.onNodeWithText("确认删除").assertIsDisplayed().performClick()
        ui.onNodeWithText("处理完毕").assertIsDisplayed()
    }

    @Test
    fun boundedLazyDarkPanelRetainsFooterWithoutNestedScroll() {
        ui.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CompositionLocalProvider(ReduceMotion provides true) {
                    PanelOverlayHost {
                    Panel("章节列表", {}, scrollBody = false, footer = {
                        Button(onClick = {}, modifier = Modifier.fillMaxWidth()) { Text("确认章节") }
                    }) {
                        LazyColumn(Modifier.fillMaxWidth().testTag("bounded-list")) {
                            items((1..90).toList(), key = { it }) {
                                Text("第 $it 话", Modifier.fillMaxWidth().heightIn(min = 48.dp))
                            }
                        }
                    }
                    }
                }
            }
        }
        ui.onNodeWithTag("bounded-list").performScrollToIndex(89)
        ui.onNodeWithText("第 90 话").assertIsDisplayed()
        ui.onNodeWithText("章节列表").assertIsDisplayed()
        ui.onNodeWithText("确认章节").assertIsDisplayed()
        ui.onNodeWithTag("bounded-list").performScrollToIndex(0)
        ui.onNodeWithText("第 1 话").assertIsDisplayed()
        ui.onNodeWithText("确认章节").assertIsDisplayed()
    }
}
