package cn.mist.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceDirection49DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()

    @Test fun diagonalVerticalListGestureDoesNotRevealOrCommitAndDeliberateSwipeDoes(){
        val sources=(0..39).map{i->Provider(mapOf("bookSourceName" to "方向测试 $i",
            "bookSourceUrl" to "https://fixture$i.invalid"),active=true)}
        var begins=0
        var commits=0
        ui.setContent{
            MaterialTheme{
                CompositionLocalProvider(ReduceMotion provides true){
                    var open by remember{mutableStateOf<String?>(null)}
                    LazyColumn(Modifier.fillMaxSize().testTag("vertical-source-fixture").padding(8.dp),
                        verticalArrangement=Arrangement.spacedBy(4.dp)){
                        items(sources,key={it.id}){provider->
                            SourceListRow(provider,null,null,true,false,false,{},{},
                                swipeOpen=open==provider.id,canManage=true,
                                onBeginSwipe={begins++},
                                onSwipe={value->commits++;open=provider.id.takeIf{value}})
                        }
                    }
                }
            }
        }
        ui.onNodeWithTag("vertical-source-fixture").performTouchInput{
            swipe(start=Offset(width*.66f,height*.76f),end=Offset(width*.50f,height*.20f),durationMillis=520)
        }
        ui.waitForIdle()
        ui.runOnIdle{assertEquals(0,begins);assertEquals(0,commits)}
        ui.onAllNodesWithText("编辑").assertCountEquals(0)
        // Return to the first source, then deliberately reveal its actions.
        ui.onNodeWithTag("vertical-source-fixture").performScrollToIndex(0)
        ui.onNodeWithTag("source-row:${sources.first().id}").performTouchInput{
            swipe(start=Offset(width*.85f,height*.5f),end=Offset(width*.15f,height*.5f),durationMillis=350)
        }
        ui.onNodeWithText("编辑").assertIsDisplayed()
        ui.runOnIdle{assertEquals(1,begins);assertEquals(1,commits)}
    }
}

@RunWith(AndroidJUnit4::class)
class SearchHistory49DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<Main>()

    @Test fun dockOpensFocusedSearchAndHistoryIsExplicitlyClearableAndPrivate(){
        ui.waitUntil(30_000){ui.activity.lib.ready}
        lateinit var oldProviders:List<Provider>
        var oldHistory:String?=null
        var oldIncognito=false
        var oldMerge=false
        val ordinary="本地历史合成测试 ${System.currentTimeMillis()}"
        val private="无痕搜索合成测试"
        ui.runOnIdle{
            val l=ui.activity.lib
            oldProviders=l.providers;oldIncognito=l.incognito;oldHistory=l.prefs.getString(SearchHistoryKey49,null)
            oldMerge=ui.activity.appearance.mergedSearch
            // No network or external fixture, even if another device test populated the app.
            l.providers=emptyList()
            l.changeIncognito(false);l.clearSearchHistory49();l.query=""
            ui.activity.appearance.selectMergedSearch(false)
            l.go(Screen.Home)
        }
        try{
            ui.onNodeWithContentDescription("搜索").performClick()
            val field=ui.onNodeWithTag("manga-search-field")
            field.assertIsFocused()
            field.performTextInput(ordinary)
            field.performImeAction()
            ui.waitUntil(10_000){ui.activity.lib.pending==0}
            ui.runOnIdle{
                assertEquals(listOf(ordinary),ui.activity.lib.searchHistory49)
                assertEquals(listOf(ordinary),decode<String>(ui.activity.lib.prefs.getString(SearchHistoryKey49,"[]")!!))
            }
            ui.onNodeWithContentDescription("清除").performClick()
            ui.onNodeWithText(ordinary).assertIsDisplayed()
            ui.onNodeWithText("清除历史").assertIsDisplayed()
            ui.onNodeWithContentDescription("删除搜索记录：$ordinary").performClick()
            ui.onNodeWithText(ordinary).assertDoesNotExist()
            ui.runOnIdle{
                assertTrue(ui.activity.lib.searchHistory49.isEmpty())
                ui.activity.lib.query=ordinary
                ui.activity.lib.search()
                ui.activity.lib.changeIncognito(true)
                assertTrue(ui.activity.lib.searchHistory49.isEmpty())
                assertTrue(ui.activity.lib.query.isEmpty())
                ui.activity.lib.query=private
                ui.activity.lib.search()
                assertTrue(ui.activity.lib.searchHistory49.isEmpty())
                assertEquals(listOf(ordinary),decode<String>(ui.activity.lib.prefs.getString(SearchHistoryKey49,"[]")!!))
                ui.activity.lib.changeIncognito(false)
                assertTrue(ui.activity.lib.query.isEmpty())
                assertEquals(listOf(ordinary),ui.activity.lib.searchHistory49)
            }
            ui.onNodeWithText("清除历史").performClick()
            ui.onNodeWithText(ordinary).assertDoesNotExist()
            ui.runOnIdle{assertTrue(ui.activity.lib.searchHistory49.isEmpty())}
        }finally{
            ui.runOnIdle{
                val l=ui.activity.lib
                l.stopSearch49()
                l.changeIncognito(true)
                if(oldHistory==null)l.prefs.edit().remove(SearchHistoryKey49).commit()
                else l.prefs.edit().putString(SearchHistoryKey49,oldHistory).commit()
                l.providers=oldProviders
                l.changeIncognito(oldIncognito)
                ui.activity.appearance.selectMergedSearch(oldMerge)
            }
        }
    }
}

@RunWith(AndroidJUnit4::class)
class SourceSearch49DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<Main>()

    @Test fun realSourcePageRevealsFromTopAndKeepsAnActiveQueryDuringScroll(){
        ui.waitUntil(30_000){ui.activity.lib.ready}
        lateinit var original:List<Provider>
        val providers=(0..24).map{i->Provider(mapOf(
            "bookSourceName" to "下拉搜索合成 $i","bookSourceUrl" to "https://pull$i.invalid"
        ),active=false)}
        ui.runOnIdle{
            original=ui.activity.lib.providers
            // Isolated synthetic rows; no durable source edit or network checks.
            ui.activity.lib.providers=providers
            ui.activity.lib.go(Screen.Sources)
        }
        try{
            val list=ui.onNodeWithTag("source-list")
            ui.onNodeWithTag("source-search").assertDoesNotExist()
            ui.onNodeWithContentDescription("搜索图源").assertDoesNotExist()
            // A downward drag away from the list's start cannot reveal search.
            list.performScrollToIndex(15)
            list.performTouchInput{
                swipe(start=Offset(width*.5f,height*.35f),end=Offset(width*.5f,height*.51f),durationMillis=375)
            }
            ui.onNodeWithTag("source-search").assertDoesNotExist()
            list.performScrollToIndex(0)
            list.performTouchInput{swipeDown()}
            ui.onNodeWithTag("source-search").assertIsDisplayed()
            // Empty and unfocused: a deliberate upward drag hides it again.
            list.performTouchInput{swipeUp()}
            ui.onNodeWithTag("source-search").assertDoesNotExist()
            list.performScrollToIndex(0)
            list.performTouchInput{swipeDown()}
            ui.onNodeWithTag("source-search").performClick().performTextInput("下拉搜索合成 13")
            ui.onNodeWithTag("source-row:${providers[13].id}").assertIsDisplayed()
            ui.onNodeWithTag("source-row:${providers[14].id}").assertDoesNotExist()
            list.performTouchInput{swipeUp()}
            ui.onNodeWithTag("source-search").assertIsDisplayed()
            ui.onNodeWithContentDescription("收起搜索").performClick()
            ui.onNodeWithTag("source-search").assertDoesNotExist()
        }finally{
            ui.runOnIdle{ui.activity.lib.providers=original}
        }
    }
}
