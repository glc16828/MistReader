package cn.mist.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Local deterministic art, no network requests; tests the actual Reader UI and
 * chapter-local history rather than an isolated swipe function. */
@RunWith(AndroidJUnit4::class)
class ReaderContinuity49DeviceTest {
    @get:Rule val ui=createAndroidComposeRule<Main>()

    private val fixture=stories.first().copy(id="continuous-reader49",title="连续章节测试",
        local=true,pages=listOf("p00.jpg","p01.jpg"))
    private val chapters=(1..4).map{Chapter("第${it}话","fixture://reader49/$it")}

    private fun openAt(mode:Int,part:Int,page:Int):Int{
        ui.waitUntil(45_000){ui.activity.lib.ready}
        ui.runOnIdle{
            val l=ui.activity.lib
            l.go(Screen.Home)
            l.changeIncognito(false)
            l.changeReadingPreference("remindFavorite",false)
            l.changeReadingPreference("readerAutoCrop",false)
            changeReaderProfile(l){it.copy(mode=mode)}
            l.open(fixture,resume=true)
        }
        ui.waitUntil(45_000){ui.activity.lib.screen==Screen.Reader&&!ui.activity.lib.busy&&ui.activity.lib.pages.isNotEmpty()}
        ui.runOnIdle{
            val l=ui.activity.lib
            l.chapters=chapters
            l.read(part,page)
        }
        ui.waitUntil(45_000){val l=ui.activity.lib;!l.busy&&l.part==part&&l.pos==page&&l.pages==fixture.pages}
        ui.waitForIdle()
        return ui.runOnIdle{ui.activity.lib.readerWindowRevision}
    }

    private fun swipePage(forward:Boolean,mode:Int){
        ui.onNodeWithTag("reader-artwork").performTouchInput{
            if(mode==0){
                val a=Offset(width*.48f,height*.76f);val b=Offset(width*.48f,height*.25f)
                swipe(if(forward)a else b,if(forward)b else a,450)
            }else{
                val a=Offset(width*.79f,height*.52f);val b=Offset(width*.20f,height*.52f)
                val leftward=forward==(mode==1)
                swipe(if(leftward)a else b,if(leftward)b else a,450)
            }
        }
    }
    private fun assertChapter(part:Int,revision:Int){
        ui.waitUntil(20_000){ui.activity.lib.part==part&&!ui.activity.lib.busy}
        ui.runOnIdle{
            val l=ui.activity.lib
            assertEquals(revision,l.readerWindowRevision)
            assertEquals(chapters[part],l.chapters[l.part])
        }
        ui.onNodeWithTag("reader-top-chrome").assertDoesNotExist()
        ui.onNodeWithTag("reader-bottom-chrome").assertDoesNotExist()
    }

    @Test fun ltrAndRtlCrossChaptersForwardAndBackWithoutRemountingViewport(){
        for(mode in 1..2){
            val revision=openAt(mode,1,1)
            swipePage(true,mode)
            assertChapter(2,revision)
            ui.waitUntil(20_000){ui.activity.lib.pos==0}
            swipePage(false,mode)
            assertChapter(1,revision)
            ui.waitUntil(20_000){ui.activity.lib.pos==1}
            ui.waitUntil(25_000){ui.activity.lib.history.any{it.book.id==fixture.id&&it.chapter==chapters[1]&&it.page==1}}
        }
    }

    @Test fun verticalScrollCanReturnFromNextChapterToPreviousTailWithSameViewport(){
        val revision=openAt(0,1,1)
        var attempts=0
        while(ui.activity.lib.part==1&&attempts++<7){swipePage(true,0);ui.waitForIdle()}
        assertChapter(2,revision)
        attempts=0
        while(ui.activity.lib.part==2&&attempts++<7){swipePage(false,0);ui.waitForIdle()}
        assertChapter(1,revision)
        ui.runOnIdle{assertEquals(1,ui.activity.lib.pos)}
    }

    @Test fun mergedBottomInfoShowsAllThreeCountersAndDirectResumeSkipsDetails(){
        ui.waitUntil(30_000){ui.activity.lib.ready}
        ui.runOnIdle{
            val l=ui.activity.lib
            l.changeReadingPreference("remindFavorite",false)
            l.changeReadingPreference("readerShowStatusBar",false)
            l.changeReadingPreference(ReaderBottomInfoKey501,true)
            changeReaderProfile(l){it.copy(mode=1)}
            val spot=Spot(fixture,Chapter("全一话"),0,2)
            l.go(Screen.Shelf)
            l.openFromSpot(spot)
            assertEquals(Screen.Reader,l.screen)
            assertEquals(Screen.Shelf,l.backPreview)
        }
        ui.waitUntil(30_000){val l=ui.activity.lib;l.screen==Screen.Reader&&!l.busy&&l.pages.size==2}
        ui.onNodeWithTag("reader-artwork").performTouchInput{click(center)}
        ui.onNodeWithTag("reader-quiet-time").assertExists()
        ui.onNodeWithTag("reader-quiet-page").assertTextEquals("1/2")
        ui.onNodeWithTag("reader-quiet-battery").assertExists()
        // Chrome and merged footer never compete for space.
        ui.onNodeWithTag("reader-artwork").performTouchInput{click(center)}
        ui.onNodeWithTag("reader-bottom-info").assertDoesNotExist()
        ui.onNodeWithTag("reader-artwork").performTouchInput{click(center)}
        ui.onNodeWithTag("reader-bottom-info").assertExists()
        ui.runOnIdle{ui.activity.lib.changeReadingPreference(ReaderBottomInfoKey501,false)}
        ui.onNodeWithTag("reader-bottom-info").assertDoesNotExist()
        ui.runOnIdle{ui.activity.lib.changeReadingPreference(ReaderBottomInfoKey501,true)}
        ui.onNodeWithTag("reader-bottom-info").assertExists()
        ui.runOnIdle{ui.activity.lib.changeReadingPreference("readerShowStatusBar",true)}
        ui.onNodeWithTag("reader-bottom-info").assertDoesNotExist()
        ui.runOnIdle{ui.activity.lib.back();assertEquals(Screen.Shelf,ui.activity.lib.screen)}
    }
}
