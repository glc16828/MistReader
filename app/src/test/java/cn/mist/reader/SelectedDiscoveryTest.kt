package cn.mist.reader

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SelectedDiscoveryTest {
    private fun source(name:String,feeds:String="/home?p={{page}}")=Provider(mapOf(
        "bookSourceName" to name,"bookSourceUrl" to "https://${name}.invalid",
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.books","ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url","ruleChapterList" to "li","ruleChapterName" to "a@text",
        "ruleContentUrl" to "a@href","ruleBookContent" to "img@src","ruleFindUrl" to feeds),true)
    private fun rows(task:DiscoveryTask,count:Int=18)=List(count){n->
        val id="${task.provider.id}-${task.id}-${task.page}-$n"
        // The identity embeds source rules (including {{key}}); a real work URL doesn't.
        val path=stableRulesFingerprint(mapOf("id" to id))
        Book(id,"合成漫画 $n",task.provider.name,"https://fixture.invalid/$path.png",
            sid=task.provider.id,url="https://fixture.invalid/$path")
    }
    private suspend fun finish(c:SelectedDiscoveryController)=withTimeout(5000){while(c.loading)delay(5)}

    @Test fun onlySelectedSourceFetchesAndSelectionPersists()=runBlocking {
        val a=source("alpha","排行::/rank?p={{page}}\n最新更新::/new")
        val b=source("beta","连载::/serial")
        val seen=mutableListOf<String>();var choice="";var disk="[]"
        val c=SelectedDiscoveryController(this,fetch={task->seen+=task.provider.id;rows(task)},debounceMs=0,recommendationEligible={true},
            readChoice={choice},writeChoice={choice=it},readCache={disk},writeCache={disk=it})
        c.setHomeVisible(false);c.sourcesChanged(listOf(a,b));assertTrue(seen.isEmpty())
        c.setHomeVisible(true);finish(c)
        assertEquals(a.id,choice);assertEquals(setOf(a.id),seen.toSet())
        assertEquals(listOf("排行","最新更新"),c.sections.map{it.title})
        assertEquals(18,c.sections.first().books.size)
        c.choose(b.id);finish(c)
        assertEquals(b.id,choice);assertTrue(c.sections.all{it.providerId==b.id})
        val restored=SelectedDiscoveryController(this,fetch={throw IOException("timeout")},debounceMs=0,recommendationEligible={true},
            readChoice={choice},readCache={disk})
        restored.sourcesChanged(listOf(a,b));finish(restored)
        assertEquals(b.id,restored.selectedId);assertTrue(restored.sections.all{it.providerId==b.id&&it.cached})
        c.choose(a.id);finish(c)
        assertTrue(c.sections.all{it.providerId==a.id})
    }

    @Test fun pageTwoAppendsOnlyDeclaredUniqueResultsAndStopsAtRepeat()=runBlocking{
        val a=source("alpha","排行::/rank?p={{page}}\n已完结::/done")
        val rule=discoveryFeeds(a).first()
        assertEquals("https://alpha.invalid/rank?p=2",discoveryPageAddress(a,rule,2))
        assertNull(discoveryPageAddress(a,discoveryFeeds(a).last(),2))
        val c=SelectedDiscoveryController(this,fetch={task->rows(if(task.page>2)task.copy(page=2) else task)},debounceMs=0,recommendationEligible={true})
        c.sourcesChanged(listOf(a));finish(c)
        val rank=c.sections.first();assertTrue(rank.canLoadMore);assertEquals(18,rank.books.size)
        c.loadMore(rank.id);finish(c)
        assertEquals(36,c.sections.first().books.size);assertEquals(2,c.sections.first().page)
        c.loadMore(rank.id);finish(c)
        assertEquals(36,c.sections.first().books.size);assertFalse(c.sections.first().canLoadMore)
    }

    @Test fun switchingLateResponseCannotEnterCurrentPageAndLazySectionsRemainNamed()=runBlocking{
        val a=source("alpha");val b=source("beta",(1..8).joinToString("\n"){"分类$it::/category/$it"})
        val c=SelectedDiscoveryController(this,fetch={task->
            if(task.provider.id==a.id)delay(120)
            rows(task)
        },debounceMs=0,recommendationEligible={true})
        c.sourcesChanged(listOf(a,b));delay(10);c.choose(b.id);finish(c)
        assertEquals(6,c.sections.size);assertTrue(c.hasMore)
        assertTrue(c.sections.all{it.providerId==b.id})
        c.loadMore();finish(c)
        assertEquals(8,c.sections.size);assertFalse(c.hasMore)
        assertEquals((1..8).map{"分类$it"},c.sections.map{it.title})
    }

    @Test fun declaredCategoryListKeepsMoreThanSixteen() {
        val a=source("alpha",(1..26).joinToString("\n"){"分类$it::/category/$it?p={{page}}"})
        val rules=discoveryFeeds(a)
        assertEquals(26,rules.size)
        assertEquals("分类26",rules.last().title)
        assertEquals("https://alpha.invalid/category/26?p=2",discoveryPageAddress(a,rules.last(),2))
    }
    @Test fun realDiscoveryParserDoesNotStopAtTwentyFour() {
        val a=source("alpha");val feed=discoveryFeeds(a).single()
        val parsed=Network.discoveryBooks(a,feed,Rules.root("""{"books":[${(1..40).joinToString(","){"""{"title":"书$it","url":"/$it"}"""}}]}"""),feed.address)
        assertEquals(40,parsed.size)
    }
}
