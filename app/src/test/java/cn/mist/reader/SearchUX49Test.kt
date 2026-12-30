package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class SearchUX49Test {
    private fun source(i:Int)=Provider(mapOf(
        "bookSourceName" to "合成图源 $i","bookSourceUrl" to "https://source$i.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters","ruleChapterName" to "$.title","ruleContentUrl" to "$.url",
        "ruleBookContent" to "$.images"
    ),true)
    private fun book(source:Provider,url:String,author:String,title:String="合成漫画",cover:String=""):Book =
        Book(ownedBookId(source.id,source.host+"/"+url),title,source.name,cover,
            sid=source.id,url=source.host+"/"+url,author=author)

    @Test fun verifiedSourceWinsConfirmedGroupButSameTitleUnknownAndDistinctAuthorRemainSeparate(){
        val a=source(1);val b=source(2);val c=source(3);val d=source(4)
        assertTrue(a.readUsable);assertTrue(b.searchUsable)
        val first=book(a,"work","作者甲",cover="/img?fixture")
        val best=book(b,"work","作者甲")
        val unknown=book(c,"work","")
        val distinct=book(d,"work","作者乙")
        val cards=searchCards49(listOf(first,first,best,unknown,distinct),listOf(a,b,c,d),
            mapOf(b.id to SourceHealth("正常",lastVerifiedAt=100)),emptyList())
        assertEquals(3,cards.size)
        val confirmed=cards.single{it.confirmed.size==2}
        assertEquals(best.id,confirmed.representative.id)
        assertTrue(confirmed.ambiguous.isEmpty())
        val unresolved=cards.single{it.representative.id==unknown.id}
        assertTrue(unresolved.ambiguous.map{it.id}.containsAll(listOf(first.id,best.id,unknown.id,distinct.id)))
        // Another known author isn't merged, even if a third result lacks author data.
        assertEquals(listOf(distinct.id),cards.single{it.representative.id==distinct.id}.confirmed.map{it.id})
    }

    @Test fun differentURLsFromSameSourceNeverAutoMergeAndDisabledIsNotOffered(){
        val a=source(1);val b=source(2)
        val x=book(a,"edition1","作者");val y=book(a,"edition2","作者")
        val z=book(b,"edition3","作者")
        val cards=searchCards49(listOf(x,y,z),listOf(a,b.copy(active=false)),emptyMap(),emptyList())
        assertEquals(2,cards.size)
        assertTrue(cards.all{it.confirmed.size==1&&it.ambiguous.map{b->b.id}.toSet()==setOf(x.id,y.id)})
    }

    @Test fun anonymousAndUnknownAuthorVariantsNeverAutoOpenOrShareStableKey(){
        val a=source(1);val b=source(2);val c=source(3)
        val x=book(a,"x","anonymous");val y=book(b,"y"," ANONYMOUS ");val z=book(c,"z","作者未知")
        val previous=searchCards49(listOf(x,y,z),listOf(a,b,c),emptyMap(),emptyList())
        val reprioritized=searchCards49(listOf(x,y,z),listOf(a,b,c),mapOf(b.id to SourceHealth("正常")),emptyList())
        assertEquals(3,previous.size)
        assertTrue(previous.all{it.confirmed.size==1&&it.ambiguous.size==3})
        assertEquals(3,previous.map{it.key}.toSet().size)
        assertEquals(previous.map{it.key},reprioritized.map{it.key})
    }

    @Test fun historyIsBoundedCaseFoldedAndIndividuallyRemovable(){
        val input=(1..40).map{"item $it"}
        val stored=rememberSearchWord49(input," Item 2 ")
        assertEquals(30,stored.size)
        assertEquals("Item 2",stored.first())
        assertEquals(1,stored.count{sourceIdentity(it)=="item 2"})
        assertFalse(forgetSearchWord49(stored,"item 2").any{sourceIdentity(it)=="item 2"})
        assertTrue(normalizeSearchHistory49(listOf(" ","","  ")).isEmpty())
        assertEquals(160,normalizeSearchWord49("x".repeat(300)).length)
    }

    @Test fun diagonalVerticalInputAndClosedRightSwipeNeverLockHorizontal(){
        val s=12f
        assertEquals(SourceSwipeIntent49.Pending,sourceSwipeIntent49(-5f,3f,s,false))
        assertEquals(SourceSwipeIntent49.Vertical,sourceSwipeIntent49(-14f,23f,s,false))
        assertEquals(SourceSwipeIntent49.Vertical,sourceSwipeIntent49(30f,1f,s,false))
        assertEquals(SourceSwipeIntent49.Horizontal,sourceSwipeIntent49(-24f,3f,s,false))
        assertEquals(SourceSwipeIntent49.Horizontal,sourceSwipeIntent49(30f,1f,s,true))
    }
}
