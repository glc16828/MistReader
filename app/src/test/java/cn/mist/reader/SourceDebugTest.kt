package cn.mist.reader

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SourceDebugTest {
    private val provider=Provider(mapOf(
        "bookSourceName" to "调试样本",
        "bookSourceUrl" to "https://test.invalid",
        "ruleSearchUrl" to "/search?q={{searchKey}}",
        "ruleSearchList" to "li","ruleSearchName" to "a@text","ruleSearchNoteUrl" to "a@href",
        "ruleSearchCoverUrl" to "img@src",
        "ruleChapterList" to "li","ruleChapterName" to "a@text","ruleContentUrl" to "a@href",
        "ruleBookContent" to "img@src"),true)
    private val book=Book("test","漫画","调试样本","https://test.invalid/cover.jpg",url="https://test.invalid/book")
    private val chapter=Chapter("第一话","https://test.invalid/chapter")
    private val backend=SourceDebugBackend(
        search={_,_->listOf(book)},image={},
        catalog={_,b->b to listOf(chapter)},pages={_,_,_->listOf("https://test.invalid/1.jpg")})

    @Test fun allStagesPass(){
        runBlocking {
            val results=mutableListOf<SourceDebugStage>()
            debugSource(provider,"漫畫",backend){results+=it}
            assertEquals(listOf("搜索","封面","目录","画页","推荐"),results.map{it.label})
            assertTrue(results.take(4).all{it.outcome==DebugOutcome.Pass})
            assertEquals(DebugOutcome.Skipped,results.last().outcome)
        }
    }

    @Test fun debuggerChecksFirstAndLastActualSampleWithoutClaimingAllPages()=runBlocking {
        val decoded=mutableListOf<String>()
        val results=mutableListOf<SourceDebugStage>()
        debugSource(provider,"虚构",SourceDebugBackend(
            search=backend.search,image={decoded+=it},catalog=backend.catalog,
            pages={_,_,_->listOf("first","middle","last")})){results+=it}
        assertEquals(listOf(book.cover,"first","last"),decoded)
        val stage=results.first{it.label=="画页"}
        assertEquals(DebugOutcome.Pass,stage.outcome)
        assertTrue(stage.detail.contains("其余未验证"))
    }

    @Test fun noSearchResultIsUncertainAndSkipsFurtherRequests(){
        runBlocking {
            var nextCalled=false
            val results=mutableListOf<SourceDebugStage>()
            debugSource(provider,"unknown",SourceDebugBackend(
                search={_,_->emptyList()},image={nextCalled=true},
                catalog={_,b->nextCalled=true;b to listOf(chapter)},
                pages={_,_,_->nextCalled=true;emptyList()})){results+=it}
            assertFalse(nextCalled)
            assertEquals(DebugOutcome.Warning,results.first().outcome)
            assertTrue(results.drop(1).all{it.outcome==DebugOutcome.Skipped})
        }
    }

    @Test fun optionalCoverFailureDoesNotPreventReadingCheck(){
        runBlocking {
            val results=mutableListOf<SourceDebugStage>()
            debugSource(provider,"漫画",SourceDebugBackend(
                search=backend.search,image={if(it==book.cover)error("HTTP 403")},
                catalog=backend.catalog,pages=backend.pages)){results+=it}
            assertEquals(DebugOutcome.Warning,results[1].outcome)
            assertEquals(DebugOutcome.Pass,results.first{it.label=="画页"}.outcome)
        }
    }

    @Test fun incompatibleRuleNeverExecutesAndIdentifiesField(){
        runBlocking {
            var called=false
            val results=mutableListOf<SourceDebugStage>()
            debugSource(provider.copy(rules=provider.rules+("ruleSearchName" to "@js:anything")),
                "漫画",SourceDebugBackend(search={_,_->called=true;emptyList()},image={called=true},
                    catalog={_,b->called=true;b to emptyList()},pages={_,_,_->called=true;emptyList()})){results+=it}
            assertFalse(called)
            assertEquals(DebugOutcome.Fail,results.first().outcome)
            assertTrue(results.first().detail.contains("ruleSearchName"))
        }
    }
    @Test fun recommendationIsIndependentlyCheckedWithoutSearchResults()=runBlocking{
        val p=provider.copy(rules=provider.rules+("ruleRecommendUrl" to "/recommend"))
        val results=mutableListOf<SourceDebugStage>()
        debugSource(p,"未知",SourceDebugBackend(
            search={_,_->emptyList()},image=backend.image,catalog=backend.catalog,pages=backend.pages,
            discover={_,_->listOf(book)})){results+=it}
        assertEquals(DebugOutcome.Warning,results.first{it.label=="搜索"}.outcome)
        assertEquals(DebugOutcome.Pass,results.first{it.label=="推荐"}.outcome)
        assertEquals(DebugOutcome.Pass,results.first{it.label=="画页"}.outcome)
    }
}
