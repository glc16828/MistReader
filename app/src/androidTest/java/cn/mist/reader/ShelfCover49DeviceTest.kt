package cn.mist.reader

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic bitmap only; no external cover downloads. Verify the exact
 * persisted cover-selection path after the source is absent. */
@RunWith(AndroidJUnit4::class)
class ShelfCover49DeviceTest {
    private fun await(s:ActivityScenario<Main>,condition:(Library)->Boolean){
        repeat(300){
            var ok=false
            s.onActivity{ok=condition(it.lib)}
            if(ok)return
            Thread.sleep(40)
        }
        fail("等待收藏封面状态超时")
    }
    @Test fun decodedFavoriteCoverSurvivesSourceRemovalAndExplicitRebindButNotIncognito(){
        val old=Book("cover49-${System.nanoTime()}","离线封面校验",sid="fixture-removed",url="https://old.invalid/work",
            cover="/img?url=https%3A%2F%2Fold.invalid%2Fcover.jpg")
        val replacement=old.copy(id=old.id+"-replacement",sid="fixture-new",url="https://new.invalid/work")
        val privateBook=old.copy(id=old.id+"-private")
        ActivityScenario.launch(Main::class.java).use{s->
            await(s){it.ready}
            var oldPrivacy=false
            var oldMap:String?=null
            var oldShelf=listOf<Book>()
            var captured:java.io.File?=null
            try{
                s.onActivity{host->
                    val l=host.lib
                    oldPrivacy=l.incognito;oldMap=l.prefs.getString("shelfSavedCovers49",null);oldShelf=l.shelf
                    l.changeIncognito(false)
                    l.shelf=listOf(old,replacement,privateBook)+oldShelf
                    val image=Bitmap.createBitmap(360,480,Bitmap.Config.ARGB_8888).apply{eraseColor(0xffd8836e.toInt())}
                    rememberDecodedFavoriteCover49(l,old,BitmapDrawable(host.resources,image))
                }
                await(s){savedFavoriteCover49(it,old.id)!=null}
                s.onActivity{host->
                    val l=host.lib
                    assertTrue(l.providers.none{it.id==old.sid})
                    captured=savedFavoriteCover49(l,old.id)
                    assertNotNull(captured);assertTrue(captured!!.length()>0)
                    // Re-read persisted preference, not only a remembered UI bitmap.
                    reloadOwnedCovers(l)
                    assertEquals(captured,favoriteCoverToDisplay49(l,old))
                    rebindFavoriteCovers49(l,old,replacement)
                    assertEquals(captured,favoriteCoverToDisplay49(l,replacement))
                    l.changeIncognito(true)
                    val image=Bitmap.createBitmap(360,480,Bitmap.Config.ARGB_8888)
                    rememberDecodedFavoriteCover49(l,privateBook,BitmapDrawable(host.resources,image))
                }
                Thread.sleep(300)
                s.onActivity{host->
                    assertNull(savedFavoriteCover49(host.lib,privateBook.id))
                    assertEquals(captured,favoriteCoverToDisplay49(host.lib,old))
                }
            }finally{
                s.onActivity{host->
                    val l=host.lib
                    l.shelf=oldShelf
                    val editor=l.prefs.edit()
                    if(oldMap==null)editor.remove("shelfSavedCovers49") else editor.putString("shelfSavedCovers49",oldMap)
                    editor.commit()
                    reloadOwnedCovers(l);captured?.delete()
                    l.changeIncognito(oldPrivacy)
                }
            }
        }
    }

    /** Exercise the actual Library transaction with a synthetic verified
     * chapter. The original download row and bytes keep their owner. */
    @Test fun verifiedReplacementCollapsesDuplicateRowsAndRetainsOldDownloadAndProgress(){
        val suffix=System.nanoTime().toString()
        val old=Book("shelf49-old-"+suffix,"同一漫画",sid="fixture-old-"+suffix,
            url="https://old.invalid/work",author="作者")
        val newer=old.copy(id="shelf49-new-"+suffix,sid="fixture-new-"+suffix,url="https://new.invalid/work")
        val other=old.copy(id="shelf49-other-"+suffix,sid="fixture-other-"+suffix,author="另一个作者")
        val oldChapter=Chapter("第1话","https://old.invalid/1")
        val newChapter=Chapter("第1话","https://new.invalid/1")
        val originalSpot=Spot(old,oldChapter,4,10,System.currentTimeMillis())
        val ids=setOf(old.id,newer.id,other.id)
        ActivityScenario.launch(Main::class.java).use{s->
            await(s){it.ready}
            var oldPrivacy=false
            var oldShelf=listOf<Book>();var oldHistory=listOf<Spot>();var oldMarks=listOf<Spot>()
            var oldSaved=listOf<Saved>()
            var folder:java.io.File?=null
            var oldMetaJson:String?=null
            try{
                s.onActivity{host->
                    val l=host.lib
                    oldPrivacy=l.incognito;oldShelf=l.shelf;oldHistory=l.history
                    oldMarks=l.marks;oldSaved=l.saved
                    oldMetaJson=l.prefs.getString("bookMeta",null)
                    l.changeIncognito(false)
                    l.shelf=listOf(old,newer,other)+oldShelf
                    l.history=listOf(originalSpot)+oldHistory
                    l.marks=listOf(originalSpot)+oldMarks
                    val dir=java.io.File(l.files,"fixture-download-"+suffix).apply{mkdirs()}
                    folder=dir
                    java.io.File(dir,"0").writeText("synthetic old download")
                    val download=Saved(old,oldChapter,dir.name,1,20,0)
                    l.saved=listOf(download)+oldSaved
                    l.markChapters(old,listOf(oldChapter),true)
                    l.commitFavoriteRebound49(old,newer,listOf(newChapter),listOf(oldChapter),newChapter,19)
                    assertEquals(listOf(newer,other),l.shelf.filter{it.id in ids})
                    assertTrue(l.history.any{it==originalSpot})
                    val resumed=l.history.first{sameOwnedBook(it.book,newer)}
                    assertEquals(8,resumed.page)
                    assertEquals(19,resumed.total)
                    assertEquals(newChapter,resumed.chapter)
                    assertTrue(l.marks.any{it==originalSpot})
                    assertTrue(l.marks.any{it.book.id==newer.id&&it.page==8})
                    assertTrue(chapterKey(newChapter) in l.bookMeta[newer.id]!!.read)
                    assertTrue(l.saved.any{it==download})
                    assertFalse(l.saved.any{sameOwnedBook(it.book,newer)})
                    assertTrue(java.io.File(dir,"0").isFile)
                }
                await(s){l->decode<Book>(l.prefs.getString("shelf","[]")!!).none{it.id==old.id}&&
                    decode<Book>(l.prefs.getString("shelf","[]")!!).any{it.id==newer.id} }
            }finally{
                s.onActivity{host->
                    val l=host.lib
                    l.shelf=oldShelf;l.history=oldHistory;l.marks=oldMarks;l.saved=oldSaved
                    val editor=l.prefs.edit().putString("shelf",gson.toJson(oldShelf))
                        .putString("recent",gson.toJson(oldHistory)).putString("marks",gson.toJson(oldMarks))
                    if(oldMetaJson==null)editor.remove("bookMeta") else editor.putString("bookMeta",oldMetaJson)
                    editor.commit()
                    l.changeIncognito(oldPrivacy);folder?.deleteRecursively()
                }
            }
        }
    }
}
