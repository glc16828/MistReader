package cn.mist.reader

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Actual detail-to-cache route and confirmation on synthetic private folders;
 * the reader never requests a fixture URL. */
@RunWith(AndroidJUnit4::class)
class ReaderCache50DeviceTest{
    @get:Rule val ui=createAndroidComposeRule<Main>()

    @Test fun detailCachePageAndSelectionClearOnlyExactOwner(){
        ui.waitUntil(45_000){ui.activity.lib.ready}
        val chapter=Chapter("测试第1话","https://fixture.invalid/chapter/1")
        val otherChapter=Chapter("测试第2话","https://fixture.invalid/chapter/2")
        val book=Book("cache-test-a","同名测试",source="测试源 A",sid="fixture-a",url="https://fixture.invalid/work")
        val unrelated=book.copy(sid="fixture-b",source="测试源 B")
        val ownFolder=UUID.randomUUID().toString()
        val otherFolder=UUID.randomUUID().toString()
        lateinit var ownedFile:File
        lateinit var otherFile:File
        ui.runOnIdle{
            val l=ui.activity.lib
            fun sample(folder:String):File=File(l.files,folder).apply{mkdirs()}.resolve("0").also{it.writeText("fixture")}
            ownedFile=sample(ownFolder);otherFile=sample(otherFolder)
            l.saved=listOf(Saved(book,chapter,ownFolder,1,7,0),Saved(unrelated,chapter,otherFolder,1,7,0))+l.saved
            l.current=book;l.chapters=listOf(chapter,otherChapter);l.busy=false;l.error=""
            l.go(Screen.Detail)
        }
        try{
            ui.onNodeWithContentDescription("缓存章节").performClick()
            ui.runOnIdle{assertEquals(Screen.Cache,ui.activity.lib.screen)}
            ui.onNodeWithTag("cache-row-0").assertExists()
            ui.onNodeWithTag("cache-row-1").assertExists()
            ui.onNodeWithText("全选",substring=false).performClick()
            ui.onNodeWithText("反选",substring=false).performClick()
            ui.onNodeWithText("全选",substring=false).performClick()
            ui.onNodeWithText("更多",substring=false).performClick()
            ui.onNodeWithText("清除缓存",substring=false).performClick()
            ui.onNodeWithText("清除所选缓存？").assertExists()
            ui.onNodeWithText("清除",substring=false).performClick()
            ui.waitUntil(15_000){!ownedFile.exists()}
            ui.runOnIdle{
                val l=ui.activity.lib
                assertTrue(otherFile.exists())
                assertTrue(l.saved.any{it.folder==otherFolder})
                assertFalse(l.saved.any{it.folder==ownFolder})
            }
        }finally{
            ui.runOnIdle{
                val l=ui.activity.lib
                l.clearBookCaches(listOf(book,unrelated))
                l.go(Screen.Home)
            }
        }
    }
}
