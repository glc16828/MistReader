package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderWindow49Test {
    private fun chapter(i:Int)=Chapter("第${i}话","https://fixture.invalid/chapter/$i")
    private fun slice(i:Int,count:Int=3)=ReaderSlice49(i,chapter(i),List(count){"/img?fixture-page-$it"},"exact-rules")

    @Test fun insertionPreservesEveryVisiblePageIdentityAcrossAdjacentChapters() {
        val current=slice(5)
        val original=ReaderWindow49(listOf(current))
        val keys=original.pages().map{it.key}
        val extended=original.add(slice(6)).add(slice(4)).add(slice(7))
        assertEquals(listOf(4,5,6,7),extended.slices.map{it.part})
        assertEquals(keys,extended.pages().filter{it.slice.part==5}.map{it.key})
        assertEquals(12,extended.pages().map{it.key}.distinct().size)
        // All fixture paths repeat across chapters; page identity cannot be the URL.
        assertEquals(3,extended.pages().map{it.path}.distinct().size)
        assertEquals("4:2",extended.pages()[2].key)
        assertEquals("5:0",extended.pages()[3].key)
        assertSame(extended,extended.add(slice(9))) // refuse remote/disconnected slice
    }
    @Test fun rollingWindowRetainsOneBackTwoAheadAndVisibleBoundary() {
        val window=ReaderWindow49((3..7).map{slice(it)})
        val atFive=window.retain(5,emptySet())
        assertEquals(listOf(4,5,6,7),atFive.slices.map{it.part})
        assertEquals(listOf(3,4,5,6,7),window.retain(5,setOf(3,4)).slices.map{it.part})
        val atSix=atFive.add(slice(8)).retain(6,emptySet())
        assertEquals(listOf(5,6,7,8),atSix.slices.map{it.part})
        assertSame(window,window.add(slice(8))) // bounded temporary capacity
    }
    @Test fun spreadsNeverCombineTwoDifferentChapters() {
        val window=ReaderWindow49(listOf(slice(0,3),slice(1,3)))
        val grouped=window.spreads(true,false)
        assertEquals(listOf(listOf("0:0","0:1"),listOf("0:2"),
            listOf("1:0","1:1"),listOf("1:2")),grouped.map{g->g.map{it.key}})
        assertEquals(6,window.spreads(false,true).size)
    }
    @Test fun boundedFallbackOnlyForTechnicalForwardFailure() {
        val timeout=java.io.IOException("连接超时")
        assertTrue(forwardWindowSmartFallback(1,true,false,false,true,timeout))
        assertFalse(forwardWindowSmartFallback(-1,true,false,false,true,timeout))
        assertFalse(forwardWindowSmartFallback(1,true,true,false,true,timeout))
        assertFalse(forwardWindowSmartFallback(1,true,false,true,true,timeout))
        assertFalse(forwardWindowSmartFallback(1,false,false,false,true,timeout))
        assertFalse(forwardWindowSmartFallback(1,true,false,false,false,timeout))
        assertFalse(forwardWindowSmartFallback(1,true,false,false,true,java.io.IOException("HTTP 403")))
        assertFalse(forwardWindowSmartFallback(1,true,false,false,true,java.io.IOException("需要登录")))
    }
    @Test fun savedAdjacentChapterMustContainEveryOwnedFile() {
        val root=java.nio.file.Files.createTempDirectory("reader-owned49").toFile()
        try{
            val dir=java.io.File(root,"chapter").apply{mkdirs()}
            java.io.File(dir,"0").writeText("local art")
            assertFalse(readerSavedChapterIntact(root,"chapter",2))
            java.io.File(dir,"1").writeText("local art")
            assertTrue(readerSavedChapterIntact(root,"chapter",2))
            java.io.File(dir,"1").writeBytes(byteArrayOf())
            assertFalse(readerSavedChapterIntact(root,"chapter",2))
            assertFalse(readerSavedChapterIntact(root,"../",1))
        }finally{root.deleteRecursively()}
    }
    @Test fun resumeCatalogRequiresExactOwnerRuleAndChapterAndExpires() {
        var time=1000L
        val cache=ReaderCatalog49{time}
        val book=Book("fixture","Fixture",sid="s1",url="https://fixture.invalid/work")
        val chapters=listOf(chapter(0),chapter(1))
        cache.put(book,"r1",chapters)
        assertEquals(book to chapters,cache.get(book,"r1",chapters[1]))
        assertNull(cache.get(book.copy(sid="s2"),"r1",chapters[1]))
        assertNull(cache.get(book,"r2",chapters[1]))
        assertNull(cache.get(book,"r1",chapter(2)))
        cache.put(book,"r2",listOf(chapters[0],chapters[0]))
        assertNull(cache.get(book,"r2",chapters[0]))
        time+=600_001L
        assertNull(cache.get(book,"r1",chapters[1]))
        cache.put(book,"r1",chapters)
        cache.clear()
        assertNull(cache.get(book,"r1",chapters[1]))
    }
}
