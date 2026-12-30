package cn.mist.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.ui.Alignment
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private fun ComposeContentTestRule.fullRow(label: String, listTag: String): Boolean {
    return runCatching {
        val row = onNodeWithText(label).assertIsDisplayed().getUnclippedBoundsInRoot()
        val clip = onNodeWithTag(listTag).getUnclippedBoundsInRoot()
        row.top >= clip.top - 1.dp && row.bottom <= clip.bottom + 1.dp
    }.getOrDefault(false)
}

// Only real injected touch motions, never semantics scrollToIndex/scrollTo.
private fun ComposeContentTestRule.swipeList(tag: String, up: Boolean) {
    onNodeWithTag(tag).performTouchInput {
        val low = Offset(width * .51f, height * .79f)
        val high = Offset(width * .51f, height * .20f)
        swipe(start = if (up) low else high, end = if (up) high else low, durationMillis = 420)
    }
    waitForIdle()
}

private fun ComposeContentTestRule.reachByTouch(label: String, listTag: String, up: Boolean) {
    repeat(32) {
        if (fullRow(label, listTag)) return
        swipeList(listTag, up)
    }
    assertTrue("Real swipe never exposed the complete row: $label", fullRow(label, listTag))
}

@RunWith(AndroidJUnit4::class)
class PanelGesture47DeviceTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun recommendationPickerRealSwipesEndToEndAndCannotDismissAtEdges() {
        val providers = (0..39).map {
            Provider(mapOf("bookSourceName" to "测试图源 $it",
                "bookSourceUrl" to "https://source$it.invalid"), active = true)
        }
        var selected = ""
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(ReduceMotion provides true) {
                    val host=remember{GlassMenuHost()}
                    Box(Modifier.fillMaxSize()){
                        CompositionLocalProvider(LocalGlassMenu provides host){
                            Box(Modifier.align(Alignment.TopEnd)){
                                HeaderMenu49(Icons.Rounded.Layers,"切换推荐图源",tag="recommendation-picker-list"){
                                    recommendationActions49(providers,providers[0].id,{}){selected=it.name}
                                }
                            }
                        }
                        AnchoredGlassMenu(host,Modifier.matchParentSize())
                    }
                }
            }
        }
        ui.onNodeWithContentDescription("切换推荐图源").performClick()
        val initial = ui.onNodeWithTag("glass-menu-surface").getUnclippedBoundsInRoot()
        assertTrue((initial.bottom-initial.top)<=292.dp)
        assertTrue(ui.fullRow("测试图源 0", "recommendation-picker-list"))
        assertTrue(!ui.fullRow("测试图源 39", "recommendation-picker-list"))
        ui.reachByTouch("测试图源 39", "recommendation-picker-list", true)
        repeat(2) { ui.swipeList("recommendation-picker-list", true) }
        ui.reachByTouch("测试图源 0", "recommendation-picker-list", false)
        repeat(2) { ui.swipeList("recommendation-picker-list", false) }
        assertEquals(initial, ui.onNodeWithTag("glass-menu-surface").getUnclippedBoundsInRoot())
        ui.onNodeWithText("测试图源 0").performClick()
        ui.runOnIdle { assertEquals("测试图源 0", selected) }
        ui.onNodeWithTag("glass-menu-surface").assertDoesNotExist()
    }

    @Test fun sourceCategoryRealSwipesAndSelection() {
        val groups = (0..34).map { "测试分组 $it" }
        var selected = ""
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(ReduceMotion provides true) {
                    val host=remember{GlassMenuHost()}
                    Box(Modifier.fillMaxSize()){
                        CompositionLocalProvider(LocalGlassMenu provides host){
                            Box(Modifier.align(Alignment.TopEnd)){
                                HeaderMenu49(Icons.Rounded.ExpandMore,"分类",display="全部",tag="source-category-list"){
                                    sourceCategoryActions49(35,emptyMap(),groups,groups.associateWith{1},null,null){_,group->
                                        selected=group.orEmpty()
                                    }
                                }
                            }
                        }
                        AnchoredGlassMenu(host,Modifier.matchParentSize())
                    }
                }
            }
        }
        ui.onNodeWithContentDescription("分类").performClick()
        val initial = ui.onNodeWithTag("glass-menu-surface").getUnclippedBoundsInRoot()
        assertTrue((initial.bottom-initial.top)<=292.dp)
        assertTrue(!ui.fullRow("测试分组 34", "source-category-list"))
        ui.reachByTouch("测试分组 34", "source-category-list", true)
        repeat(2) { ui.swipeList("source-category-list", true) }
        assertEquals(initial, ui.onNodeWithTag("glass-menu-surface").getUnclippedBoundsInRoot())
        ui.onNodeWithText("测试分组 34").performClick()
        ui.runOnIdle { assertEquals("测试分组 34", selected) }
        ui.onNodeWithTag("glass-menu-surface").assertDoesNotExist()
    }

    @Test fun fixedFooterAndNestedDarkPanelRemainAccessibleWithInput() {
        val dark = darkColorScheme()
        var nestedThemeMatches = false
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(ReduceMotion provides true) {
                    PanelOverlayHost {
                        var shown by remember { mutableStateOf(true) }
                        // Caller-local theme must survive both registrations.
                        MaterialTheme(colorScheme = dark) {
                            if (shown) Panel("外层", { shown = false }, footer = {
                                Button(onClick = { shown = false }, modifier = Modifier.fillMaxWidth()) {
                                    Text("确认")
                                }
                            }) {
                                var nested by remember { mutableStateOf(false) }
                                Button(onClick = { nested = true }) { Text("打开子面板") }
                                repeat(35) { Text("操作 $it", Modifier.fillMaxWidth().height(50.dp)) }
                                if (nested) Panel("子面板", { nested = false }, footer = {
                                    Button(onClick = { nested = false }) { Text("保存") }
                                }) {
                                    val colors = MaterialTheme.colorScheme
                                    SideEffect { nestedThemeMatches = colors.surface == dark.surface }
                                    var value by remember { mutableStateOf("") }
                                    OutlinedTextField(value, { value = it }, modifier = Modifier.testTag("nested-input"),
                                        label = { Text("名称") })
                                    repeat(20) { Text("子操作 $it", Modifier.fillMaxWidth().height(55.dp)) }
                                }
                            }
                        }
                        if (!shown) Text("完成")
                    }
                }
            }
        }
        ui.onNodeWithText("打开子面板").performClick()
        ui.onNodeWithText("子面板").assertIsDisplayed()
        ui.runOnIdle { assertTrue(nestedThemeMatches) }
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("子面板").assertDoesNotExist()
        ui.onNodeWithText("外层").assertIsDisplayed()
        ui.onNodeWithText("打开子面板").performClick()
        ui.onNodeWithTag("nested-input").performClick().performTextInput("fixture")
        ui.onNodeWithText("保存").assertIsDisplayed()
        val bounds = ui.onNodeWithTag("panel-surface").getUnclippedBoundsInRoot()
        val save = ui.onNodeWithText("保存").getUnclippedBoundsInRoot()
        assertTrue(save.bottom <= bounds.bottom)
        ui.onNodeWithText("保存").performClick()
        ui.onNodeWithText("子面板").assertDoesNotExist()
        ui.reachByTouch("操作 34", "panel-body", true)
        ui.onNodeWithText("确认").assertIsDisplayed()
        ui.onNodeWithText("确认").performClick()
        ui.onNodeWithText("完成").assertIsDisplayed()
    }
}

@RunWith(AndroidJUnit4::class)
class PanelReader47DeviceTest {
    @get:Rule val ui = createAndroidComposeRule<Main>()

    @Test fun actualReaderSettingsLastRowAndNestedChoiceNeverClipOrDismiss() {
        ui.waitUntil(45_000) { ui.activity.lib.ready }
        ui.runOnIdle {
            ui.activity.lib.screen = Screen.Reader
            ui.activity.lib.sheet = "reading-settings"
        }
        ui.onNodeWithText("阅读设置").assertIsDisplayed()
        ui.reachByTouch("音量键翻页", "panel-body", true)
        repeat(2) { ui.swipeList("panel-body", true) }
        ui.onNodeWithText("阅读设置").assertIsDisplayed()
        assertTrue(ui.fullRow("音量键翻页", "panel-body"))
        // Toggle row extent, not merely title text, must also be on screen.
        val row = ui.onNode(hasText("音量键翻页") and hasClickAction()).getUnclippedBoundsInRoot()
        val body = ui.onNodeWithTag("panel-body").getUnclippedBoundsInRoot()
        assertTrue(row.bottom <= body.bottom + 1.dp)
        ui.reachByTouch("阅读背景", "panel-body", false)
        repeat(2) { ui.swipeList("panel-body", false) }
        ui.onNodeWithText("阅读背景").performClick()
        ui.onNodeWithText("纯黑").assertIsDisplayed()
        ui.onNodeWithContentDescription("关闭", substring = false).performClick()
        ui.onNodeWithText("阅读设置").assertIsDisplayed()
        ui.onNodeWithTag("covered-panel-surface").assertDoesNotExist()
        ui.onNodeWithContentDescription("关闭", substring = false).performClick()
        ui.onNodeWithTag("panel-surface").assertDoesNotExist()
        ui.runOnIdle { ui.activity.lib.screen = Screen.Home }
    }
}
