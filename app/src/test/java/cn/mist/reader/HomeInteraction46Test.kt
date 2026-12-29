package cn.mist.reader

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class HomeInteraction46Test{
    private fun fixture()=Provider(mapOf(
        "bookSourceName" to "fixture","bookSourceUrl" to "https://fixture.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.books","ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url","ruleChapterList" to "li","ruleChapterName" to "a@text",
        "ruleContentUrl" to "a@href","ruleBookContent" to "img@src",
        "ruleFindUrl" to (1..8).joinToString("\n"){"栏目$it::/feed/$it?p={{page}}"}
    ),true)
    private fun rows(task:DiscoveryTask,iteration:Int=0)=List(4){n->
        val identity=stableRulesFingerprint(mapOf("id" to task.id,"page" to task.page.toString(),
            "n" to n.toString(),"version" to iteration.toString()))
        Book(identity,"样本作品 $n",task.provider.name,"https://fixture.invalid/$identity.jpg",
            sid=task.provider.id,url="https://fixture.invalid/$identity")
    }
    private suspend fun done(c:SelectedDiscoveryController)=withTimeout(5000){while(c.loading)delay(5)}

    @Test fun staleReturnIsSilentAndRetainsExpandedPagesAndLowerSections()=runBlocking{
        val p=fixture();var clock=1000L;var iteration=0
        var gate:CompletableDeferred<Unit>?=null
        val requests=mutableListOf<Pair<String,Int>>()
        val c=SelectedDiscoveryController(this,fetch={task->
            requests.add(task.id to task.page);gate?.await();rows(task,iteration)
        },debounceMs=0,now={clock},recommendationEligible={true})
        c.sourcesChanged(listOf(p));done(c)
        assertEquals(6,c.sections.size)
        val first=c.sections.first().id
        c.loadMore();assertTrue(c.loadingMoreSections);assertFalse(c.manualRefreshing);done(c)
        assertEquals(8,c.sections.size)
        c.loadMore(first);assertFalse(c.manualRefreshing);assertEquals(first,c.loadingSection);done(c)
        val before=c.sections.first().books.map{it.url}
        assertEquals(2,c.sections.first().page)
        assertEquals(8,before.size)
        c.setHomeVisible(false)
        clock+=31*60*1000L;iteration=1;gate=CompletableDeferred()
        requests.clear()
        c.setHomeVisible(true)
        assertEquals(DiscoveryLoadKind.Automatic,c.loadKind)
        assertFalse(c.manualRefreshing)
        assertFalse(c.loadingMoreSections)
        assertEquals(before,c.sections.first().books.map{it.url})
        gate!!.complete(Unit);done(c)
        assertEquals(8,requests.size)
        assertEquals(8,c.sections.size)
        assertEquals(2,c.sections.first().page)
        assertTrue(c.sections.first().books.map{it.url}.containsAll(before))
        assertNull(c.loadKind)
        c.setHomeVisible(false);requests.clear();c.setHomeVisible(true);done(c)
        assertTrue(requests.isEmpty()) // lower sections also refreshed; no repeated return-time load
    }

    @Test fun pullRefreshCanReplacePendingSilentRefreshAndExposeOnlyManualFlag()=runBlocking{
        val p=fixture();var clock=1000L;var gate:CompletableDeferred<Unit>?=null
        val c=SelectedDiscoveryController(this,fetch={task->gate?.await();rows(task)},debounceMs=0,
            now={clock},recommendationEligible={true})
        c.sourcesChanged(listOf(p));done(c);val previous=c.sections
        c.setHomeVisible(false);clock+=31*60*1000L;gate=CompletableDeferred();c.setHomeVisible(true)
        assertFalse(c.manualRefreshing)
        c.refresh()
        assertTrue(c.manualRefreshing)
        assertFalse(c.loadingMoreSections)
        assertEquals(previous,c.sections)
        gate!!.complete(Unit);done(c);assertFalse(c.manualRefreshing)
    }

    @Test fun carouselAnchorAndChapterSearchStayBounded(){
        assertEquals(2,discoveryCarouselIndex(listOf("c","b","a"),"a",0))
        assertEquals(0,discoveryCarouselIndex(listOf("c"),"a",3))
        assertEquals(0,discoveryCarouselIndex(emptyList(),"a",9))
        val chapters=listOf(Chapter("01 开始"),Chapter("02 发现"),Chapter("01 番外"))
        assertEquals(listOf(0,2),detailChapterIndices(chapters," 01 ",false))
        assertEquals(listOf(2,0),detailChapterIndices(chapters,"01",true))
        assertEquals(listOf(0,1,2),detailChapterIndices(chapters,"",false))
    }

    @Test fun collectionProgressIsBookSpecificAndPrivateModeNeverReadsHistory(){
        val b=Book("b","测试");val other=Book("x","其他");val c=Chapter("第一话","/chapter")
        val old=Spot(b,c,1,5,time=10);val latest=Spot(b,c,3,5,time=20)
        val session=Spot(b,c,2,5,time=30)
        assertEquals(latest,collectionResumeSpot(b,listOf(old,latest,Spot(other,c,2,5)),false,null))
        assertEquals(session,collectionResumeSpot(b,listOf(latest),true,session))
        assertNull(collectionResumeSpot(b,listOf(latest),true,null))
        assertNull(collectionResumeSpot(other,listOf(latest),false,session))
        assertNull(collectionResumeSpot(b,listOf(latest.copy(total=0)),false,null))
    }
}
