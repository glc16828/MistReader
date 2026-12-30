package cn.mist.reader

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.launch
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Suspend on the Activity's main dispatcher, await from instrumentation
 * thread, and propagate assertion failures instead of losing them in a Job. */
internal fun runLibraryRebindTest501(s:ActivityScenario<Main>,run:suspend (Library)->Unit){
    val done=CompletableFuture<Unit>()
    s.onActivity{host->host.lib.scope.launch{
        try{run(host.lib);done.complete(Unit)}
        catch(t:Throwable){done.completeExceptionally(t)}
    }}
    done.get(30,TimeUnit.SECONDS)
}

/** Exercise the Library membership/progress transaction reached by manual
 * reader switch with synthetic verified catalogue/pages, no network access. */
@RunWith(AndroidJUnit4::class)
class Progress501DeviceTest {
    private fun await(s:ActivityScenario<Main>,condition:(Library)->Boolean){
        repeat(400){
            var ok=false
            s.onActivity{ok=condition(it.lib)}
            if(ok)return
            Thread.sleep(50)
        }
        fail("等待换源事务超时")
    }

    @Test fun unmatchedManualOpenRetainsBothFavoritesAndRecentAcrossRecreate(){
        val token=System.nanoTime().toString()
        val old=Book("switch501-old-$token","同一漫画",sid="fixture-old",url="https://old.invalid/work",author="作者")
        val replacement=old.copy(id="switch501-new-$token",sid="fixture-new",url="https://new.invalid/work")
        val b=old.copy(id="switch501-b-$token",sid="fixture-b",url="https://b.invalid/work")
        val c=Chapter("第1话","https://old.invalid/1")
        val chosen=Chapter("特别篇","https://new.invalid/special")
        val aSpot=Spot(old,c,4,20,10)
        val bSpot=Spot(b,c,3,20,20)
        ActivityScenario.launch(Main::class.java).use{s->
            await(s){it.ready}
            var oldShelf=listOf<Book>();var oldHistory=listOf<Spot>();var oldSaved=listOf<Saved>()
            var oldScrolls:String?=null;var oldDock=false
            try{
                runLibraryRebindTest501(s){l->
                    l.changeIncognito(false)
                    oldShelf=l.shelf;oldHistory=l.history;oldSaved=l.saved
                    oldScrolls=l.prefs.getString("reader.scrolls",null)
                    oldDock=l.prefs.getBoolean("dockResumeCleared50",false)
                    val fixtureShelf=listOf(old,b)
                    l.shelf=fixtureShelf;l.history=listOf(bSpot,aSpot);l.saved=emptyList()
                    l.prefs.edit().putString("shelf",gson.toJson(fixtureShelf))
                        .putString("saved","[]").putString("recent",gson.toJson(l.history))
                        .putBoolean("dockResumeCleared50",false).commit()
                    storeReaderScrollFor(l,old.id,c,4,1400)
                    flushReaderProgress(l);l.flushHistory()
                    assertFalse(l.commitFavoriteRebound49(old,replacement,listOf(chosen),listOf(c),chosen,30))
                    assertEquals(fixtureShelf,l.shelf)
                    assertEquals(aSpot,l.readingSpotFor(old))
                    assertEquals(bSpot,l.readingSpotFor(b))
                    assertEquals(1400,readerScrollForBook(l,old.id,c,4))
                    l.flushHistory();flushReaderProgress(l)
                }
                s.recreate();await(s){it.ready}
                s.onActivity{h->
                    val l=h.lib
                    assertEquals(aSpot,l.readingSpotFor(old));assertEquals(bSpot,l.readingSpotFor(b))
                    assertTrue(l.shelf.any{it.id==old.id});assertFalse(l.shelf.any{it.id==replacement.id})
                    assertEquals(1400,readerScrollForBook(l,old.id,c,4))
                    assertEquals(bSpot,l.history.maxByOrNull{it.time})
                }
            }finally{
                s.onActivity{h->
                    val l=h.lib
                    l.shelf=oldShelf;l.history=oldHistory;l.saved=oldSaved;l.flushHistory()
                    val editor=l.prefs.edit().putString("shelf",gson.toJson(oldShelf))
                        .putString("recent",gson.toJson(oldHistory)).putString("saved",gson.toJson(oldSaved))
                        .putBoolean("dockResumeCleared50",oldDock)
                    if(oldScrolls==null)editor.remove("reader.scrolls") else editor.putString("reader.scrolls",oldScrolls)
                    editor.commit()
                }
            }
        }
    }

    @Test fun duplicateChapterBlocksRebindAndNewerTargetSurvivesTrustedRebindAndExplicitReset(){
        val token=System.nanoTime().toString()
        val old=Book("switch501-old-$token","同一漫画",sid="fixture-old",url="https://old.invalid/work",author="作者")
        val target=old.copy(id="switch501-new-$token",sid="fixture-new",url="https://new.invalid/work")
        val c=Chapter("第1话","https://old.invalid/1")
        val matching=Chapter("第1话","https://new.invalid/1")
        val later=Chapter("第15话","https://new.invalid/15")
        val aSpot=Spot(old,c,4,20,10)
        val bSpot=Spot(target,later,13,20,20)
        ActivityScenario.launch(Main::class.java).use{s->
            await(s){it.ready}
            var oldShelf=listOf<Book>();var oldHistory=listOf<Spot>();var oldSaved=listOf<Saved>()
            var oldScrolls:String?=null
            var folder:java.io.File?=null
            try{
                runLibraryRebindTest501(s){l->
                    l.changeIncognito(false)
                    oldShelf=l.shelf;oldHistory=l.history;oldSaved=l.saved
                    oldScrolls=l.prefs.getString("reader.scrolls",null)
                    l.shelf=listOf(old,target)+oldShelf;l.history=listOf(bSpot,aSpot)+oldHistory
                    val dir=java.io.File(l.files,"fixture-switch501-$token").apply{mkdirs()}
                    folder=dir
                    java.io.File(dir,"0").writeText("fixture old cache")
                    val cached=Saved(old,c,dir.name,1,17,0)
                    l.saved=listOf(cached)+oldSaved
                    storeReaderScrollFor(l,target.id,later,13,1300)
                    assertFalse(l.commitFavoriteRebound49(old,target,listOf(matching,matching.copy(url="ambiguous"),later),
                        listOf(c),matching,20))
                    assertEquals(aSpot,l.readingSpotFor(old))
                    assertTrue(l.commitFavoriteRebound49(old,target,listOf(matching,later),listOf(c),matching,20))
                    assertEquals(bSpot,l.readingSpotFor(target))
                    assertEquals(1300,readerScrollForBook(l,target.id,later,13))
                    assertTrue(l.saved.contains(cached));assertTrue(java.io.File(dir,"0").isFile)
                    assertEquals(aSpot,l.readingSpotFor(old))
                    l.shelf=listOf(old,target)+oldShelf
                    // Explicit reset is allowed, but never resets target's fresher
                    // position or deletes the old cached chapter.
                    assertTrue(l.commitFavoriteRebound49(old,target,listOf(later),listOf(c),later,20,confirmedReset=true))
                    assertTrue(l.shelf.none{it.id==old.id});assertEquals(bSpot,l.readingSpotFor(target))
                    assertEquals(aSpot,l.readingSpotFor(old));assertTrue(java.io.File(dir,"0").isFile)
                }
                await(s){l->decode<Book>(l.prefs.getString("shelf","[]")!!).any{it.id==target.id}&&
                    decode<Book>(l.prefs.getString("shelf","[]")!!).none{it.id==old.id}}
            }finally{
                s.onActivity{h->
                    val l=h.lib;l.shelf=oldShelf;l.history=oldHistory;l.saved=oldSaved
                    l.flushHistory();flushReaderProgress(l)
                    val editor=l.prefs.edit().putString("shelf",gson.toJson(oldShelf))
                        .putString("recent",gson.toJson(oldHistory)).putString("saved",gson.toJson(oldSaved))
                    if(oldScrolls==null)editor.remove("reader.scrolls") else editor.putString("reader.scrolls",oldScrolls)
                    editor.commit();folder?.deleteRecursively()
                }
            }
        }
    }
}
