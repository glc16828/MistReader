package cn.mist.reader

import android.util.AtomicFile
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import com.google.gson.JsonParser

/** Actual Library auto-backup -> preview -> restore entry points, no network.
 * Synthetic public-response fixtures are decoded by the normal parser; the
 * state and pixel offsets are restored through SharedPreferences on device. */
@RunWith(AndroidJUnit4::class)
class BackupReliability501DeviceTest {
    private val host="https://backup501.invalid"
    private val state="""{"chapter":{"access":"free","isVip":false,"requiresLogin":false,"pageCount":2,"pages":[{"image":"/art/1.webp"},{"image":"/art/2.jpg"}]}}"""
    private fun provider(binding:Boolean):Provider = Provider(mapOf(
        "bookSourceName" to if(binding)"备份501绑定" else "备份501脚本",
        "bookSourceUrl" to host,"bookSourceType" to "comic",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.works[*]",
        "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters[*]","ruleChapterName" to "$.title",
        "ruleContentUrl" to "$.url","rulePageRender" to HYDRATION_DOM_MODE,
        "ruleHydrationArray" to "$.chapter.pages","ruleBookContent" to "$.image"
    )+(if(binding)mapOf("ruleHydrationBinding" to "window.__CHAPTER_DATA__")
        else mapOf("ruleHydrationScript" to "reader-state")),true).withCurrentRemoteId()
    private fun html(binding:Boolean):String = if(binding)
        """<html><body><script>window.__CHAPTER_DATA__ = $state;</script></body></html>"""
        else """<html><body><script id="reader-state" type="application/json">$state</script></body></html>"""
    private fun await(s:ActivityScenario<Main>,label:String,test:(Library)->Boolean){
        repeat(600){var ok=false;s.onActivity{ok=test(it.lib)};if(ok)return;Thread.sleep(50)}
        fail("timeout: $label")
    }

    @Test fun automaticBackupRestoresBothHydrationStylesAndRealResumeMerge(){
        val sources=listOf(provider(false),provider(true))
        val ch=Chapter("第1话","$host/chapter")
        val a=Book("backup501-A","备份 A",sid=sources[0].id,url="$host/bookA")
        val b=Book("backup501-B","备份 B",sid=sources[1].id,url="$host/bookB")
        val older=Spot(a,ch,1,5,100L)
        val newer=older.copy(time=200L)
        val other=Spot(b,ch,1,5,300L)
        ActivityScenario.launch(Main::class.java).use { scenario->
            await(scenario,"ready"){it.ready&&!it.sourcesSaving}
            lateinit var lib:Library
            lateinit var oldProviders:List<Provider>
            lateinit var oldShelf:List<Book>
            lateinit var oldHistory:List<Spot>
            lateinit var oldMarks:List<Spot>
            lateinit var oldOffsets:Map<String,*>
            var oldAuto=false
            var oldSmartSwitch=true
            lateinit var file:File
            var oldBytes:ByteArray?=null
            scenario.onActivity { activity->
                lib=activity.lib
                oldProviders=lib.providers;oldShelf=lib.shelf;oldHistory=lib.history
                oldMarks=lib.marks
                oldOffsets=lib.prefs.all.toMap()
                oldAuto=lib.autoBackup;oldSmartSwitch=lib.readerSmartSwitch
                file=File(lib.files,"library-backup.json")
                oldBytes=runCatching{AtomicFile(file).readFully()}.getOrNull()
                lib.changeAutoBackup(false)
                lib.changeReadingPreference("readerSmartSwitch",false)
                lib.shelf=oldShelf+a
                lib.history=listOf(older)+oldHistory.filterNot{it.book.id in setOf(a.id,b.id)}
                storeReaderScrollFor(lib,a.id,ch,older.page,200)
                lib.flushHistory()
                lib.persistSources(oldProviders+sources)
            }
            try {
                await(scenario,"source commit"){!it.sourcesSaving&&it.providers.map{p->p.id}.containsAll(sources.map{p->p.id})}
                scenario.onActivity{it.lib.changeAutoBackup(true)}
                await(scenario,"local backup source and old offset"){
                    runCatching {
                        val raw=validatedBackup(String(AtomicFile(file).readFully(),Charsets.UTF_8))
                        raw.providers.map{p->p.id}.containsAll(sources.map{p->p.id}) &&
                            raw.history.any{spot->spot.book.id==a.id&&spot.time==older.time} &&
                            raw.settings["reader.scrolls"]?.asString?.let{encoded->
                                JsonParser.parseString(encoded).asJsonArray.any{row->
                                    row.asJsonObject.get("key").asString==backupScrollKey501(a.id,ch) &&
                                        row.asJsonObject.get("offset").asInt==200
                                }
                            }==true
                    }.getOrDefault(false)
                }
                val preview=runBlocking{withContext(Dispatchers.Main){lib.previewBackup(null)}}
                val restored=preview.backup.providers.filter{p->sources.any{it.id==p.id}}
                assertEquals(2,restored.size)
                restored.forEach{p->
                    val index=sources.indexOfFirst{it.id==p.id}
                    assertTrue(p.readUnsupportedReason.orEmpty(),p.readUsable)
                    assertEquals(sources[index].rules,p.rules)
                    assertEquals(listOf("$host/art/1.webp","$host/art/2.jpg"),
                        selectLiteralDomPageValues(p,Rules.root(html(index==1)),"$host/episode/one"))
                }
                scenario.onActivity{
                    lib.changeAutoBackup(false)
                    lib.persistSources(oldProviders)
                    lib.shelf=oldShelf+listOf(a,b)
                    lib.history=listOf(other,newer)+oldHistory.filterNot{it.book.id in setOf(a.id,b.id)}
                    storeReaderScrollFor(lib,a.id,ch,newer.page,1400)
                    storeReaderScrollFor(lib,b.id,ch,other.page,820)
                    lib.flushHistory();flushReaderProgress(lib)
                }
                await(scenario,"remove fixture providers"){!it.sourcesSaving&&it.providers.none{p->sources.any{src->src.id==p.id}}}
                scenario.onActivity{
                    val extra=Book("backup502-blocked","恢复期间新增",sid=sources[0].id,url="$host/blocked")
                    lib.restorePreviewedBackup(preview)
                    assertTrue(lib.restoreMutationBusy502)
                    lib.addFavoriteBook49(extra)
                    assertFalse(lib.shelf.any{it.id==extra.id})
                }
                await(scenario,"restore commit"){!it.importing&&!it.sourcesSaving&&it.providers.map{p->p.id}.containsAll(sources.map{p->p.id})}
                scenario.onActivity{
                    assertEquals(newer.time,lib.readingSpotFor(a)?.time)
                    assertEquals(1400,readerScrollForBook(lib,a.id,ch,newer.page))
                    assertEquals(other.time,lib.readingSpotFor(b)?.time)
                    assertEquals(820,readerScrollForBook(lib,b.id,ch,other.page))
                }
                scenario.recreate()
                await(scenario,"restart restore"){it.ready&&!it.sourcesSaving}
                scenario.onActivity{
                    lib=it.lib
                    assertEquals(newer.time,lib.readingSpotFor(a)?.time)
                    assertEquals(1400,readerScrollForBook(lib,a.id,ch,newer.page))
                    assertEquals(820,readerScrollForBook(lib,b.id,ch,other.page))
                    assertEquals(2,lib.providers.count{p->sources.any{src->src.id==p.id}&&p.readUsable})
                }
            }finally{
                scenario.onActivity{
                    lib=it.lib
                    lib.changeAutoBackup(false)
                    lib.shelf=oldShelf;lib.history=oldHistory;lib.marks=oldMarks
                    lib.persistSources(oldProviders)
                    lib.flushHistory()
                    val editor=lib.prefs.edit()
                    for(key in setOf("shelf","recent","marks","bookMeta","categories","reader.scrolls","dockResumeCleared50",
                        "localBackupAt","externalBackupAt","autoBackup"))when(val value=oldOffsets[key]){
                        is String->editor.putString(key,value)
                        is Boolean->editor.putBoolean(key,value)
                        is Long->editor.putLong(key,value)
                        else->editor.remove(key)
                    }
                    assertTrue(editor.commit())
                }
                await(scenario,"remove test providers"){!it.sourcesSaving&&it.providers.map{p->p.id}==oldProviders.map{p->p.id}}
                if(oldBytes==null)AtomicFile(file).delete() else writeAtomicBytes(AtomicFile(file),oldBytes!!,BACKUP_STORAGE_LIMIT)
                scenario.onActivity{
                    it.lib.changeReadingPreference("readerSmartSwitch",oldSmartSwitch)
                    it.lib.changeAutoBackup(oldAuto)
                }
            }
        }
    }
}
