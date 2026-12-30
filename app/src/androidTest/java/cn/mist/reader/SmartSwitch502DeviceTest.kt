package cn.mist.reader

import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class SmartSwitch502DeviceTest {
    private fun await(s:ActivityScenario<Main>,label:String,test:(Library)->Boolean){
        repeat(500){var ok=false;s.onActivity{ok=test(it.lib)};if(ok)return;Thread.sleep(50)}
        fail("smart switch timeout: $label")
    }
    private fun provider(name:String,host:String)=Provider(mapOf(
        "bookSourceName" to name,"bookSourceUrl" to host,
        "ruleSearchUrl" to "/q?q={{key}}","ruleSearchList" to "li","ruleSearchName" to "text",
        "ruleSearchNoteUrl" to "a@href","ruleChapterList" to "a","ruleChapterName" to "text",
        "ruleContentUrl" to "href","ruleBookContent" to "img@src"),true).withCurrentRemoteId()

    @Test fun autoSwitchKeepsNewerDestinationThroughVisibleDecodeAndRestart(){
        val a=provider("合成 A","https://switch502a.invalid")
        val b=provider("合成 B","https://switch502b.invalid")
        fun book(p:Provider)=canonicalOwnedBook(Book(ownedBookId(p.id,p.host+"/book"),
            "合成同作品",sid=p.id,url=p.host+"/book",author="合成作者"))
        val original=book(a);val target=book(b)
        val oldChapter=Chapter("第3话",a.host+"/3")
        val equivalent=Chapter("第3话",b.host+"/3")
        val newer=Chapter("第12话",b.host+"/12")
        val destination=Spot(target,newer,1,3,2000L)
        val png=Bitmap.createBitmap(240,1600,Bitmap.Config.ARGB_8888).let{image->
            image.eraseColor(android.graphics.Color.CYAN)
            ByteArrayOutputStream().use{image.compress(Bitmap.CompressFormat.PNG,100,it);image.recycle();it.toByteArray()}
        }
        val oldPath=imagePath(a.host+"/missing.png",a.host)
        val targetPaths=(0..2).map{imagePath(b.host+"/img/$it.png",b.host)}
        ActivityScenario.launch(Main::class.java).use{s->
            await(s,"ready"){it.ready&&!it.sourcesSaving}
            var oldShelf=emptyList<Book>();var oldHistory=emptyList<Spot>();var oldProviders=emptyList<Provider>()
            var oldSmart=true
            try{
                s.onActivity{h->
                    val l=h.lib
                    oldShelf=l.shelf;oldHistory=l.history;oldProviders=l.providers;oldSmart=l.readerSmartSwitch
                    l.changeReadingPreference("readerSmartSwitch",true)
                    l.persistSources(oldProviders+listOf(a,b))
                    l.shelf=listOf(original,target)+oldShelf
                    l.history=listOf(destination,Spot(original,oldChapter,0,1,1000L))+oldHistory
                    assertTrue(l.prefs.edit().putString("shelf",gson.toJson(l.shelf))
                        .putString("recent",gson.toJson(l.history)).commit())
                    val dir=File(h.cacheDir,"rolling_chapters/images").apply{mkdirs()}
                    targetPaths.forEach{File(dir,releaseSha25650(it.toByteArray(Charsets.UTF_8))+".img").writeBytes(png)}
                    l.smartReaderFixture502=SmartReaderFixture502(
                        search={p,_->if(p.id==b.id)listOf(target)else emptyList()},
                        catalog={_,_->target to listOf(equivalent,newer)},
                        pages={_,_,ch->assertEquals(newer,ch);targetPaths},
                        image={png})
                }
                await(s,"sources committed"){!it.sourcesSaving&&it.providers.any{p->p.id==b.id}}
                s.onActivity{h->
                    val l=h.lib
                    l.current=original;l.chapters=listOf(oldChapter);l.pages=listOf(oldPath)
                    l.part=0;l.pos=0;l.scrollOffset=0;l.requestId++;l.readerWindowRevision++
                    l.screen=Screen.Reader
                    l.readerPageTerminalFailure(l.requestId,original.id,oldPath,IOException("fixture endpoint unavailable"))
                }
                await(s,"destination visible decode"){l->
                    !l.busy&&l.current.id==target.id&&l.chapters.getOrNull(l.part)==newer&&
                        l.readingSpotFor(target)?.let{it.chapter==newer&&it.page==1&&it.time>destination.time}==true
                }
                s.onActivity{h->
                    val l=h.lib
                    assertTrue(l.shelf.any{sameOwnedBook(it,original)})
                    assertTrue(l.shelf.any{sameOwnedBook(it,target)})
                    l.flushHistory();flushReaderProgress(l);l.go(Screen.Shelf)
                }
                s.recreate()
                await(s,"restart"){it.ready}
                s.onActivity{h->
                    assertEquals(newer,h.lib.readingSpotFor(target)?.chapter)
                    assertEquals(1,h.lib.readingSpotFor(target)?.page)
                }
            }finally{
                s.onActivity{h->
                    val l=h.lib;l.smartReaderFixture502=null;l.go(Screen.Shelf)
                    l.shelf=oldShelf;l.history=oldHistory;l.persistSources(oldProviders)
                    l.prefs.edit().putString("shelf",gson.toJson(oldShelf)).putString("recent",gson.toJson(oldHistory)).commit()
                    l.changeReadingPreference("readerSmartSwitch",oldSmart)
                    targetPaths.forEach{File(h.cacheDir,"rolling_chapters/images/"+releaseSha25650(it.toByteArray(Charsets.UTF_8))+".img").delete()}
                }
                await(s,"cleanup"){!it.sourcesSaving}
            }
        }
    }
}
