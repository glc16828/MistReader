package cn.mist.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceModal501DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<Main>()

    @Test fun sourceSwipeDeleteAndEditUseCenteredGlassWithSafeFooter(){
        ui.waitUntil(30_000){ui.activity.lib.ready}
        val p=Provider(mapOf("bookSourceName" to "图源弹窗测试","bookSourceUrl" to "https://fixture.invalid"),false)
        lateinit var before:List<Provider>
        var quality=0
        ui.runOnIdle{
            val l=ui.activity.lib
            before=l.providers
            quality=l.host.appearance.quality
            l.host.appearance.selectQuality(0)
            l.providers=listOf(p)
            l.go(Screen.Sources)
        }
        fun openAction(label:String){
            ui.onNodeWithTag("source-row:${p.id}").performTouchInput{
                swipe(start=Offset(width*.86f,height*.50f),end=Offset(width*.12f,height*.50f),durationMillis=400)
            }
            ui.onNodeWithText(label,substring=false).assertIsDisplayed().performClick()
        }
        fun centered(){
            val viewport=ui.onNodeWithTag("panel-viewport").getUnclippedBoundsInRoot()
            val modal=ui.onNodeWithTag("panel-surface").getUnclippedBoundsInRoot()
            val body=ui.onNodeWithTag("panel-body").getUnclippedBoundsInRoot()
            assertTrue("modal must be centered", kotlin.math.abs(((modal.top+modal.bottom)-(viewport.top+viewport.bottom)).value)<4f)
            assertTrue("body should lie inside the card",body.top>=modal.top&&body.bottom<=modal.bottom)
            val header=ui.onNodeWithTag("panel-header").getUnclippedBoundsInRoot()
            assertTrue("header must have inner spacing",header.bottom-header.top>=44.dp)
        }
        try{
            openAction("删除")
            ui.onNodeWithTag("centered-glass-material").assertIsDisplayed()
            centered()
            ui.onNodeWithText("删除 1 个图源？").assertIsDisplayed()
            ui.onNodeWithContentDescription("关闭窗口").assertDoesNotExist()
            ui.onNodeWithText("取消").performClick()
            ui.runOnIdle{assertEquals(listOf(p),ui.activity.lib.providers)}
            openAction("编辑")
            ui.onNodeWithTag("centered-glass-material").assertIsDisplayed()
            centered()
            ui.onNodeWithText("编辑图源").assertIsDisplayed()
            ui.onNodeWithText("图源弹窗测试").assertExists()
            ui.onNodeWithText("分组（多个用逗号隔开）").performScrollTo()
            ui.onNodeWithTag("source-edit-remark").performScrollTo().performClick().performTextInput("fixture")
            ui.onNodeWithText("保存").assertIsDisplayed()
            ui.onNodeWithText("取消").performClick()
            ui.runOnIdle{
                assertEquals(listOf(p),ui.activity.lib.providers)
                ui.activity.lib.host.appearance.selectQuality(2)
            }
            openAction("删除")
            ui.onNodeWithTag("centered-solid-material").assertIsDisplayed()
            ui.onNodeWithTag("centered-glass-material").assertDoesNotExist()
            ui.onNodeWithText("取消").performClick()
        }finally{
            ui.runOnIdle{
                ui.activity.lib.providers=before
                ui.activity.lib.host.appearance.selectQuality(quality)
                ui.activity.lib.go(Screen.Home)
            }
        }
    }

    @Test fun advancedRuleEditorIsASeparateFullViewport(){
        ui.waitUntil(30_000){ui.activity.lib.ready}
        val p=Provider(mapOf("bookSourceName" to "规则编辑测试","bookSourceUrl" to "https://fixture.invalid"),false)
        lateinit var before:List<Provider>
        ui.runOnIdle{
            before=ui.activity.lib.providers
            ui.activity.lib.providers=listOf(p)
            ui.activity.lib.go(Screen.Sources)
        }
        try{
            ui.onNodeWithTag("source-row:${p.id}").performClick()
            ui.onNodeWithContentDescription("更多").performClick()
            ui.onNodeWithText("编辑图源").performClick()
            ui.onNodeWithText("编辑原生规则").performScrollTo().performClick()
            ui.onNodeWithTag("source-rule-editor").assertIsDisplayed()
            ui.onNodeWithTag("panel-surface").assertDoesNotExist()
            ui.onNodeWithTag("source-browse-page").assertDoesNotExist()
            ui.onNodeWithText("制源调试器").performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription("关闭",substring=false).performClick()
            ui.onNodeWithTag("source-browse-page").assertIsDisplayed()
        }finally{
            ui.runOnIdle{
                ui.activity.lib.providers=before
                ui.activity.lib.go(Screen.Home)
            }
        }
    }
}
