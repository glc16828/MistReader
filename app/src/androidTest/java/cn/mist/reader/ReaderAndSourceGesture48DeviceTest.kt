package cn.mist.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
class ReaderSwipe48DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<Main>()
    @Test fun stripLtrRtlHideBothBarsAfterArtworkSwipeAndCenterTapRestores() {
        ui.waitUntil(45_000){ui.activity.lib.ready}
        val original=ui.runOnIdle { readerState(ui.activity.lib).profile }
        val book=stories.first().copy(id="drag-device-48",local=true)
        try {
            for(mode in 0..2) {
                ui.runOnIdle {
                    val l=ui.activity.lib
                    l.changeIncognito(true)
                    l.changeReadingPreference("remindFavorite",false)
                    changeReaderProfile(l){it.copy(mode=mode)}
                    l.go(Screen.Home)
                    l.open(book,resume=true)
                }
                ui.waitUntil(45_000){ui.activity.lib.screen==Screen.Reader && !ui.activity.lib.busy && ui.activity.lib.pages.isNotEmpty()}
                ui.onNodeWithTag("reader-top-chrome").assertIsDisplayed()
                ui.onNodeWithTag("reader-artwork").performTouchInput {
                    val start=when(mode){0->Offset(width*.50f,height*.62f);1->Offset(width*.78f,height*.48f);else->Offset(width*.22f,height*.48f)}
                    val end=when(mode){0->Offset(width*.50f,height*.29f);1->Offset(width*.21f,height*.48f);else->Offset(width*.79f,height*.48f)}
                    swipe(start,end,450)
                }
                ui.onNodeWithTag("reader-top-chrome").assertDoesNotExist()
                ui.onNodeWithTag("reader-bottom-chrome").assertDoesNotExist()
                ui.onNodeWithTag("reader-artwork").performTouchInput { click(center) }
                ui.onNodeWithTag("reader-top-chrome").assertIsDisplayed()
                ui.onNodeWithTag("reader-bottom-chrome").assertIsDisplayed()
                ui.runOnIdle { ui.activity.lib.back() }
            }
        } finally {
            ui.runOnIdle {
                val l=ui.activity.lib
                l.go(Screen.Home)
                changeReaderProfile(l){original}
                l.changeIncognito(false)
                l.changeReadingPreference("remindFavorite",true)
            }
        }
    }
    @Test fun failedLastPageRetainsPositionWithoutMarkingReadUntilDecoded() {
        ui.waitUntil(45_000){ui.activity.lib.ready}
        val original=ui.runOnIdle { readerState(ui.activity.lib).profile }
        val token="decode-proof-"+System.currentTimeMillis()
        val path="/local/$token/1"
        val book=stories.first().copy(id=token,local=true,pages=listOf("p00.jpg",path))
        val terminal=java.io.File(ui.activity.lib.files,"$token/1")
        try {
            ui.runOnIdle {
                val l=ui.activity.lib
                l.changeIncognito(false)
                l.changeReadingPreference("remindFavorite",false)
                changeReaderProfile(l){it.copy(mode=1)}
                l.go(Screen.Home)
                l.open(book,resume=true)
            }
            ui.waitUntil(45_000){ui.activity.lib.history.any{it.book.id==token}}
            ui.onNodeWithTag("reader-artwork").performTouchInput {
                swipe(Offset(width*.78f,height*.50f),Offset(width*.20f,height*.50f),durationMillis=450)
            }
            ui.waitUntil(30_000){
                ui.onAllNodesWithText("此页加载失败 · 重试").fetchSemanticsNodes().isNotEmpty()
            }
            ui.runOnIdle {
                val l=ui.activity.lib
                assertEquals(1,l.pos)
                assertTrue(l.bookMeta[token]?.read.orEmpty().isEmpty())
            }
            terminal.parentFile!!.mkdirs()
            ui.activity.assets.open("p01.jpg").use{input->terminal.outputStream().use{input.copyTo(it)}}
            ui.onNodeWithText("此页加载失败 · 重试").performClick()
            ui.waitUntil(30_000){ui.activity.lib.bookMeta[token]?.read.orEmpty().isNotEmpty()}
        } finally {
            ui.runOnIdle {
                val l=ui.activity.lib
                l.go(Screen.Home)
                l.history=l.history.filterNot{it.book.id==token}
                l.flushHistory()
                changeReaderProfile(l){original}
                l.changeReadingPreference("remindFavorite",true)
            }
            terminal.parentFile?.deleteRecursively()
        }
    }

}

@RunWith(AndroidJUnit4::class)
class SourceRowSwipe48DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    @Test fun swipingFromEveryRevealedActionClosesWithoutInvokingIt() {
        val provider=Provider(mapOf("bookSourceName" to "手势测试", "bookSourceUrl" to "https://fixture.invalid"),active=true)
        var calls=0
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(ReduceMotion provides true) {
                    var open by remember{ mutableStateOf(false) }
                    Column(Modifier.fillMaxSize().padding(8.dp)) {
                        SourceListRow(provider,null,null,true,false,false,{calls++},{calls++},
                            swipeOpen=open,onSwipe={open=it},canManage=true,
                            onEdit={calls++},onEnabled={calls++},onMove={calls++},onDelete={calls++})
                    }
                }
            }
        }
        for(label in listOf("编辑","停用","置顶","删除")){
            ui.onNodeWithTag("source-row:${provider.id}").performTouchInput {
                swipe(start=Offset(width*.86f,height*.50f),end=Offset(width*.15f,height*.50f),durationMillis=400)
            }
            ui.onNodeWithText(label).assertIsDisplayed()
            // Even the rightmost button starts within the row; provide a real
            // forward swipe with enough distance, allowing its end outside.
            val rowRight=ui.onNodeWithTag("source-row:${provider.id}").getUnclippedBoundsInRoot().right
            val action=ui.onNodeWithText(label)
            val available=rowRight-action.getUnclippedBoundsInRoot().left-2.dp
            action.performTouchInput {
                swipe(start=Offset(2f,center.y),end=Offset(available.toPx(),center.y),durationMillis=70)
            }
            ui.onNodeWithText("编辑").assertDoesNotExist()
            ui.runOnIdle { assertEquals(0,calls) }
        }
        ui.onNodeWithTag("source-row:${provider.id}").performTouchInput{swipeLeft()}
        ui.onNodeWithText("编辑").performClick()
        ui.runOnIdle {assertEquals(1,calls)}
    }
}
