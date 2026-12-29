package cn.mist.reader

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class HomeStability44Test {
    private fun source(name:String,feeds:String="推荐::/home?p={{page}}")=Provider(mapOf(
        "bookSourceName" to name,"bookSourceUrl" to "https://${name}.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.books","ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url","ruleChapterList" to "li","ruleChapterName" to "a@text",
        "ruleContentUrl" to "a@href","ruleBookContent" to "img@src","ruleFindUrl" to feeds),true)
    private fun rows(task:DiscoveryTask,count:Int)=List(count){n->
        val url="https://fixture.invalid/${task.page}-$n"
        Book(url,"合成作品 $n",task.provider.name,"https://fixture.invalid/$n.jpg",sid=task.provider.id,url=url)
    }
    private suspend fun idle(c:SelectedDiscoveryController)=withTimeout(5000){while(c.loading)delay(5)}

    @Test fun choosingSameEmptySourceExplicitlyRetriesAndRefreshShrinksFeatures()=runBlocking {
        val p=source("fixture")
        var count=0
        var calls=0
        val c=SelectedDiscoveryController(this,fetch={task->calls++;rows(task,count)},debounceMs=0,recommendationEligible={true})
        c.sourcesChanged(listOf(p));idle(c)
        assertTrue(c.presentation.rows.isEmpty())
        assertEquals(1,calls) // no keyword/search fallback or endless background probing
        count=12;c.choose(p.id);idle(c)
        assertEquals(5,c.presentation.featured.size)
        assertEquals(2,calls)
        val old=c.presentation
        count=1;c.refresh();idle(c)
        assertEquals(1,c.presentation.featured.size)
        assertEquals(5,old.featured.size) // immutable old pager snapshot
        assertNull(c.presentation.featured.getOrNull(4))
        assertEquals(1,c.presentation.rows.single().entries.size)
    }

    @Test fun selectedRowsRemainAfterFailedRefreshAndNavigationBack()=runBlocking{
        val p=source("fixture")
        var fail=false
        val c=SelectedDiscoveryController(this,fetch={task->if(fail)throw IOException("timeout") else rows(task,12)},debounceMs=0,recommendationEligible={true})
        c.sourcesChanged(listOf(p));idle(c)
        val old=c.presentation.featured
        fail=true;c.refresh();idle(c)
        assertEquals(old,c.presentation.featured)
        c.setHomeVisible(false);c.setHomeVisible(true);idle(c)
        assertEquals(old,c.presentation.featured)
        assertTrue(c.hasFailures)
    }

    @Test fun noNetworkUntilVerifiedAndNoReloadForUnchangedSelection()=runBlocking{
        val p=source("fixture")
        val q=source("unverified")
        var eligible=emptySet<String>()
        var calls=0
        val c=SelectedDiscoveryController(this,fetch={task->calls++;rows(task,12)},debounceMs=0,
            recommendationEligible={it.id in eligible})
        c.sourcesChanged(listOf(p,q));idle(c)
        assertEquals(0,calls);assertTrue(c.choices.isEmpty())
        eligible=setOf(p.id);c.healthChanged();idle(c)
        assertEquals(1,calls);assertEquals(p.id,c.selectedId)
        eligible=setOf(p.id,q.id);c.healthChanged();idle(c)
        assertEquals(1,calls);assertEquals(p.id,c.selectedId)
        c.sourcesChanged(listOf(p));idle(c)
        assertEquals(1,calls);assertEquals(p.id,c.selectedId)
    }

    @Test fun legacySearchFallbackAndForeignRowsNeverBecomeRecommendation(){
        val p=source("fixture")
        val task=DiscoveryTask(p,discoveryFeeds(p).single())
        val native=task.section().copy(books=rows(task,8))
        val fallback=DiscoveryTask(p,null,"漫画").section().copy(books=rows(task,8))
        val other=native.copy(id="other",providerId="other")
        val result=buildHomePresentation(p.id,listOf(native,fallback,other),null)
        assertEquals(1,result.rows.size);assertEquals(5,result.featured.size)
        assertEquals(result.featured.first().book.id,result.hero?.id)
        val reordered=native.copy(books=native.books.reversed())
        val next=buildHomePresentation(p.id,listOf(reordered),result.hero)
        assertEquals(result.hero,next.hero)
    }

    @Test fun initialAndShortRailLayoutsDoNotTriggerPaging(){
        assertFalse(homePageNearEnd(false,0,0,3,4))
        assertFalse(homePageNearEnd(true,0,0,3,4))
        assertFalse(homePageNearEnd(true,1,8,4,12))
        assertTrue(homePageNearEnd(true,8,0,10,12))
        assertFalse(homePageNearEnd(true,1,0,-1,1))
    }
}
