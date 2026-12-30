package cn.mist.reader

import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Actual Library entry points and on-disk fixtures. Only network responses and
 * an index-commit failure are injected; file checks/queue/transaction are real. */
@RunWith(AndroidJUnit4::class)
class CacheReliability501DeviceTest {
    private fun await(s:ActivityScenario<Main>,label:String,condition:(Library)->Boolean){
        val deadline=System.currentTimeMillis()+25_000
        while(System.currentTimeMillis()<deadline){
            var ok=false;s.onActivity{ok=condition(it.lib)}
            if(ok)return
            Thread.sleep(50)
        }
        fail("缓存测试超时：$label")
    }

    private fun fixtureProvider()=Provider(mapOf(
        "bookSourceName" to "缓存可靠性测试","bookSourceUrl" to "https://cache-fixture.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "li",
        "ruleSearchName" to "text","ruleSearchNoteUrl" to "a@href",
        "ruleChapterList" to "a","ruleChapterName" to "text","ruleContentUrl" to "href",
        "ruleBookContent" to "img@src"
    ),true).withCurrentRemoteId()

    private fun fixtureBook(p:Provider)=canonicalOwnedBook(Book(
        "source48:fixture","缓存测试",sid=p.id,url="https://cache-fixture.invalid/work/"+UUID.randomUUID()
    ))
    private fun png():ByteArray{
        val bitmap=Bitmap.createBitmap(16,20,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        return ByteArrayOutputStream().use{
            bitmap.compress(Bitmap.CompressFormat.PNG,100,it)
            bitmap.recycle();it.toByteArray()
        }
    }
    private val chapter=Chapter("测试第1话","https://cache-fixture.invalid/chapter/1")

    @Test fun missingOfflinePageRepairsThroughNewFolderAndSurvivesRecreation(){
        val provider=fixtureProvider()
        val book=fixtureBook(provider)
        val folder=UUID.randomUUID().toString()
        val urls=List(3){"/img?cache-repair-$it"}
        val image=png()
        val gate=CompletableDeferred<Unit>()
        val calls=mutableListOf<String>()
        lateinit var oldDir:File
        var newFolder:String?=null
        val row=Saved(book,chapter,folder,3,image.size.toLong()*2,0,cacheAddressFingerprint501(urls))
        ActivityScenario.launch(Main::class.java).use{s->
            await(s,"ready"){it.ready}
            var oldSaved:List<Saved> = emptyList()
            var oldWifi=false
            try{
                s.onActivity{h->
                    val l=h.lib
                    oldSaved=l.saved;oldWifi=l.wifiOnly;l.changeWifiOnly(false)
                    oldDir=File(l.files,folder).apply{mkdir()}
                    File(oldDir,"0").writeBytes(image)
                    File(oldDir,"2").writeBytes(image)
                    l.saved=listOf(row)+oldSaved
                    l.providers=l.providers+provider
                    l.cacheCatalogOverride501={_,b->b to listOf(chapter)}
                    l.cachePagesOverride501={_,_,_->urls}
                    l.cacheImageOverride501={path->calls+=path;gate.await();image}
                    l.go(Screen.Downloads)
                    l.openDownloaded(row)
                }
                await(s,"missing offline image"){!it.busy&&it.error.contains("缓存不完整")&&it.pages.isEmpty()}
                s.onActivity{h->
                    assertEquals(false,h.lib.cacheIntegrity501[folder])
                    assertNotNull(h.lib.damagedReaderCache501)
                    h.lib.repairCachedChapter501(row)
                }
                await(s,"missing image requested"){calls==listOf(urls[1])}
                s.onActivity{h->
                    assertTrue(File(oldDir,"0").isFile);assertTrue(File(oldDir,"2").isFile)
                    assertTrue(h.lib.saved.contains(row))
                }
                gate.complete(Unit)
                await(s,"verified replacement"){l->
                    l.saved.any{sameOwnedBook(it.book,book)&&it.folder!=folder}&&
                        l.queue.none{sameOwnedBook(it.book,book)}&&l.transfer?.isCompleted==true
                }
                s.onActivity{h->
                    val l=h.lib
                    val repaired=l.saved.single{sameOwnedBook(it.book,book)}
                    newFolder=repaired.folder
                    assertEquals(3,repaired.count)
                    assertTrue(readerSavedChapterIntact(l.files,repaired.folder,3))
                    assertEquals(listOf(urls[1]),calls)
                    assertTrue(oldDir.exists()) // active reader retains old slices
                    assertTrue(folder in l.pendingCacheCleanup501)
                    l.retryReaderLoad()
                }
                await(s,"offline re-open"){!it.busy&&it.pages.size==3&&it.pages.all{path->path.startsWith("/local/$newFolder/")}}
                s.onActivity{it.lib.back()}
                await(s,"retired folder cleanup"){!oldDir.exists()&&folder !in it.pendingCacheCleanup501}
                s.recreate()
                await(s,"restart index"){it.ready&&it.saved.any{row->row.folder==newFolder}}
                s.onActivity{h->
                    val l=h.lib
                    l.openDownloaded(l.saved.single{it.folder==newFolder})
                }
                await(s,"reopened full offline chapter"){!it.busy&&it.pages.size==3&&it.error.isEmpty()}
            }finally{
                gate.complete(Unit)
                s.onActivity{h->
                    val l=h.lib
                    l.cacheCatalogOverride501=null;l.cachePagesOverride501=null;l.cacheImageOverride501=null
                    l.go(Screen.Downloads);l.clearBookCaches(listOf(book));l.changeWifiOnly(oldWifi)
                }
                await(s,"fixture cleanup"){!it.cacheMutationBusy501&&it.saved.none{row->sameOwnedBook(row.book,book)}}
            }
        }
    }

    @Test fun favoriteDeletionFailureRetainsIndexesAndUnsafeCleanupRetriesAfterRestart(){
        val provider=fixtureProvider()
        val book=fixtureBook(provider)
        val safe=UUID.randomUUID().toString()
        val unsafe=UUID.randomUUID().toString()
        val second=chapter.copy(url=chapter.url+"-2")
        lateinit var safeDir:File
        lateinit var unsafeDir:File
        lateinit var outside:File
        val row=Saved(book,chapter,safe,1,1,0)
        val row2=Saved(book,second,unsafe,1,1,1)
        ActivityScenario.launch(Main::class.java).use{s->
            await(s,"ready"){it.ready}
            try{
                s.onActivity{h->
                    val l=h.lib
                    safeDir=File(l.files,safe).apply{mkdir()}
                    File(safeDir,"0").writeBytes(byteArrayOf(1))
                    outside=File(h.cacheDir,"outside-"+UUID.randomUUID()).apply{mkdir()}
                    File(outside,"0").writeBytes(byteArrayOf(2))
                    unsafeDir=File(l.files,unsafe)
                    Files.createSymbolicLink(unsafeDir.toPath(),outside.toPath())
                    l.saved=listOf(row,row2)+l.saved
                    l.shelf=listOf(book)+l.shelf
                    // Establish both fixture indexes before trying deletion.
                    assertTrue(l.prefs.edit().putString("shelf",gson.toJson(l.shelf))
                        .putString("saved",gson.toJson(l.saved)).commit())
                    l.cacheIndexPermit501={candidate->candidate.shelf.any{sameOwnedBook(it,book)}}
                    l.go(Screen.Shelf);l.deleteFavorites50(setOf(book.id))
                }
                await(s,"failed write"){!it.cacheMutationBusy501}
                s.onActivity{h->
                    val l=h.lib
                    assertTrue(l.shelf.any{sameOwnedBook(it,book)})
                    assertTrue(l.saved.containsAll(listOf(row,row2)))
                    assertTrue(File(safeDir,"0").isFile);assertTrue(File(outside,"0").isFile)
                    assertFalse(safe in l.pendingCacheCleanup501)
                    l.cacheIndexPermit501=null
                }
                s.recreate()
                await(s,"failure retained across restart"){it.ready&&it.shelf.any{b->sameOwnedBook(b,book)}}
                s.onActivity{h->h.lib.deleteFavorites50(setOf(book.id))}
                await(s,"deletion committed"){l->!l.cacheMutationBusy501&&l.shelf.none{sameOwnedBook(it,book)}&&
                    l.saved.none{sameOwnedBook(it.book,book)}&&!safeDir.exists()&&unsafe in l.pendingCacheCleanup501}
                assertTrue(File(outside,"0").isFile)
                s.recreate()
                await(s,"cleanup journal loaded"){it.ready&&unsafe in it.pendingCacheCleanup501}
                s.onActivity{h->
                    Files.delete(unsafeDir.toPath())
                    unsafeDir.mkdir()
                    File(unsafeDir,"0").writeBytes(byteArrayOf(3))
                    h.lib.retryCacheCleanup501()
                }
                await(s,"cleanup retry committed"){
                    if(unsafe in it.pendingCacheCleanup501)it.retryCacheCleanup501()
                    unsafe !in it.pendingCacheCleanup501&&!unsafeDir.exists()
                }
                s.onActivity{h->
                    assertTrue(h.lib.shelf.none{sameOwnedBook(it,book)})
                    assertTrue(h.lib.saved.none{sameOwnedBook(it.book,book)})
                    assertTrue(File(outside,"0").isFile)
                }
            }finally{
                s.onActivity{h->
                    val l=h.lib;l.cacheIndexPermit501=null
                    runCatching{if(Files.isSymbolicLink(unsafeDir.toPath()))Files.delete(unsafeDir.toPath())}
                    runCatching{outside.deleteRecursively()}
                    l.deleteFavorites50(setOf(book.id));l.retryCacheCleanup501()
                }
            }
        }
    }

    @Test fun decodedRetryClearsOnlyItsOwnFailedPage(){
        val provider=fixtureProvider();val book=fixtureBook(provider)
        val folder=UUID.randomUUID().toString()
        val row=Saved(book,chapter,folder,2,1,0)
        ActivityScenario.launch(Main::class.java).use{s->
            await(s,"ready"){it.ready}
            s.onActivity{h->
                val l=h.lib
                val original=l.saved
                try{
                    l.saved=original+row
                    l.reportCachedPageFailure501("/local/$folder/0")
                    l.reportCachedPageFailure501("/local/$folder/1")
                    l.reportCachedPageSuccess502("/local/$folder/0")
                    assertEquals(false,l.cacheIntegrity501[folder])
                    l.reportCachedPageSuccess502("/local/$folder/1")
                    assertNull(l.cacheIntegrity501[folder])
                }finally{l.saved=original}
            }
        }
    }

    @Test fun continuePausedTaskWhileSecondTaskIsRunning(){
        val provider=fixtureProvider();val book=fixtureBook(provider)
        val chapterB=chapter.copy(name="测试第2话",url=chapter.url+"-2")
        val stopA=CompletableDeferred<Unit>()
        val finishA=CompletableDeferred<Unit>()
        val finishB=CompletableDeferred<Unit>()
        val image=png()
        var aCalls=0
        var bCalls=0
        ActivityScenario.launch(Main::class.java).use{s->
            await(s,"ready"){it.ready}
            var oldWifi=false
            try{
                s.onActivity{h->
                    val l=h.lib;oldWifi=l.wifiOnly;l.changeWifiOnly(false)
                    l.providers=l.providers+provider
                    l.current=book;l.chapters=listOf(chapter,chapterB)
                    l.cachePagesOverride501={_,_,c->listOf(if(c==chapter)"A" else "B")}
                    l.cacheImageOverride501={path->
                        if(path=="A"){
                            aCalls++;if(aCalls==1)stopA.await() else finishA.await()
                        }else{bCalls++;finishB.await()};image
                    }
                    l.download(listOf(0))
                }
                await(s,"A active"){aCalls==1}
                s.onActivity{it.lib.pauseDownloads()}
                await(s,"A paused"){l->l.transfer?.isCompleted==true&&l.queue.any{it.chapter==chapter&&it.status=="已暂停"}}
                s.onActivity{it.lib.download(listOf(1))}
                await(s,"B active"){bCalls==1}
                s.onActivity{h->
                    repeat(4){h.lib.resumeDownloads()}
                    assertEquals("等待",h.lib.queue.single{it.chapter==chapter}.status)
                    assertEquals("下载中",h.lib.queue.single{it.chapter==chapterB}.status)
                }
                finishB.complete(Unit)
                await(s,"A retried exactly once"){aCalls==2}
                finishA.complete(Unit)
                await(s,"two completed"){l->l.saved.count{sameOwnedBook(it.book,book)}==2&&
                    l.queue.none{sameOwnedBook(it.book,book)}&&l.transfer?.isCompleted==true}
                assertEquals(2,aCalls);assertEquals(1,bCalls)
            }finally{
                stopA.complete(Unit);finishA.complete(Unit);finishB.complete(Unit)
                s.onActivity{h->
                    val l=h.lib;l.cachePagesOverride501=null;l.cacheImageOverride501=null
                    l.clearBookCaches(listOf(book));l.changeWifiOnly(oldWifi)
                }
                await(s,"fixture cleanup"){!it.cacheMutationBusy501&&it.saved.none{row->sameOwnedBook(row.book,book)}}
            }
        }
    }
}
