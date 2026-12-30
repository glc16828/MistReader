package cn.mist.reader

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** These methods use APIs shared by 4.8 and 4.9; seed with the old binary first. */
@RunWith(AndroidJUnit4::class)
class PreservePreview49DeviceTest {
    private val source = Provider(mapOf("bookSourceName" to "迁移49",
        "bookSourceUrl" to "https://migration49.invalid",
        "ruleSearchUrl" to "/search?q={{key}}", "ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "a", "ruleChapterName" to "text", "ruleContentUrl" to "href",
        "ruleBookContent" to "img@src"), false).withCurrentRemoteId()
    private val url="https://migration49.invalid/work"
    private val book=Book(ownedBookId(source.id,url),"迁移作品49",source="迁移49",sid=source.id,url=url,author="作者49")
    private val chapter=Chapter("第3话","https://migration49.invalid/chapter3")
    private val folder="49-migration-fixture"
    private val cover="00000000-0000-0000-0000-000000000049.jpg"
    private fun ready(s:ActivityScenario<Main>){
        repeat(400){var ok=false;s.onActivity{ok=it.lib.ready};if(ok)return;Thread.sleep(50)}
        fail("Library startup timeout")
    }
    @Test fun seed48(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("migration49Seed")=="true")
        ActivityScenario.launch(Main::class.java).use{s->
            ready(s)
            s.onActivity{host->
                val l=host.lib
                val d=File(l.files,folder).apply{mkdirs()}
                File(d,"0").writeBytes(byteArrayOf(17,19,23))
                val cd=File(l.files,"shelf-covers").apply{mkdirs()}
                File(cd,cover).writeBytes(byteArrayOf(10,11,12))
                val shelf=listOf(book)
                val history=listOf(Spot(book,chapter,2,10,49L))
                val saved=listOf(Saved(book,chapter,folder,1,3,0))
                l.shelf=shelf;l.history=history;l.saved=saved
                l.persistSources(listOf(source))
                assertTrue(l.prefs.edit().putString("shelf",gson.toJson(shelf))
                    .putString("recent",gson.toJson(history)).putString("saved",gson.toJson(saved))
                    .putString("shelfCoverOverrides",gson.toJson(mapOf(book.id to cover)))
                    .putBoolean("readerAutoCrop",true).commit())
                // An existing launcher alias must stay enabled across icon art changes.
                assertTrue(host.launcherIcon.select(MistLauncherIcon.Dawn))
            }
            repeat(400){var ok=false;s.onActivity{ok=!it.lib.sourcesSaving&&it.lib.providers.any{p->p.id==source.id}}
                if(ok)return@use;Thread.sleep(50)}
            fail("4.8 fixture source persistence timeout")
        }
    }
    @Test fun verify49(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("migration49Verify")=="true")
        ActivityScenario.launch(Main::class.java).use{s->
            ready(s);s.onActivity{host->
                val l=host.lib
                assertEquals(book.id,l.shelf.single{it.id==book.id}.id)
                assertEquals(2,l.history.single{it.book.id==book.id}.page)
                assertEquals(book.id,l.saved.single{it.folder==folder}.book.id)
                assertTrue(l.providers.any{it.id==source.id&&it.rules==source.rules})
                assertArrayEquals(byteArrayOf(17,19,23),File(l.files,folder+"/0").readBytes())
                assertArrayEquals(byteArrayOf(10,11,12),File(l.files,"shelf-covers/"+cover).readBytes())
                assertTrue(l.prefs.getString("shelfCoverOverrides","{}")!!.contains(book.id))
                assertTrue(l.readerAutoCrop)
                assertEquals(MistLauncherIcon.Dawn,host.launcherIcon.current)
            }
        }
    }
}
