package cn.mist.reader

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** The library's decoded-page callback, session model and persistent history
 * are exercised on Android with bundled synthetic pages; no network. */
@RunWith(AndroidJUnit4::class)
class DockSession43DeviceTest {
    private fun await(activity:ActivityScenario<Main>, condition:(Library)->Boolean){
        val until=System.currentTimeMillis()+25_000L
        do {
            var pass=false
            activity.onActivity { pass=condition(it.lib) }
            if(pass)return
            Thread.sleep(75)
        }while(System.currentTimeMillis()<until)
        fail("等待本地测试阅读状态超时")
    }
    @Test fun privateReadingUpdatesDockWithoutPersistingHistory(){
        val book=stories.first().copy(id="dock-session-device-${System.currentTimeMillis()}",title="本地会话回归",local=true)
        ActivityScenario.launch(Main::class.java).use { activity ->
            await(activity){it.ready}
            activity.onActivity { h->
                h.lib.changeReadingPreference("remindFavorite",false)
                h.lib.changeIncognito(true)
                h.lib.go(Screen.Home)
                h.lib.open(book,true)
            }
            await(activity){it.screen==Screen.Reader&&!it.busy&&it.pages.isNotEmpty()}
            activity.onActivity { h->
                h.lib.noteActualReading()
                assertEquals(book.id,h.lib.dockSpot?.book?.id)
                assertTrue(h.lib.history.none{it.book.id==book.id})
                h.lib.flushHistory()
                assertFalse(h.lib.prefs.getString("recent","[]").orEmpty().contains(book.id))
                h.lib.back()
                assertEquals(book.id,h.lib.dockSpot?.book?.id)
                h.lib.changeIncognito(false)
                assertNotEquals(book.id,h.lib.dockSpot?.book?.id)
                assertTrue(h.lib.history.none{it.book.id==book.id})
                h.lib.changeReadingPreference("remindFavorite",true)
            }
        }
    }
}
