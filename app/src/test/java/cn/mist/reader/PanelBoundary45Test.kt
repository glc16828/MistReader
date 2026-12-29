package cn.mist.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelBoundary45Test {
    @get:Rule val ui = createComposeRule()

    private fun panel(dark: Boolean) {
        ui.setContent {
            var shown by remember { mutableStateOf(true) }
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                CompositionLocalProvider(ReduceMotion provides true) {
                    PanelOverlayHost {
                    if (shown) Panel("切换推荐图源", { shown = false }, scrollBody = false) {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp).testTag("switch-list")) {
                            items((0 until 40).toList(), key = { it }) {
                                Text("测试图源 $it", Modifier.fillMaxWidth().height(56.dp))
                            }
                        }
                    }
                    else Text("面板已关闭")
                    }
                }
            }
        }
    }

    @Test
    fun listOverscrollAtBothBoundsDoesNotDismiss() {
        panel(dark = false)
        val list = ui.onNodeWithTag("switch-list")
        val title = ui.onNodeWithText("切换推荐图源")
        list.performScrollToIndex(39)
        list.performTouchInput { swipeUp() }
        title.assertIsDisplayed()
        list.performScrollToIndex(0)
        // The gesture that used to transfer to the bottom-sheet drag state.
        repeat(2) { list.performTouchInput { swipeDown() } }
        title.assertIsDisplayed()
        ui.onNodeWithText("测试图源 0").assertIsDisplayed()
        ui.onNodeWithContentDescription("关闭", substring = false).performClick()
        title.assertDoesNotExist()
        ui.onNodeWithText("面板已关闭").assertIsDisplayed()
    }

    @Test
    fun explicitHandleCanDismissDarkPanel() {
        panel(dark = true)
        ui.onNodeWithText("切换推荐图源").assertIsDisplayed()
        // Explicit drag starts on the handle and leaves its bounds.
        ui.onNodeWithContentDescription("下滑关闭", substring = false).performTouchInput {
            swipe(start = center, end = center.copy(y = center.y + 220f))
        }
        ui.onNodeWithText("面板已关闭").assertIsDisplayed()
    }
}
