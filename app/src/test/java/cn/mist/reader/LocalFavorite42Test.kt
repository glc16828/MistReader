package cn.mist.reader

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalFavorite42Test {
    @get:Rule val ui=createAndroidComposeRule<Main>()
    @Test fun unfavoriteLocalBookRetainsFileAndRestoreIndex() {
        ui.waitUntil(12000){ui.activity.lib.ready}
        val l=ui.activity.lib
        val id="123456789"
        val dir=File(l.files,id);dir.mkdir()
        val page=File(dir,"0");page.writeText("local fixture")
        val book=Book(id,"本地测试","本地","/local/$id/0",listOf("/local/$id/0"),local=true)
        ui.runOnIdle {
            l.shelf=listOf(book)
            assertTrue(l.prefs.edit().putString("shelf",gson.toJson(l.shelf)).commit())
            assertFalse(l.shelfMutationBusy501)
            assertFalse(l.importing)
            l.removeFavorites(setOf(id))
            assertTrue("deletion must be accepted",l.cacheMutationBusy501||l.shelf.none{it.id==id})
        }
        ui.waitUntil(12000){
            val live=ui.activity.lib
            !live.cacheMutationBusy501&&live.shelf.none{it.id==id}&&
                live.prefs.getString("retainedLocalBooks","").orEmpty().contains(id)
        }
        ui.runOnIdle {
            assertFalse(l.shelf.any{it.id==id})
            assertTrue(l.localCopies.any{it.id==id})
            assertTrue(page.exists())
        }
        ui.waitUntil(5000) {
            l.prefs.getString("retainedLocalBooks","").orEmpty().contains(id)
        }
        assertTrue(page.exists())
    }
}
