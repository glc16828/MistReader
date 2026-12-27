package cn.mist.reader

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class RecommendationBackendTest {
    private fun source(i:Int, vararg extra:Pair<String,String>) = Provider(mapOf(
        "bookSourceName" to "测试$i", "bookSourceUrl" to "https://source$i.invalid",
        "ruleSearchUrl" to "/search?q={{searchKey}}", "ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "li", "ruleChapterName" to "a@text",
        "ruleContentUrl" to "a@href", "ruleBookContent" to "img@src",
    )+extra.toMap(),true)

    private fun result(task:DiscoveryTask)=listOf(
        Book(task.provider.id+"|/book","合成测试漫画",task.provider.name,
            sid=task.provider.id,url="https://fixture.invalid/book")
    )

    private suspend fun await(controller:DiscoveryController) {
        withTimeout(5_000) { while(controller.loading) delay(5) }
    }

    @Test fun plannerUsesOnlyRealRecommendationThenSearchFallbackAndPrioritizesHealthy()=runBlocking {
        val a=source(0,"ruleFindUrl" to "分类::/genre\n月榜::/rank")
        val b=source(1,"ruleRecommendUrl" to "/rec")
        val c=source(2,"ruleRecommendUrl" to "/rec")
        val d=source(3,"ruleRecommendUrl" to "/rec").copy(active=false)
        val plan=buildHomeRecommendationPlan(listOf(a,b,c,d),mapOf(c.id to 10))
        assertEquals(listOf(c.id,b.id),plan.explicit.map{it.provider.id})
        assertTrue(plan.explicit.all{it.rule?.kind==DiscoveryKind.Recommendation})
        assertEquals(listOf(c.id,a.id,b.id),plan.fallback.map{it.provider.id})
        assertTrue(plan.fallback.all{it.rule==null})
    }

    @Test fun fallbackWalksPastFirstThreeAndStopsWithSuccessfulRowsOnly()=runBlocking {
        val sources=(0..30).map(::sourceSimple)
        val calls=mutableListOf<String>()
        val controller=DiscoveryController(this, fetch={ task ->
            calls+=task.provider.id
            if(task.provider.id in sources.take(3).map{it.id}) throw IOException("Read timed out")
            result(task)
        },debounceMs=0)
        controller.sourcesChanged(sources)
        await(controller)
        assertEquals(HOME_RECOMMENDATION_TARGET,controller.sections.size)
        assertTrue(controller.sections.all{it.books.isNotEmpty() && it.searchFallback && it.error==null})
        assertTrue(controller.sections.none { it.providerId in sources.take(3).map{p->p.id} })
        assertTrue(calls.size>3 && calls.size<=HOME_REQUEST_LIMIT)
    }

    private fun sourceSimple(i:Int)=source(i)

    @Test fun boundedBatchesOnTotalFailureAndNoFirstLaunchNetwork()=runBlocking {
        var calls=0
        var active=0
        var peak=0
        val controller=DiscoveryController(this,fetch={
            calls++;active++;peak=maxOf(peak,active)
            try {delay(5);throw IOException("HTTP 403")} finally {active--}
        },debounceMs=0)
        controller.sourcesChanged(emptyList())
        await(controller)
        assertEquals(0,calls)
        controller.setHomeVisible(false)
        controller.sourcesChanged((0..100).map(::sourceSimple))
        await(controller)
        assertEquals(0,calls) // Importing while in source management does not contact websites.
        controller.setHomeVisible(true)
        await(controller)
        assertEquals(HOME_REQUEST_LIMIT,calls)
        assertTrue(peak in 1..3)
        assertTrue(controller.sections.isEmpty())
        assertFalse(controller.status.contains("403"))
    }

    @Test fun persistedGoodResultsSurviveTimeoutButNotDisableEditOrExpiry()=runBlocking {
        var clock=100_000L
        var disk="[]"
        val a=source(8)
        val first=DiscoveryController(this,fetch={result(it)},now={clock},debounceMs=0,
            readCache={disk},writeCache={disk=it})
        first.sourcesChanged(listOf(a));await(first)
        assertEquals(1,first.sections.size)
        assertEquals(1,decodeRecommendationCache(disk).size)

        clock+=60*60*1000L
        val second=DiscoveryController(this,fetch={throw IOException("Chain validation failed")},
            now={clock},debounceMs=0,readCache={disk},writeCache={disk=it})
        second.sourcesChanged(listOf(a));await(second)
        assertEquals(1,second.sections.size)
        assertNull(second.sections.single().error)
        val goodDisk=disk
        second.sourcesChanged(listOf(a.copy(active=false)));await(second)
        assertTrue(second.sections.isEmpty());assertTrue(decodeRecommendationCache(disk).isEmpty())

        disk=goodDisk
        val edited=a.copy(rules=a.rules+("ruleSearchName" to "$.name"))
        val third=DiscoveryController(this,fetch={throw IOException("Read timed out")},now={clock},
            debounceMs=0,readCache={disk},writeCache={disk=it})
        third.sourcesChanged(listOf(edited));await(third)
        assertTrue(third.sections.isEmpty())
        disk=goodDisk;clock+=HOME_CACHE_MAX_AGE+1
        val expired=DiscoveryController(this,fetch={throw IOException("Read timed out")},now={clock},
            debounceMs=0,readCache={disk},writeCache={disk=it})
        expired.sourcesChanged(listOf(a));await(expired)
        assertTrue(expired.sections.isEmpty())
    }

    @Test fun localizedTransportFailuresAndRuleFailureRemainDistinct(){
        assertEquals("HTTPS 证书验证失败",sourceDiagnostic("Chain validation failed"))
        assertEquals("连接超时",sourceDiagnostic("Read timed out"))
        assertEquals("域名无法解析",sourceDiagnostic("Unable to resolve host source.invalid"))
        assertEquals("网络连接中断",sourceDiagnostic("stream was reset: PROTOCOL_ERROR"))
        assertEquals("网站拒绝访问",sourceDiagnostic("HTTP 403"))
        assertEquals("待检查",sourceFailureStatus("HTTP 403"))
        assertEquals("失败",sourceFailureStatus("响应不是图片"))
    }
}
