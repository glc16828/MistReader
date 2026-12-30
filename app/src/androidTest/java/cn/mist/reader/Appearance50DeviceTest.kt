package cn.mist.reader

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Appearance50DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<Main>()

    /** Exercise actual settings, anchored choice, page pixels, and source switches. */
    @OptIn(ExperimentalTestApi::class)
    @Test fun darkPureBlackIsIndependentAndSourceSwitchesHaveOwnPage(){
        ui.waitUntil(45_000){ui.activity.lib.ready}
        val a=ui.activity.appearance
        val l=ui.activity.lib
        val previous=ui.runOnIdle{ listOf(a.theme,a.pureBlack,l.dark,l.smartSourceValidation,l.readerSmartSwitch) }
        fun exactBackground(expected:Color){
            // The empty left outer margin is the actual Root surface, not any
            // translucent glass card or selection overlay.
            ui.waitForIdle()
            val pixels=ui.onRoot().captureToImage().toPixelMap()
            val sampled=pixels[2,pixels.height/2]
            assertEquals(expected.red,sampled.red,.015f)
            assertEquals(expected.green,sampled.green,.015f)
            assertEquals(expected.blue,sampled.blue,.015f)
        }
        try{
            ui.runOnIdle{
                l.go(Screen.Settings)
                a.selectTheme(0)
                l.dark=true
                a.selectPureBlack(false)
            }
            ui.onNodeWithText("外观设置").performClick()
            exactBackground(Color(0xff141414))
            ui.onNodeWithText("纯黑背景").performClick()
            exactBackground(Color.Black)
            ui.onNodeWithText("主题模式").performClick()
            ui.onNodeWithTag("settings-choice-menu").assertIsDisplayed()
            ui.onNodeWithText("浅色").performClick()
            exactBackground(Color(0xfff8f8f8))
            ui.runOnIdle{
                assertTrue(a.pureBlack)
                assertFalse(a.usePureBlack(false))
                assertTrue(a.usePureBlack(true))
            }
            ui.onNodeWithContentDescription("返回设置").performClick()
            ui.onNodeWithText("图源设置").performClick()
            ui.onNodeWithText("智能校验").assertIsDisplayed()
            ui.onNodeWithText("智能换源").assertIsDisplayed()
            ui.onNodeWithText("智能校验").performClick()
            ui.onNodeWithText("智能换源").performClick()
            ui.runOnIdle{
                assertNotEquals(previous[3],l.smartSourceValidation)
                assertNotEquals(previous[4],l.readerSmartSwitch)
            }
            ui.onNodeWithContentDescription("返回设置").performClick()
            ui.onNodeWithText("阅读设置").performClick()
            ui.onNodeWithText("智能校验").assertDoesNotExist()
            ui.onNodeWithText("智能换源").assertDoesNotExist()
            ui.onNodeWithText("不保存历史").assertDoesNotExist()
        }finally{
            ui.runOnIdle{
                a.selectTheme(previous[0] as Int)
                a.selectPureBlack(previous[1] as Boolean)
                l.dark=previous[2] as Boolean
                l.toggle("dark",l.dark)
                l.changeSmartSourceValidation(previous[3] as Boolean)
                l.changeReadingPreference("readerSmartSwitch",previous[4] as Boolean)
                l.go(Screen.Home)
            }
        }
    }

    /** Fresh/legacy preference paths must not reset or unexpectedly enable OLED. */
    @Test fun freshDefaultAndLegacyPureBlackMigrationSurviveReload(){
        val context=ApplicationProvider.getApplicationContext<Context>()
        val prefs=context.getSharedPreferences("display",Context.MODE_PRIVATE)
        val themeKey="appearance_theme"
        val pureKey="appearance_pure_black"
        val old=prefs.all.filterKeys{it==themeKey||it==pureKey}
        try{
            ui.runOnIdle{
                prefs.edit().putInt(themeKey,1).remove(pureKey).commit()
                val fresh=Appearance(context)
                assertFalse(fresh.pureBlack)
                assertEquals(Color(0xff141414),fresh.pageBackground(true))
                prefs.edit().putInt(themeKey,2).remove(pureKey).commit()
                val legacy=Appearance(context)
                assertTrue(legacy.pureBlack)
                legacy.selectTheme(0)
                legacy.reload()
                assertTrue(legacy.pureBlack)
                legacy.selectPureBlack(false)
                assertFalse(Appearance(context).pureBlack)
                assertEquals(Color(0xff141414),Appearance(context).pageBackground(true))
            }
        }finally{
            ui.runOnIdle{
                val editor=prefs.edit().remove(themeKey).remove(pureKey)
                (old[themeKey] as? Int)?.let{editor.putInt(themeKey,it)}
                (old[pureKey] as? Boolean)?.let{editor.putBoolean(pureKey,it)}
                editor.commit()
                ui.activity.appearance.reload()
            }
        }
    }
}
