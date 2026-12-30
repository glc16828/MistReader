package cn.mist.reader

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Bundled synthetic images, no network, verify the entry destination before
 * a catalogue coroutine can display an intermediate detail frame. */
@RunWith(AndroidJUnit4::class)
class FavoriteDirect46DeviceTest{
    private fun await(activity:ActivityScenario<Main>,condition:(Library)->Boolean){
        val until=System.currentTimeMillis()+25_000L
        do {
            var ok=false
            activity.onActivity{ok=condition(it.lib)}
            if(ok)return
            Thread.sleep(75)
        }while(System.currentTimeMillis()<until)
        fail("等待收藏续读状态超时")
    }
    @Test fun favoriteWithProgressOpensReaderDirectlyAndBackReturnsToShelf(){
        val book=stories.first().copy(id="favorite-direct-${System.currentTimeMillis()}",title="本地续读回归",local=true)
        val fresh=book.copy(id=book.id+"-fresh",title="未读回归")
        ActivityScenario.launch(Main::class.java).use{activity->
            await(activity){it.ready}
            activity.onActivity{h->
                h.lib.changeIncognito(false)
                h.lib.changeReadingPreference("remindFavorite",false)
                h.lib.history=listOf(Spot(book,Chapter("全一话"),2,book.pages!!.size))+h.lib.history
                h.lib.shelf=listOf(book,fresh)+h.lib.shelf
                h.lib.go(Screen.Shelf)
                h.lib.openFavorite(book)
                assertEquals(Screen.Reader,h.lib.screen)
            }
            await(activity){it.screen==Screen.Reader&&!it.busy&&it.pages.isNotEmpty()}
            activity.onActivity{h->
                assertEquals(book.id,h.lib.current.id)
                assertEquals(2,h.lib.pos)
                h.lib.back()
                assertEquals(Screen.Shelf,h.lib.screen)
                h.lib.openFavorite(fresh)
                assertEquals(Screen.Detail,h.lib.screen)
            }
            await(activity){it.screen==Screen.Detail&&!it.busy}
            activity.onActivity{h->
                h.lib.back()
                h.lib.removeFavorites(setOf(book.id,fresh.id))
            }
            await(activity){!it.cacheMutationBusy501&&it.shelf.none{row->row.id in setOf(book.id,fresh.id)}}
            activity.onActivity{h->
                h.lib.history=h.lib.history.filterNot{it.book.id in setOf(book.id,fresh.id)}
                h.lib.flushHistory()
                h.lib.changeReadingPreference("remindFavorite",true)
            }
        }
    }
}
