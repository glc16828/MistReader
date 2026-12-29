package cn.mist.reader

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class BackupReliability48Test {
    private val fields=mapOf(
        "bookSourceName" to "分页测试","bookSourceUrl" to "https://fixture.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.works[*]",
        "ruleSearchName" to "$.name","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters[*]","ruleChapterName" to "$.name","ruleContentUrl" to "$.url",
        "ruleBookContent" to "$.pages[*]","ruleChapterUrlNext" to "$.next","ruleContentUrlNext" to "$.next"
    )
    private fun walk(provider:Provider,key:String,initial:String,data:Map<String,String>,list:String):List<String> {
        val base=provider.host
        fun response(path:String)=Rules.root(data.getValue(path)) to (base+path)
        return boundedRulePages(response(initial),provider[key],12,emptyMap(),
            {next,_->response(next.removePrefix(base))}){node,address->
            Rules.values(node,list,true,emptyMap(),address).map{it.toString().trim('"')}
        }
    }
    @Test fun legacyPagingSurvivesEmptyLibraryBackupRoundTrip() {
        val legacy=Provider(fields).withCurrentRemoteId()
        val book=Book("book","作品",sid=legacy.id,url="https://fixture.invalid/work")
        val history=Spot(book,Chapter("第二话","https://fixture.invalid/c2"),3,4)
        val backup=ReaderBackup(providers=listOf(legacy),shelf=listOf(book),history=listOf(history))
        val restored=validatedBackup(String(boundedJsonBytes(portableBackup(backup),BACKUP_STORAGE_LIMIT),Charsets.UTF_8))
        val p=restored.providers.single()
        assertEquals(legacy.id,p.id)
        assertEquals(p.id,restored.history.single().book.sid)
        assertEquals(history.page,restored.history.single().page)
        val chapters=mapOf("/work" to """{"chapters":["第一话","第二话"],"next":"/work?page=2"}""",
            "/work?page=2" to """{"chapters":["第三话","第四话"]}""")
        val pages=mapOf("/c2" to """{"pages":["1.jpg","2.jpg"],"next":"/c2?page=2"}""",
            "/c2?page=2" to """{"pages":["3.jpg","4.jpg"]}""")
        for(source in listOf(legacy,p)) {
            assertEquals(listOf("第一话","第二话","第三话","第四话"),walk(source,"ruleChapterNextUrl","/work",chapters,"$.chapters[*]"))
            assertEquals(listOf("1.jpg","2.jpg","3.jpg","4.jpg"),walk(source,"ruleContentNextUrl","/c2",pages,"$.pages[*]"))
        }
        assertEquals("$.next",p.rules["ruleChapterNextUrl"])
        assertEquals("$.next",p.rules["ruleContentNextUrl"])
    }
    @Test fun explicitNewRuleWinsAndExecutableOldRuleCannotLeak() {
        val p=Provider(fields+mapOf("ruleChapterNextUrl" to "$.modern","ruleContentUrlNext" to "@js:java.ajax('private')"))
        val restored=portableBackup(ReaderBackup(providers=listOf(p))).providers.single()
        assertEquals("$.modern",restored["ruleChapterNextUrl"])
        assertEquals("",restored["ruleContentNextUrl"])
        assertFalse(gson.toJson(restored).contains("private"))
    }
    @Test fun byteLimitCountsUtf8AndJsonDelimitersExactly() {
        for(limit in listOf(64, BACKUP_STORAGE_LIMIT,SOURCE_STORAGE_LIMIT)) {
            val value="雾"+"x".repeat(limit-5)
            assertEquals(limit,boundedJsonBytes(value,limit).size)
            assertEquals(limit-1,boundedJsonBytes(value.dropLast(1),limit).size)
            assertTrue(runCatching{boundedJsonBytes(value+"x",limit)}.isFailure)
        }
    }
    @Test fun interruptedGenerationDoesNotOverwriteVerifiedPrevious() {
        val docs=mutableMapOf("old" to "complete".toByteArray())
        assertTrue(runCatching{verifiedBackupGeneration(
            create={"new"},write={docs[it]="partial".toByteArray();error("disk full")},
            verify={error("must not verify")},discard={docs.remove(it)}
        )}.isFailure)
        assertEquals(setOf("old"),docs.keys)
        assertEquals("complete",String(docs.getValue("old")))
        assertTrue(runCatching{verifiedBackupGeneration(
            create={"new"},write={docs[it]="bad".toByteArray()},
            verify={verifyBackupBytes(ByteArrayInputStream(docs.getValue(it)),"complete".toByteArray())},discard={docs.remove(it)}
        )}.isFailure)
        assertEquals(setOf("old"),docs.keys)
        val good=verifiedBackupGeneration(create={"new"},write={docs[it]="complete".toByteArray()},
            verify={verifyBackupBytes(ByteArrayInputStream(docs.getValue(it)),"complete".toByteArray())},discard={docs.remove(it)})
        assertEquals("new",good);assertEquals(setOf("old","new"),docs.keys)
    }
}
