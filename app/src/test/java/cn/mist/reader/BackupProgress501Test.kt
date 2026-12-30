package cn.mist.reader

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class BackupProgress501Test {
    private val chapter=Chapter("第1话","https://fixture.invalid/c1")
    private fun book(id:String,sid:String="source-a")=Book(id,"作品 $id",sid=sid,url="https://fixture.invalid/$id")
    private fun spot(book:Book,time:Long,page:Int=1,c:Chapter=chapter)=Spot(book,c,page,8,time)
    private fun rows(vararg values:Pair<Spot,Int>) = JsonArray().apply{
        values.forEach{(spot,offset)->add(JsonObject().apply {
            addProperty("key",backupScrollKey501(spot.book.id,spot.chapter))
            addProperty("page",spot.page);addProperty("offset",offset)
        })}
    }.toString()
    private fun offset(raw:String,spot:Spot):Int? =
        JsonParser.parseString(raw).asJsonArray.firstOrNull{
            it.asJsonObject.get("key").asString==backupScrollKey501(spot.book.id,spot.chapter)
                &&it.asJsonObject.get("page").asInt==spot.page
        }?.asJsonObject?.get("offset")?.asInt
    private fun restore(local:List<Spot>,incoming:List<Spot>,localRows:String?,newRows:String?):String {
        val merged=compactReadingSpots50(local+incoming,(local+incoming).map{it.book})
        return mergeRestoredScrolls501(localRows,newRows,local,incoming,merged)
    }

    @Test fun olderSnapshotAndEqualTimestampDoNotOverwriteSamePageOrOtherBook(){
        val a=spot(book("A"),200L);val b=spot(book("B"),300L)
        val old=a.copy(time=100L)
        val current=rows(a to 1400,b to 820)
        val stale=rows(old to 200)
        for(other in listOf(old,a)){
            val restored=restore(listOf(a,b),listOf(other),current,stale)
            assertEquals(1400,offset(restored,a));assertEquals(820,offset(restored,b))
        }
    }

    @Test fun newerPageAndOffsetAreOneRecordWithoutOldOffsetFallback(){
        val a=spot(book("A"),100L,page=1);val b=spot(book("B"),110L)
        val newer=a.copy(time=200L,page=2)
        val saved=rows(a to 300,b to 550)
        val fresh=restore(listOf(a,b),listOf(newer),saved,rows(newer to 420))
        assertEquals(420,offset(fresh,newer));assertEquals(550,offset(fresh,b))
        assertNull(offset(fresh,a))
        val missing=restore(listOf(a,b),listOf(newer),saved,rows(a to 200))
        assertNull(offset(missing,newer));assertNull(offset(missing,a));assertEquals(550,offset(missing,b))
        val samePage=a.copy(time=201L)
        assertNull(offset(restore(listOf(a),listOf(samePage),saved,null),samePage))
    }

    @Test fun differentChapterLeavesOtherOwnedOffsetAndEmptyLibraryCanRestore(){
        val a=spot(book("A"),100L);val newer=a.copy(time=200L,chapter=Chapter("第2话","https://fixture.invalid/c2"))
        val result=restore(listOf(a),listOf(newer),rows(a to 500),rows(newer to 120))
        assertEquals(500,offset(result,a));assertEquals(120,offset(result,newer))
        val empty=restore(emptyList(),listOf(newer),null,rows(newer to 120))
        assertEquals(120,offset(empty,newer))
    }

    @Test fun backupRetainsCacheOwnershipButNeverRestoresOlderBrowsingHistory(){
        val a=spot(book("cache-only"),200L)
        val b=spot(book("favorite"),400L)
        val old=spot(book("old-browsing"),100L)
        val local=spot(book("local").copy(local=true,pages=listOf("/private/local")),300L)
        val raw=ReaderBackup(shelf=listOf(b.book),history=listOf(a,b,old,local),
            settings=mapOf("reader.scrolls" to JsonPrimitive(rows(a to 40,b to 80,old to 10,local to 50))))
        val exported=BackupPreview.of(raw,listOf(a.book))
        assertEquals(listOf(b.book,a.book),exported.backup.history.map{it.book})
        assertEquals(2,exported.skippedProgress)
        val settings=exported.backup.settings.getValue("reader.scrolls").asString
        assertEquals(40,offset(settings,a));assertEquals(80,offset(settings,b))
        assertNull(offset(settings,old));assertNull(offset(settings,local))
        val decoded=validatedBackup(String(boundedJsonBytes(exported.backup,BACKUP_STORAGE_LIMIT),Charsets.UTF_8))
        assertEquals(listOf(b.book,a.book),BackupPreview.of(decoded,listOf(a.book)).backup.history.map{it.book})
        val fresh=BackupPreview.of(decoded)
        assertEquals(listOf(b.book),fresh.backup.history.map{it.book})
        assertEquals(1,fresh.skippedProgress)
        assertNull(offset(fresh.backup.settings.getValue("reader.scrolls").asString,a))
    }

    @Test fun legacyOpaqueSameIdCannotImportOtherOwnersOffset(){
        val a=spot(book("opaque","source-a"),100L)
        val b=spot(book("opaque","source-b"),200L)
        val exported=portableBackupScrolls501(rows(b to 999),listOf(b),listOf(a,b))
        assertNull(offset(exported,b))
        val restored=restore(listOf(a),listOf(b),null,rows(b to 999))
        assertNull(offset(restored,b))
    }

    @Test fun incompleteOldHydrationBackupReportsSourceNameAndDoesNotImportBrokenSource(){
        val p=Provider(mapOf(
            "bookSourceName" to "损坏装载样本","bookSourceUrl" to "https://fixture.invalid",
            "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.works[*]",
            "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
            "ruleChapterList" to "$.chapters[*]","ruleContentUrl" to "$.url",
            "rulePageRender" to HYDRATION_DOM_MODE,"ruleBookContent" to "$.image"
        ),true).withCurrentRemoteId()
        val old=validatedBackup(String(boundedJsonBytes(ReaderBackup(providers=listOf(p)),BACKUP_STORAGE_LIMIT),Charsets.UTF_8))
        val preview=BackupPreview.of(old)
        assertEquals(0,preview.sources);assertEquals(1,preview.skipped)
        assertTrue(preview.sourceIssues.single().contains("损坏装载样本"))
        assertTrue(preview.sourceIssues.single().contains("重新导入"))
    }
}
