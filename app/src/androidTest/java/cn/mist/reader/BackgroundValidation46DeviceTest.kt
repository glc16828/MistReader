package cn.mist.reader

import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackgroundValidation46DeviceTest {
    private fun await(activity:ActivityScenario<Main>,label:String,condition:(Library)->Boolean){
        val deadline=System.currentTimeMillis()+45_000L
        while(System.currentTimeMillis()<deadline){
            var ready=false
            activity.onActivity{ready=condition(it.lib)}
            if(ready)return
            Thread.sleep(100)
        }
        fail("等待后台校验超时：$label")
    }
    private fun fixture(name:String)=mapOf(
        "bookSourceName" to name,"bookSourceUrl" to "https://test.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "li",
        "ruleSearchName" to "text","ruleSearchNoteUrl" to "a@href",
        "ruleChapterList" to "li","ruleChapterName" to "text","ruleContentUrl" to "a@href",
        "ruleBookContent" to "img@src"
    )

    @Test fun newImportsQueueDefaultSmartValidationAndContinueAcrossTabsWithoutDuplicates() {
        val prefix="后台校验设备-"+System.currentTimeMillis()+"-"
        val calls=CopyOnWriteArrayList<Pair<String,String>>()
        val gate=CompletableDeferred<Unit>()
        ActivityScenario.launch(Main::class.java).use{activity->
            await(activity,"ready"){it.ready}
            var oldSmart=true
            activity.onActivity{
                oldSmart=it.lib.smartSourceValidation
                // Verify actual default independent of previous device fixtures.
                it.lib.prefs.edit().remove("smartSourceValidation").commit()
            }
            activity.recreate()
            await(activity,"default"){it.ready}
            try {
                activity.onActivity{host->
                    val l=host.lib
                    assertTrue(l.smartSourceValidation)
                    l.sourceHealthProbeOverride={p,word->
                        calls+=p.name to word
                        gate.await()
                        SourceHealth("正常","本地合成验证")
                    }
                    l.go(Screen.Sources)
                    val source=File(host.cacheDir,"background-fixture.json")
                    source.writeText(Gson().toJson((0..2).map{fixture(prefix+it)}))
                    l.prepareSourceImport(Uri.fromFile(source))
                }
                await(activity,"preview"){it.previewSources.size==3&&!it.importing}
                activity.onActivity{assertFalse(it.lib.testingSources);it.lib.confirmSourceImport()}
                await(activity,"first workers"){
                    !it.importing&&!it.sourcesSaving&&it.testingSources&&it.sourceTestTotal==3&&calls.size==2
                }
                activity.onActivity{ host->
                    val l=host.lib
                    val items=l.providers.filter{it.name.startsWith(prefix)}
                    val third=items.single{it.name==prefix+"2"}
                    assertTrue(l.testSources(listOf(third),"指定作品"))
                    assertFalse(l.testSources(items.filter{it.name==prefix+"0"},"重复"))
                    l.go(Screen.Shelf)
                    assertEquals(Screen.Shelf,l.screen)
                    assertTrue(l.testingSources)
                }
                gate.complete(Unit)
                await(activity,"finished"){!it.testingSources&&it.sourceTestDone==3&&it.sourceTestCompletion>0}
                activity.onActivity {host->
                    val l=host.lib
                    assertEquals(Screen.Shelf,l.screen)
                    assertEquals(3,calls.map{it.first}.distinct().size)
                    assertEquals(3,calls.size)
                    assertEquals("指定作品",calls.single{it.first==prefix+"2"}.second)
                    assertTrue(l.providers.filter{it.name.startsWith(prefix)}.all{l.sourceInfo[it.id]?.status=="正常"})
                    // Re-import identical local identities; no more background work.
                    l.importSource(Uri.fromFile(File(host.cacheDir,"background-fixture.json")))
                }
                await(activity,"duplicate import"){!it.importing&&!it.sourcesSaving&&it.providers.count{p->p.name.startsWith(prefix)}==3}
                activity.onActivity{
                    assertFalse(it.lib.testingSources)
                    assertEquals(3,calls.size)
                }
            }finally{
                gate.complete(Unit)
                activity.onActivity{host->
                    host.lib.cancelSourceTests()
                    host.lib.sourceHealthProbeOverride=null
                    host.lib.changeSmartSourceValidation(oldSmart)
                    host.lib.deleteSources(host.lib.providers.filter{it.name.startsWith(prefix)}.mapTo(hashSetOf()){it.id})
                }
            }
            await(activity,"cleanup"){!it.sourcesSaving&&it.providers.none{p->p.name.startsWith(prefix)}}
        }
    }
}
