package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class SmartReaderTest {
    private val original=Book("a","雾漫：远行 1",sid="one",author="作者 A")
    private fun other(title:String=original.title,author:String=original.author)=
        Book("b",title,sid="two",author=author)
    @Test fun confirmsOnlyTitleAndAuthorIdentity() {
        assertEquals(AlternativeMatch.Confirmed,alternativeMatch(original,other("雾漫:远行 １","作者 a")))
        assertEquals(AlternativeMatch.Unverified,alternativeMatch(original,other("雾漫远行 1")))
        assertEquals(AlternativeMatch.Different,alternativeMatch(original,other("雾漫：远行 2")))
        assertEquals(AlternativeMatch.Unverified,alternativeMatch(original,other(author="作者 B")))
        assertEquals(AlternativeMatch.Different,alternativeMatch(original,other().copy(sid="one")))
        assertEquals(AlternativeMatch.Unverified,alternativeMatch(original,other(author="")))
        assertEquals(AlternativeMatch.Unverified,alternativeMatch(original,other(author="未知")))
        assertEquals(AlternativeMatch.Unverified,alternativeMatch(original,other("雾漫：远行 1（漫画）")))
        assertEquals(AlternativeMatch.Different,alternativeMatch(original,other("另一本完全不同的漫画")))
        assertEquals(sourceIdentity(original.title),alternativeQuery("雾漫：远行 1（漫画）"))
    }
    @Test fun dockIgnoresUnavailableSourceAndDoesNotRevealOrdinaryHistoryInPrivacyMode(){
        val older=Spot(original,Chapter("第三话","https://one.invalid/3"),3,20,1L)
        val deleted=Spot(other(),Chapter("第四话","https://two.invalid/4"),2,15,2L)
        val anonymous=Spot(Book("s0","演示"),Chapter("全一话"),0,3,3L)
        val records=listOf(deleted,anonymous,older)
        val eligible:(Spot)->Boolean={dockSpotEligible(it,setOf("one")){false}}
        assertEquals(older,sessionDockSpot(records,false,null,eligible))
        assertNull(sessionDockSpot(records,true,null,eligible))
        assertEquals(older,sessionDockSpot(emptyList(),true,older,eligible))
        assertNull(sessionDockSpot(records,true,deleted,eligible))
        // Offline copies of the exact old chapter may remain usable after source removal.
        assertEquals(deleted,sessionDockSpot(records,false,null){dockSpotEligible(it,emptySet()){s->s==deleted}})
        assertFalse(dockSpotEligible(anonymous,emptySet()){true})
    }
    @Test fun chaptersUseUniqueNamesNotIndexes() {
        val one=Chapter("第 01 话","https://one.invalid/1")
        val two=Chapter("第2话","https://one.invalid/2")
        val targetOne=Chapter("第1话","https://two.invalid/a")
        val targetTwo=Chapter("第2话","https://two.invalid/b")
        assertEquals(targetTwo,equivalentChapter(two,listOf(one,two),listOf(targetTwo,targetOne)))
        assertEquals(targetOne,equivalentChapter(one,listOf(one,two),listOf(targetTwo,targetOne)))
        assertNull(equivalentChapter(one,listOf(one,two),listOf(targetOne,targetOne.copy(url="duplicate"))))
        assertNull(equivalentChapter(one,listOf(one,one.copy(url="duplicate")),listOf(targetOne)))
        assertNull(equivalentChapter(one,listOf(one,two),listOf(targetTwo)))
        assertNull(equivalentChapter(one,listOf(one,two),listOf(Chapter("第1话 特别篇"))))
        assertNull(equivalentChapter(one,listOf(one,two),listOf(Chapter("第1.5话"))))
    }
    @Test fun preservesPageAndOffsetForIdenticalPagination() {
        assertEquals(ReaderPosition(5,120),switchedReaderPosition(5,120,10,10))
        assertEquals(ReaderPosition(9,0),switchedReaderPosition(20,120,10,10))
    }
    @Test fun mapsDifferentPaginationConservatively() {
        assertEquals(ReaderPosition(10,0),switchedReaderPosition(5,120,11,21))
        assertEquals(ReaderPosition(2,0),switchedReaderPosition(4,120,5,3))
        assertEquals(ReaderPosition(0,0),switchedReaderPosition(5,120,10,1))
        assertEquals(ReaderPosition(7,0),switchedReaderPosition(7,120,0,10))
    }
    @Test fun sourceLookupBatchesBoundedAndFair() {
        val ids=(1..45).map(Int::toString)
        val first=nextAlternativeBatch(ids,emptySet())
        val second=nextAlternativeBatch(ids,first.toSet())
        assertEquals(12,first.size)
        assertEquals(12,second.size)
        assertEquals("13",second.first())
        assertTrue(first.intersect(second.toSet()).isEmpty())
        assertEquals(emptyList<String>(),nextAlternativeBatch(ids,ids.toSet()))
        assertEquals(3,AlternativeParallelism)
    }
}
