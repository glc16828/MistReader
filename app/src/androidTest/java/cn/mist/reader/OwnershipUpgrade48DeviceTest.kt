package cn.mist.reader

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

// Seed method deliberately uses only 4.7 APIs. It can be compiled on 4.7 and
// invoked separately before installing 4.8 over the application.
@RunWith(AndroidJUnit4::class)
class OwnershipUpgrade48DeviceTest {
    private val url="https://migration.invalid/work"
    private val legacy="同名迁移|"+url
    private fun provider(pages:String)=Provider(mapOf("bookSourceName" to "同名迁移",
        "bookSourceUrl" to "https://migration.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "a","ruleChapterName" to "text","ruleContentUrl" to "href",
        "ruleBookContent" to pages),false).withCurrentRemoteId()
    private val pa=provider("img.a@src")
    private val pb=provider("img.b@src")
    private val a=Book(legacy,"迁移A",source="同名迁移",sid=pa.id,url=url)
    private val b=a.copy(title="迁移B",sid=pb.id)
    private val c=Chapter("第一话","https://migration.invalid/chapter")
    private val folder="48-ownership-fixture"
    private val cover="00000000-0000-0000-0000-000000000048.jpg"
    private fun ready(s:ActivityScenario<Main>){
        repeat(400){
            var ok=false;s.onActivity{ok=it.lib.ready}
            if(ok)return
            Thread.sleep(50)
        }
        fail("Library startup timeout")
    }
    @Test fun seed47(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("ownershipMigrationSeed")=="true")
        ActivityScenario.launch(Main::class.java).use { scenario->
            ready(scenario)
            scenario.onActivity { host->
                val l=host.lib
                val d=File(l.files,folder).apply{mkdirs()}
                File(d,"0").writeBytes(byteArrayOf(1,2,3))
                val cd=File(l.files,"shelf-covers").apply{mkdirs()}
                File(cd,cover).writeBytes(byteArrayOf(4,5,6))
                val shelf=listOf(a)
                val recent=listOf(Spot(a,c,0,1,10L),Spot(b,c,2,10,20L))
                val saved=listOf(Saved(a,c,folder,1,3,0))
                // The same legacy ID appears in two source-owned histories, so the
                // id-only cover cannot be attributed safely. Both histories must stay.
                l.shelf=shelf;l.history=recent;l.saved=saved
                l.persistSources(listOf(pa,pb))
                assertTrue(l.prefs.edit().putString("shelf",gson.toJson(shelf))
                    .putString("recent",gson.toJson(recent)).putString("saved",gson.toJson(saved))
                    .putString("shelfCoverOverrides",gson.toJson(mapOf(legacy to cover))).commit())
            }
            repeat(400){
                var saved=false;scenario.onActivity{saved=!it.lib.sourcesSaving&&it.lib.providers.map{p->p.id}.containsAll(listOf(pa.id,pb.id))}
                if(saved)return@use
                Thread.sleep(50)
            }
            fail("4.7 fixture source persistence timeout")
        }
    }

    @Test fun verify48(){
        assumeTrue(InstrumentationRegistry.getArguments().getString("ownershipMigrationVerify")=="true")
        ActivityScenario.launch(Main::class.java).use { scenario->
            ready(scenario)
            scenario.onActivity{host->
                val l=host.lib
                val sa=l.shelf.single{it.sid==a.sid}
                val ha=l.history.single{it.book.sid==a.sid};val hb=l.history.single{it.book.sid==b.sid}
                val download=l.saved.single{it.folder==folder}
                assertTrue(l.providers.map{it.id}.containsAll(listOf(pa.id,pb.id)))
                assertNotEquals(pa.id,pb.id)
                assertNotEquals(ha.book.id,hb.book.id)
                assertEquals(sa.id,ha.book.id)
                assertEquals(sa.id,download.book.id)
                assertEquals(0,ha.page);assertEquals(2,hb.page)
                assertTrue(File(l.files,folder+"/0").isFile)
                assertTrue(File(l.files,"shelf-covers/"+cover).isFile)
                assertFalse(l.prefs.getString("shelfCoverOverrides","{}")!!.contains(ha.book.id))
            }
        }
    }
}
