package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Maintenance502Test {
    private val source=mapOf("bookSourceName" to "fixture","bookSourceUrl" to "https://fixture.invalid",
        "bookSourceType" to "comic","ruleSearchUrl" to "/q?q={{key}}","ruleSearchList" to "@css:li",
        "ruleSearchName" to "text","ruleSearchNoteUrl" to "href",
        "ruleChapterList" to "@css:li","ruleContentUrl" to "href","ruleBookContent" to "img@src")

    @Test fun legacyMetadata30SourcesRoundTripWithoutLosingVariants(){
        val variants=(0 until 30).map{index->
            val rules=source+("ruleBookContent" to "img.img${index}@src")
            Provider(if(index==0)rules else rules+mapOf("checkKeyWord" to "样本",
                "customOrder" to index.toString(),"lastUpdateTime" to "1234"),true)
        }
        assertTrue(variants.all{it.usable})
        val exported=exportNativeSourcePackReport(variants+variants.first())
        assertEquals(30,exported.exported)
        assertEquals(1,exported.skipped)
        assertEquals(1,exported.duplicates)
        assertTrue(exported.issues.single().duplicate)
        assertEquals(0,exported.incompatible)
        val imported=importSourceBatch(exported.json)
        assertEquals(30,imported.accepted.size)
        assertEquals(variants.map{it.remoteIdentity}.toSet(),imported.accepted.map{it.remoteIdentity}.toSet())
    }

    @Test fun unknownOrSensitiveRuleNeverTravels(){
        val bad=Provider(source+("checkKeyWord" to "token=example-secret"))
        val unknown=Provider(source+("unknownRule" to "text"))
        val result=exportNativeSourcePackReport(listOf(Provider(source),bad,unknown))
        assertEquals(1,result.exported)
        assertEquals(2,result.incompatible)
        assertFalse(result.json.contains("example-secret"))
        assertEquals(setOf("敏感、外部脚本或超长声明","含未定义可移植性的声明字段"),result.issues.map{it.reason}.toSet())
    }

    @Test fun localKnownUnreadWinsAndIncomingNewChaptersAreMerged(){
        val local=BookMeta(known=setOf("1","2"),read=setOf("1"),seen=setOf("1","2"))
        val incoming=BookMeta(known=setOf("1","2","3"),read=setOf("2","3"),seen=setOf("1","2","3"))
        val result=mergeRestoredMetadata502(mapOf("work" to local),mapOf("work" to incoming)).getValue("work")
        assertEquals(setOf("1","3"),result.read)
        assertEquals(setOf("1","2","3"),result.known)
        assertEquals(1,result.unread)
        assertEquals(3,result.chapterCount)
    }

    @Test fun failedLocalCopyIndexCommitRollsBackBeforeDeletion(){
        val before=mapOf("shelf" to "old")
        val after=mapOf("shelf" to "new")
        var persisted=before
        var journal=emptySet<String>()
        val ok=commitLocalCopyIndex502(before,after,emptySet(),setOf("123")){rows,cleanup->
            persisted=rows;journal=cleanup;rows==before
        }
        assertFalse(ok)
        assertEquals(before,persisted)
        assertTrue(journal.isEmpty())
    }

    @Test fun localCopyCleanupRejectsSymlinkAndOnlyDeletesOwnedNumericDirectory(){
        val dir=Files.createTempDirectory("mist502-fixture").toFile()
        val outside=Files.createTempDirectory("mist502-original").toFile()
        try{
            val original=File(outside,"keep.png").apply{writeText("fixture")}
            val alias=File(dir,"123")
            Files.createSymbolicLink(alias.toPath(),outside.toPath())
            assertFalse(eraseLocalCopy502(dir,"123"))
            Files.delete(alias.toPath())
            val owned=File(dir,"456").apply{mkdir()}
            File(owned,"copy.png").writeText("fixture")
            assertTrue(eraseLocalCopy502(dir,"456"))
            assertFalse(owned.exists())
            assertTrue(original.isFile)
            assertFalse(eraseLocalCopy502(dir,"../outside"))
        }finally{dir.deleteRecursively();outside.deleteRecursively()}
    }

    @Test fun cacheMetadataFingerprintChangesWhenVisibleFileChanges(){
        val root=Files.createTempDirectory("mist502-stamp").toFile()
        try{
            val folder="00000000-0000-0000-0000-000000000502"
            val dir=File(root,folder).apply{mkdir()}
            val file=File(dir,"0").apply{writeText("a")}
            val row=Saved(Book("book","fixture"),Chapter("chapter"),folder,1,1L,0)
            val first=cacheFileStamp502(root,row)
            assertEquals(first,cacheFileStamp502(root,row))
            file.writeText("different length")
            assertNotEquals(first,cacheFileStamp502(root,row))
            file.delete()
            assertNotEquals(first,cacheFileStamp502(root,row))
        }finally{root.deleteRecursively()}
    }

    @Test fun automaticMetadataCheckAtMostDaily(){
        val now=1_800_000_000_000L
        assertTrue(automaticCheckDue502(now,0))
        assertFalse(automaticCheckDue502(now,now-1000))
        assertTrue(automaticCheckDue502(now,now-24L*60*60*1000))
    }
}
