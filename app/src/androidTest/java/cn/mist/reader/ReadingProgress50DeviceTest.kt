package cn.mist.reader

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ReadingProgress50DeviceTest {
    private fun await(activity:ActivityScenario<Main>,condition:(Library)->Boolean){
        repeat(400){
            var ok=false
            activity.onActivity{ok=condition(it.lib)}
            if(ok)return
            Thread.sleep(50)
        }
        fail("等待阅读进度或缓存提交超时")
    }

    @Test fun successiveUncollectedReadingKeepsOnlyLatestAndClearDockKeepsFavorite(){
        val favorite=stories.first().copy(id="progress50-favorite-"+System.nanoTime(),local=true)
        val a=favorite.copy(id="progress50-a-"+System.nanoTime())
        val b=favorite.copy(id="progress50-b-"+System.nanoTime())
        ActivityScenario.launch(Main::class.java).use{s->
            await(s){it.ready}
            var oldDockCleared=false
            s.onActivity{h->
                val l=h.lib
                oldDockCleared=l.prefs.getBoolean("dockResumeCleared50",false)
                l.changeIncognito(false)
                l.changeReadingPreference("remindFavorite",false)
                l.shelf=listOf(favorite)+l.shelf
                l.history=listOf(Spot(favorite,Chapter("全一话"),2,4))+l.history
                l.go(Screen.Shelf)
                l.open(a,resume=true)
            }
            await(s){it.screen==Screen.Reader&&!it.busy&&it.pages.isNotEmpty()}
            s.onActivity{h->
                val l=h.lib
                l.noteActualReading()
                assertEquals(a.id,l.dockSpot?.book?.id)
                l.back()
                l.open(b,resume=true)
            }
            await(s){it.screen==Screen.Reader&&!it.busy&&it.current.id==b.id&&it.pages.isNotEmpty()}
            s.onActivity{h->
                val l=h.lib
                l.noteActualReading()
                l.back()
                l.flushHistory()
                assertEquals(b.id,l.dockSpot?.book?.id)
                assertTrue(l.history.none{it.book.id==a.id})
                assertFalse(l.prefs.getString("recent","[]")!!.contains(a.id))
                assertEquals(2,l.readingSpotFor(favorite)?.page)
                l.clearDockResume50()
                assertNull(l.dockSpot)
                assertTrue(l.history.none{it.book.id==b.id})
                assertEquals(2,l.readingSpotFor(favorite)?.page)
                if(!oldDockCleared)l.openFavorite(favorite)
            }
            if(!oldDockCleared){
                await(s){it.screen==Screen.Reader&&!it.busy&&it.current.id==favorite.id&&it.pages.isNotEmpty()}
                s.onActivity{h->h.lib.noteActualReading();h.lib.back()}
            }
            s.onActivity{h->
                val l=h.lib
                l.shelf=l.shelf.filterNot{it.id==favorite.id}
                l.history=l.history.filterNot{it.book.id==favorite.id}
                l.flushHistory()
                l.changeReadingPreference("remindFavorite",true)
            }
        }
    }

    @Test fun deletionRemovesOnlyExactOwnedCacheAndPreservesImportedFile(){
        val suffix=System.nanoTime().toString()
        val a=Book("progress50-delete-$suffix","同一名称",sid="source-a",url="https://fixture.invalid/a")
        val b=a.copy(sid="source-b")
        val c=Chapter("第1话","https://fixture.invalid/c")
        val folderA=UUID.randomUUID().toString()
        val folderB=UUID.randomUUID().toString()
        ActivityScenario.launch(Main::class.java).use{s->
            await(s){it.ready}
            var fileA:File?=null
            var fileB:File?=null
            var localFile:File?=null
            var importedBook:Book?=null
            var oldSaved=listOf<Saved>()
            var oldShelf=listOf<Book>()
            try{
                s.onActivity{host->
                    val l=host.lib
                    oldShelf=l.shelf;oldSaved=l.saved
                    val localId=System.currentTimeMillis().toString()
                    val local=l.files.resolve(localId).apply{mkdirs()}
                    localFile=local.resolve("0").apply{writeText("original imported fixture")}
                    val localBook=Book(localId,"本地副本",pages=listOf("/local/$localId/0"),local=true)
                    importedBook=localBook
                    fileA=l.files.resolve(folderA).apply{mkdirs()}.resolve("0").apply{writeText("A")}
                    fileB=l.files.resolve(folderB).apply{mkdirs()}.resolve("0").apply{writeText("B")}
                    l.saved=listOf(Saved(a,c,folderA,1,1,0),Saved(b,c,folderB,1,1,0))+oldSaved
                    // same title, different source; canonical IDs distinguish them.
                    l.shelf=listOf(a,localBook)+oldShelf
                    l.deleteFavorites50(setOf(a.id,localBook.id))
                }
                await(s){it.saved.none{row->row.folder==folderA}&&fileA?.exists()==false}
                s.onActivity{h->
                    assertTrue(h.lib.saved.any{it.folder==folderB})
                    assertTrue(fileB!!.isFile)
                    assertTrue(localFile!!.isFile)
                    assertTrue(h.lib.localCopies.any{it.id==localFile!!.parentFile!!.name})
                    // Delete the synthetic import via the dedicated explicit API,
                    // not through favorite deletion; it must remove its index too.
                    h.lib.open(checkNotNull(importedBook))
                }
                await(s){it.screen==Screen.Detail&&!it.busy&&it.current.id==importedBook!!.id}
                s.onActivity{it.lib.deleteLocalCopy()}
                await(s){it.localCopies.none{book->book.id==importedBook!!.id}&&localFile?.exists()==false}
            }finally{
                s.onActivity{h->
                    val l=h.lib
                    l.shelf=oldShelf;l.saved=oldSaved
                    l.prefs.edit().putString("shelf",gson.toJson(oldShelf)).putString("saved",gson.toJson(oldSaved)).commit()
                    fileA?.parentFile?.deleteRecursively()
                    fileB?.parentFile?.deleteRecursively()
                    localFile?.parentFile?.deleteRecursively()
                }
            }
        }
    }
}
