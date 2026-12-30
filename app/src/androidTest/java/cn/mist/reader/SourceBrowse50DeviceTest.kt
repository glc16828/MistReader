package cn.mist.reader

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceBrowse50DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<Main>()

    @Test fun tappingSourceOpensIndependentPageAndCompactDiagnostics() {
        ui.waitUntil(30_000){ui.activity.lib.ready}
        lateinit var original:List<Provider>
        val p=Provider(mapOf("bookSourceName" to "独立图源合成测试",
            "bookSourceUrl" to "https://fixture.invalid"),active=false)
        ui.runOnIdle{
            val l=ui.activity.lib
            original=l.providers;l.providers=listOf(p);l.go(Screen.Sources)
        }
        try{
            ui.onNodeWithTag("source-row:${p.id}").performClick()
            ui.onNodeWithTag("source-browse-page").assertIsDisplayed()
            ui.runOnIdle{
                assertEquals(Screen.SourceBrowse,ui.activity.lib.screen)
                assertEquals(Screen.Sources,ui.activity.lib.backPreview)
            }
            ui.onNodeWithContentDescription("图源诊断").performClick()
            ui.onNodeWithText("导出诊断").assertIsDisplayed()
            ui.onNodeWithText("刷新诊断").assertIsDisplayed()
            ui.onNodeWithContentDescription("关闭窗口").performClick()
            ui.onNodeWithText("导出诊断").assertDoesNotExist()
            ui.onNodeWithContentDescription("返回").performClick()
            ui.onNodeWithTag("source-list").assertIsDisplayed()
        }finally{ui.runOnIdle{ui.activity.lib.providers=original}}
    }
}
