package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class CacheIntegrity501Test {
    private val book=Book("a","缓存测试",sid="a",url="https://fixture.invalid/a")
    private val chapter=Chapter("第1话","https://fixture.invalid/chapter/1")
    private val folderA="00000000-0000-0000-0000-000000000001"
    private val folderB="00000000-0000-0000-0000-000000000002"
    private val folderC="00000000-0000-0000-0000-000000000003"

    @Test fun missingEmptyAndCorruptPagesNeverCountAsComplete(){
        val root=Files.createTempDirectory("cache501").toFile()
        try{
            val dir=File(root,folderA).apply{mkdir()}
            File(dir,"0").writeText("image")
            File(dir,"2").writeText("invalid")
            File(dir,"3").createNewFile()
            assertEquals(setOf(0,2),checkedCachedPages501(dir,4))
            assertEquals(setOf(0),checkedCachedPages501(dir,4){it.readText()=="image"})
            assertTrue(validCachePageCount501(1));assertTrue(validCachePageCount501(2000))
            assertFalse(validCachePageCount501(0));assertFalse(validCachePageCount501(2001))
            assertTrue(checkedCachedPages501(dir,2001).isEmpty())
            assertNull(cachePageFile501(dir,2000))
        }finally{root.deleteRecursively()}
    }

    @Test fun exactOrderedAddressFingerprintReusesOnlyMatchingOldPageFiles(){
        val urls=listOf("https://fixture.invalid/0","https://fixture.invalid/1","https://fixture.invalid/2")
        val record=Saved(book,chapter,folderA,3,10,0,cacheAddressFingerprint501(urls))
        assertTrue(cacheMayReusePages501(record,urls))
        assertFalse(cacheMayReusePages501(record,urls.reversed()))
        assertFalse(cacheMayReusePages501(record.copy(pageAddressFingerprint=null),urls))
        assertFalse(cacheMayReusePages501(record,urls.dropLast(1)))
        assertNotEquals(cacheAddressFingerprint501(listOf("ab","c")),cacheAddressFingerprint501(listOf("a","bc")))
        val root=Files.createTempDirectory("repair501").toFile()
        try{
            val old=File(root,folderA).apply{mkdir()}
            val staging=File(root,folderB).apply{mkdir()}
            File(old,"0").writeText("image")
            File(old,"2").writeText("image")
            val present=mutableSetOf<Int>()
            copyReusableCachePages501(old,staging,3,present,setOf(2),{it.readText()=="image"})
            assertEquals(setOf(0),present)
            assertEquals("image",File(staging,"0").readText())
            assertFalse(File(staging,"1").exists());assertFalse(File(staging,"2").exists())
            // Before a successful replacement both original files must still exist.
            assertEquals("image",File(old,"0").readText())
            assertEquals("image",File(old,"2").readText())
            File(staging,"1").writeText("image")
            File(staging,"2").writeText("image")
            assertEquals(setOf(0,1,2),checkedCachedPages501(staging,3){it.readText()=="image"})
        }finally{root.deleteRecursively()}
    }

    @Test fun failedAtomicCommitRetainsEveryIndexAndDoesNotAuthorizeCleanup(){
        val row=Saved(book,chapter,folderA,1,1,0)
        val before=CacheIndexSnapshot501(listOf(book),emptyList(),listOf(row),
            listOf(DownloadTask(folderB,book,chapter,0)),emptySet())
        val next=before.copy(shelf=emptyList(),saved=emptyList(),queue=emptyList(),pendingCleanup=setOf(folderA,folderB))
        for(failAt in listOf("shelf","queue")){
            var disk=before
            var memory=before
            val writes=mutableListOf<CacheIndexSnapshot501>()
            val committed=commitCacheIndex501(before,next){snapshot->
                writes+=snapshot;memory=snapshot
                if(snapshot==next&&failAt=="shelf")false
                else if(snapshot==next&&failAt=="queue")throw java.io.IOException("test queue commit")
                else{disk=snapshot;true}
            }
            assertFalse(committed)
            assertEquals(listOf(next,before),writes)
            assertEquals(before,disk);assertEquals(before,memory)
        }
        // Success publishes all metadata and restart journal in one operation.
        var disk=before
        assertTrue(commitCacheIndex501(before,next){disk=it;true})
        assertEquals(next,disk)
        assertEquals(setOf(folderA,folderB),cacheCleanupCandidates501(disk,disk.pendingCleanup))
    }

    @Test fun cleanupAfterRestartRetainsLiveAndUnsafeFoldersAndRetriesFailure(){
        val root=Files.createTempDirectory("journal501").toFile()
        val outside=Files.createTempDirectory("other501").toFile()
        try{
            val live=File(root,folderA).apply{mkdir()}.resolve("0").apply{writeText("kept")}
            val queued=File(root,folderB).apply{mkdir()}.resolve("0").apply{writeText("kept")}
            val outsideFile=File(outside,"keep").apply{writeText("unrelated")}
            val link=File(root,folderC)
            Files.createSymbolicLink(link.toPath(),outside.toPath())
            val snapshot=CacheIndexSnapshot501(listOf(book),emptyList(),listOf(Saved(book,chapter,folderA,1,4,0)),
                listOf(DownloadTask(folderB,book,chapter,0)),setOf(folderA,folderB,folderC,"../"))
            val candidates=cacheCleanupCandidates501(snapshot,snapshot.pendingCleanup)
            assertEquals(setOf(folderC),candidates)
            assertFalse(eraseOwnedCacheFolder501(root,folderC))
            assertTrue(outsideFile.exists())
            // Journal keeps the failed candidate. After fixing the directory,
            // a future retry can safely delete only the now-owned child.
            Files.delete(link.toPath())
            link.mkdir()
            Files.createSymbolicLink(File(link,"outside").toPath(),outside.toPath())
            assertTrue(eraseOwnedCacheFolder501(root,folderC))
            assertFalse(link.exists());assertTrue(outsideFile.exists())
            assertTrue(live.exists());assertTrue(queued.exists())
            assertTrue(eraseOwnedCacheFolder501(root,folderC)) // already cleaned after restart
            assertNull(readCacheDir501(root,"../other501"))
            val legacy=File(root,"legacy-48").apply{mkdir()}
            assertEquals(legacy,readCacheDir501(root,legacy.name))
            assertFalse(eraseOwnedCacheFolder501(root,legacy.name))
        }finally{root.deleteRecursively();outside.deleteRecursively()}
    }

    @Test fun resumingPausedWhileAnotherTaskRunsDoesNotRetryOrDuplicate(){
        val a=DownloadTask(folderA,book,chapter,0,status="已暂停",error="paused")
        val b=DownloadTask(folderB,book,chapter,1,status="下载中")
        val c=DownloadTask(folderC,book,chapter,2,status="失败",error="network")
        val next=resumePausedCacheTasks501(listOf(a,b,c))
        assertEquals("等待",next[0].status);assertEquals("",next[0].error)
        assertEquals(b,next[1]);assertEquals(c,next[2])
        assertEquals(next,resumePausedCacheTasks501(next))
        assertEquals(listOf(folderA),next.filter{it.status=="等待"}.map{it.id})
    }
    @Test fun precedingIndexMutationGateBlocksARecreatedWriterUntilAcknowledged(){
        val token=ShelfIndexCoordinator501.begin()!!
        try{
            val recreated=ShelfIndexCoordinator501.active
            assertSame(token,recreated);assertFalse(token.isCompleted)
            assertNull(ShelfIndexCoordinator501.begin())
        }finally{ShelfIndexCoordinator501.finish(token)}
        assertTrue(token.isCompleted);assertNull(ShelfIndexCoordinator501.active)
    }

}
