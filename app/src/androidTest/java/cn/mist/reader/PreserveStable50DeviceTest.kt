package cn.mist.reader

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Compiles against both the exact 4.9 baseline and 5.0. The CI migration uses
 * the same stable application ID, previous and current version codes, and runner
 * signing certificate. It seeds actual old app data; no uninstall/reset between. */
@RunWith(AndroidJUnit4::class)
class PreserveStable50DeviceTest {
    private val source=Provider(mapOf(
        "bookSourceName" to "迁移50","bookSourceUrl" to "https://migration50.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "a","ruleChapterName" to "text","ruleContentUrl" to "href",
        "ruleBookContent" to "img@src"),true).withCurrentRemoteId()
    private fun book(path:String,name:String):Book {
        val url="https://migration50.invalid/$path"
        return Book(ownedBookId(source.id,url),name,source="迁移50",sid=source.id,url=url,author="作者50")
    }
    private val favorite=book("favorite","收藏作品")
    private val oldUnowned=book("older","未收藏旧作")
    private val lastUnowned=book("latest","最近未收藏")
    private val chapter=Chapter("第3话","https://migration50.invalid/chapter3")
    private val folder="50-migration-cache"
    private val cover="00000000-0000-0000-0000-000000000050.jpg"
    private val favoriteSpot=Spot(favorite,chapter,2,10,500L)
    private val oldSpot=Spot(oldUnowned,chapter,1,8,400L)
    private val lastSpot=Spot(lastUnowned,chapter,3,10,600L)
    private fun waitReady(s:ActivityScenario<Main>){
        repeat(400){var ok=false;s.onActivity{ok=it.lib.ready};if(ok)return;Thread.sleep(50)}
        fail("Library startup timeout")
    }

    @Test fun seed49(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("migration50Seed")=="true")
        ActivityScenario.launch(Main::class.java).use{s->
            waitReady(s)
            s.onActivity{host->
                assertEquals("cn.mist.reader.next.preview.stable",host.packageName)
                @Suppress("DEPRECATION") val pkg=host.packageManager.getPackageInfo(host.packageName,0)
                assertEquals(22L,pkg.longVersionCode)
                assertEquals("4.9.0-preview",pkg.versionName)
                val l=host.lib
                val d=File(l.files,folder).apply{mkdirs()}
                File(d,"0").writeBytes(byteArrayOf(17,19,23))
                val cd=File(l.files,"shelf-covers").apply{mkdirs()}
                File(cd,cover).writeBytes(byteArrayOf(10,11,12))
                val shelf=listOf(favorite)
                val history=listOf(lastSpot,favoriteSpot,oldSpot)
                val saved=listOf(Saved(favorite,chapter,folder,1,3,0))
                l.shelf=shelf;l.history=history;l.saved=saved
                l.persistSources(listOf(source))
                assertTrue(l.prefs.edit().putString("shelf",gson.toJson(shelf))
                    .putString("recent",gson.toJson(history)).putString("saved",gson.toJson(saved))
                    .putString("shelfCoverOverrides",gson.toJson(mapOf(favorite.id to cover)))
                    .putBoolean("readerAutoCrop",true).commit())
                assertTrue(host.launcherIcon.select(MistLauncherIcon.Dawn))
            }
            repeat(400){var ok=false;s.onActivity{ok=!it.lib.sourcesSaving&&it.lib.providers.any{p->p.id==source.id}}
                if(ok)return@use;Thread.sleep(50)}
            fail("4.9 fixture source persistence timeout")
        }
    }

    @Test fun verify50(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("migration50Verify")=="true")
        ActivityScenario.launch(Main::class.java).use{s->
            waitReady(s);s.onActivity{host->
                assertEquals("cn.mist.reader.next.preview.stable",host.packageName)
                @Suppress("DEPRECATION") val pkg=host.packageManager.getPackageInfo(host.packageName,0)
                assertTrue(pkg.longVersionCode>=23)
                assertEquals("5.0.0",pkg.versionName)
                val l=host.lib
                assertEquals(favorite.id,l.shelf.single{it.id==favorite.id}.id)
                assertEquals(2,l.readingSpotFor(favorite)?.page)
                assertNull("Old non-favorite browse history is no longer retained",l.history.find{it.book.id==oldUnowned.id})
                assertEquals(lastUnowned.id,l.dockSpot?.book?.id)
                assertEquals(favorite.id,l.saved.single{it.folder==folder}.book.id)
                assertTrue(l.providers.any{it.id==source.id&&it.rules==source.rules})
                assertArrayEquals(byteArrayOf(17,19,23),File(l.files,folder+"/0").readBytes())
                assertArrayEquals(byteArrayOf(10,11,12),File(l.files,"shelf-covers/"+cover).readBytes())
                assertTrue(l.prefs.getString("shelfCoverOverrides","{}")!!.contains(favorite.id))
                assertTrue(l.readerAutoCrop)
                assertEquals(MistLauncherIcon.Dawn,host.launcherIcon.current)
            }
        }
    }
}
