package cn.mist.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Compiles against the exact 4.9/5.0 baselines and 5.0.1. The CI migration uses
 * the same stable application ID, previous and current version codes, and runner
 * signing certificate. It seeds actual old app data; no uninstall/reset between. */
@RunWith(AndroidJUnit4::class)
class PreserveStable501DeviceTest {
    private val source=Provider(mapOf(
        "bookSourceName" to "迁移501","bookSourceUrl" to "https://migration501.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "a","ruleChapterName" to "text","ruleContentUrl" to "href",
        "ruleBookContent" to "img@src"),true).withCurrentRemoteId()
    private fun book(path:String,name:String):Book {
        val url="https://migration501.invalid/$path"
        return Book(ownedBookId(source.id,url),name,source="迁移501",sid=source.id,url=url,author="作者501")
    }
    private val favorite=book("favorite","收藏作品")
    private val oldUnowned=book("older","未收藏旧作")
    private val lastUnowned=book("latest","最近未收藏")
    private val chapter=Chapter("第3话","https://migration501.invalid/chapter3")
    private val folder="00000000-0000-0000-0000-000000000501"
    private val cover="00000000-0000-0000-0000-000000000502.jpg"
    private val favoriteSpot=Spot(favorite,chapter,2,4,500L)
    private val markedSpot=Spot(favorite,chapter,1,4,450L)
    private val oldSpot=Spot(oldUnowned,chapter,1,8,400L)
    private val lastSpot=Spot(lastUnowned,chapter,3,10,600L)
    private fun waitReady(s:ActivityScenario<Main>){
        repeat(400){var ok=false;s.onActivity{ok=it.lib.ready};if(ok)return;Thread.sleep(50)}
        fail("Library startup timeout")
    }

    @Test fun seedBaseline(){
        val baseline=InstrumentationRegistry.getArguments().getString("migration501Seed")
        assumeTrue(baseline=="49"||baseline=="50"||baseline=="501")
        ActivityScenario.launch(Main::class.java).use{s->
            waitReady(s)
            s.onActivity{host->
                assertEquals("cn.mist.reader.next.preview.stable",host.packageName)
                @Suppress("DEPRECATION") val pkg=host.packageManager.getPackageInfo(host.packageName,0)
                assertEquals(when(baseline){"49"->22L;"50"->23L;else->24L},pkg.longVersionCode)
                assertEquals(when(baseline){"49"->"4.9.0-preview";"50"->"5.0.0";else->"5.0.1"},pkg.versionName)
                val l=host.lib
                val d=File(l.files,folder).apply{mkdirs()}
                val cachedPages=(0..3).map{i->File(d,i.toString()).apply{
                    val bitmap=Bitmap.createBitmap(120,1800,Bitmap.Config.ARGB_8888)
                    try{bitmap.eraseColor(0xffbcd7e9.toInt()+i);outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{bitmap.recycle()}
                }}
                val cd=File(l.files,"shelf-covers").apply{mkdirs()}
                val coverBitmap=Bitmap.createBitmap(12,18,Bitmap.Config.ARGB_8888)
                try{coverBitmap.eraseColor(0xffbcd7e9.toInt());File(cd,cover).outputStream().use{assertTrue(coverBitmap.compress(Bitmap.CompressFormat.JPEG,90,it))}}finally{coverBitmap.recycle()}
                val shelf=listOf(favorite)
                val history=listOf(lastSpot,favoriteSpot,oldSpot)
                val saved=listOf(Saved(favorite,chapter,folder,4,cachedPages.sumOf{it.length()},0))
                l.shelf=shelf;l.history=history;l.saved=saved;l.marks=listOf(markedSpot)
                l.persistSources(listOf(source))
                assertTrue(l.prefs.edit().putString("shelf",gson.toJson(shelf))
                    .putString("recent",gson.toJson(history)).putString("saved",gson.toJson(saved))
                    .putString("marks",gson.toJson(listOf(markedSpot)))
                    .putString("shelfCoverOverrides",gson.toJson(mapOf(favorite.id to cover)))
                    .putBoolean("readerAutoCrop",true).putBoolean("readerShowStatusBar",false)
                    .putBoolean("readerShowTime",baseline=="49").putBoolean("readerShowPageNumber",baseline=="50")
                    .apply{if(baseline=="501")putBoolean("readerShowBottomInfo",true) else remove("readerShowBottomInfo")}.commit())
                storeReaderScrollFor(l,favorite.id,chapter,favoriteSpot.page,1400)
                flushReaderProgress(l)
                assertEquals(1400,readerScrollForBook(l,favorite.id,chapter,favoriteSpot.page))
                assertTrue(host.launcherIcon.select(MistLauncherIcon.Dawn))
            }
            repeat(400){var ok=false;s.onActivity{ok=!it.lib.sourcesSaving&&it.lib.providers.any{p->p.id==source.id}}
                if(ok)return@use;Thread.sleep(50)}
            fail("Baseline fixture source persistence timeout")
        }
    }

    @Test fun verify501(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("migration501Verify")=="true")
        ActivityScenario.launch(Main::class.java).use{s->
            waitReady(s);s.onActivity{host->
                assertEquals("cn.mist.reader.next.preview.stable",host.packageName)
                @Suppress("DEPRECATION") val pkg=host.packageManager.getPackageInfo(host.packageName,0)
                assertEquals(25L,pkg.longVersionCode)
                assertEquals("5.0.2",pkg.versionName)
                val l=host.lib
                assertEquals(favorite.id,l.shelf.single{it.id==favorite.id}.id)
                assertEquals(2,l.readingSpotFor(favorite)?.page)
                assertEquals(1400,readerScrollForBook(l,favorite.id,chapter,favoriteSpot.page))
                assertEquals(markedSpot.page,l.marks.single{it.book.id==favorite.id}.page)
                assertNull("Old non-favorite browse history is no longer retained",l.history.find{it.book.id==oldUnowned.id})
                assertEquals(lastUnowned.id,l.dockSpot?.book?.id)
                assertEquals(favorite.id,l.saved.single{it.folder==folder}.book.id)
                assertTrue(l.providers.any{it.id==source.id&&it.rules==source.rules})
                for(i in 0..3){
                    BitmapFactory.decodeFile(File(l.files,"$folder/$i").path).let{bitmap->
                        assertNotNull("Offline cached page $i",bitmap);assertEquals(120,bitmap!!.width);assertEquals(1800,bitmap.height);bitmap.recycle()
                    }
                }
                BitmapFactory.decodeFile(File(l.files,"shelf-covers/"+cover).path).let{bitmap->assertNotNull(bitmap);bitmap!!.recycle()}
                assertTrue(l.prefs.getString("shelfCoverOverrides","{}")!!.contains(favorite.id))
                assertTrue(l.readerAutoCrop)
                assertFalse(l.readerShowStatusBar)
                assertTrue("Either old page/time switch must migrate",l.prefs.getBoolean("readerShowBottomInfo",false))
                assertEquals(MistLauncherIcon.Dawn,host.launcherIcon.current)
            }
        }
    }
}
