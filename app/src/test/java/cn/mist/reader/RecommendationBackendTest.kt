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

    @Test fun plannerUsesOnlyExplicitFeedsAndPrioritizesHealthy()=runBlocking {
        val a=source(0,"ruleFindUrl" to "分类::/genre\n月榜::/rank")
        val b=source(1,"ruleRecommendUrl" to "/rec")
        val c=source(2,"ruleRecommendUrl" to "/rec")
        val d=source(3,"ruleRecommendUrl" to "/rec").copy(active=false)
        val plan=buildHomeRecommendationPlan(listOf(a,b,c,d),mapOf(c.id to 10))
        assertEquals(listOf(c.id,a.id,b.id),plan.explicit.map{it.provider.id})
        assertEquals(listOf(DiscoveryKind.Recommendation,DiscoveryKind.Ranking,DiscoveryKind.Recommendation),
            plan.explicit.map{it.rule?.kind})
        assertEquals(listOf(a.id),plan.fallback.map{it.provider.id})
        assertTrue(plan.fallback.all{it.rule?.kind==DiscoveryKind.Category})
        val searchOnly=buildHomeRecommendationPlan(listOf(source(50)))
        assertTrue(searchOnly.explicit.isEmpty()&&searchOnly.fallback.isEmpty())
        assertEquals("漫画",searchOnly.search.single().query)
        val adult=source(80,"bookSourceGroup" to "R18","ruleRecommendUrl" to "/rec")
        assertTrue(buildHomeRecommendationPlan(listOf(adult)).explicit.isEmpty())
    }

    @Test fun realFeedsWalkPastFirstThreeAndPublishSuccessfulRowsOnly()=runBlocking {
        val sources=(0..30).map(::sourceSimple)
        val calls=mutableListOf<String>()
        val controller=DiscoveryController(this, fetch={ task ->
            calls+=task.provider.id
            if(task.provider.id in sources.take(3).map{it.id}) throw IOException("Read timed out")
            result(task)
        },debounceMs=0)
        controller.sourcesChanged(sources)
        await(controller)
        assertTrue(controller.sections.size in HOME_RECOMMENDATION_TARGET..HOME_CACHE_ENTRIES)
        assertTrue(controller.sections.all{it.books.isNotEmpty() && !it.searchFallback && it.error==null})
        assertTrue(controller.sections.none { it.providerId in sources.take(3).map{p->p.id} })
        assertTrue(calls.size>3 && calls.size<=HOME_REQUEST_LIMIT)
    }

    private fun sourceSimple(i:Int)=source(i,"ruleRecommendUrl" to "/rec")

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
        val a=sourceSimple(8)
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

    @Test fun exactTitleAndAuthorMergeConservativelyAndKeepAlternatives() {
        val a=sourceSimple(10);val b=sourceSimple(11)
        fun book(p:Provider,path:String,title:String,author:String,cover:String="")=Book(
            p.id+path,title,p.name,cover,sid=p.id,url="https://fixture.invalid/$path",author=author)
        val first=book(a,"a","同一漫画","作者","https://fixture.invalid/a.jpg")
        val same=book(b,"b"," 同一漫画 ","作者")
        val differentAuthor=book(b,"c","同一漫画","别人")
        val noAuthorA=book(a,"d","缺少作者","")
        val noAuthorB=book(b,"e","缺少作者","")
        val adult=book(a,"f","成人向","作者")
        val rec=DiscoverySection("rec",a.id,a.name,"官方推荐",DiscoveryKind.Recommendation,
            books=listOf(first,first,noAuthorA,adult))
        val rank=DiscoverySection("rank",b.id,b.name,"站点排行",DiscoveryKind.Ranking,
            books=listOf(same,differentAuthor,noAuthorB))
        val merged=aggregateHomeBooks(listOf(rec,rank))
        assertEquals(4,merged.size)
        assertEquals(first,merged.first().book)
        assertEquals(listOf(same.copy(title="同一漫画")),merged.first().alternatives)
        assertEquals(DiscoveryKind.Recommendation,merged.first().kind)
        assertEquals(DiscoveryKind.Ranking,merged[2].kind)
        assertEquals(merged.map{it.key}.distinct().size,merged.size)
        assertTrue(aggregateHomeBooks(listOf(rec.copy(searchFallback=true))).isEmpty())
    }

    @Test fun refreshPublishesOnceInStablePlanOrderAndRotatesBeyondFirstBudget()=runBlocking {
        var clock=100_000L
        val sources=(0..40).map(::sourceSimple)
        val seen=mutableListOf<String>()
        val controller=DiscoveryController(this,fetch={task->
            seen+=task.provider.id
            delay(if(task.provider.id==sources[0].id)25 else 3)
            result(task)
        },now={clock},debounceMs=0)
        controller.sourcesChanged(sources);await(controller)
        val previous=controller.sections.map{it.providerId}
        assertEquals(sources.take(previous.size).map{it.id},previous)
        val firstCalls=seen.toSet()
        clock+=60*60*1000
        controller.refresh()
        delay(10)
        assertEquals(previous,controller.sections.map{it.providerId}) // no completion-order mutation
        await(controller)
        assertTrue(seen.any{it !in firstCalls})
        assertTrue(controller.sections.isNotEmpty())
    }

    @Test fun failedRecommendationDoesNotCooldownIndependentRankingCapability()=runBlocking {
        val a=source(19,"ruleRecommendUrl" to "/rec","ruleRankUrl" to "/rank")
        val kinds=mutableListOf<DiscoveryKind?>()
        val controller=DiscoveryController(this,fetch={task->
            kinds+=task.rule?.kind
            if(task.rule?.kind==DiscoveryKind.Recommendation)throw IOException("HTTP 403")
            result(task)
        },debounceMs=0)
        controller.sourcesChanged(listOf(a));await(controller)
        assertEquals(listOf(DiscoveryKind.Recommendation,DiscoveryKind.Ranking,null),kinds)
        assertEquals(DiscoveryKind.Ranking,controller.sections.single().kind)
        assertEquals("站点榜单",homeFeedHeading(controller.sections.single().kind))
        assertEquals("最近更新",homeFeedHeading(DiscoveryKind.Updates))
        assertEquals("站点发现",homeFeedHeading(DiscoveryKind.Category))
    }

    @Test fun importedNativeFixtureShowsHomeAndMetadataOnlyNeverDoes()=runBlocking {
        val raw="""[{
            "bookSourceName":"本地合成图源","bookSourceUrl":"https://fixture.invalid",
            "ruleSearchUrl":"/search?q={{searchKey}}","ruleSearchList":"$.books",
            "ruleSearchName":"$.title","ruleSearchNoteUrl":"$.url",
            "ruleRecommendUrl":"/home","ruleRecommendList":"$.cards",
            "ruleRecommendName":"$.name","ruleRecommendNoteUrl":"$.link",
            "ruleRecommendCoverUrl":"$.image"
        }]"""
        val imported=parseSources(raw).single()
        assertTrue(imported.searchUsable)
        assertTrue(imported.discoveryUsable)
        assertTrue(imported.canEnable)
        assertFalse(imported.usable)
        val active=imported.copy(active=true)
        // Exercise the durable source-loading validation, the same entry path Library uses.
        val restored=validatedProviderRecords(com.google.gson.Gson().toJsonTree(listOf(active)).asJsonArray).single()
        assertTrue(restored.active)
        val response=com.google.gson.JsonParser.parseString("""{"cards":[{"name":"合成小辣椒漫画","link":"/comic/1","image":"/cover.png"}]}""")
        val controller=DiscoveryController(this,fetch={task->
            task.rule?.let{Network.discoveryBooks(task.provider,it,response,"https://fixture.invalid/home")} ?: emptyList()
        },debounceMs=0)
        controller.setHomeVisible(false)
        controller.sourcesChanged(listOf(restored))
        assertTrue(controller.sections.isEmpty())
        controller.setHomeVisible(true)
        await(controller)
        assertTrue(controller.sections.isEmpty())
        val native=restored.copy(rules=restored.rules+mapOf(
            "ruleChapterList" to "li","ruleChapterName" to "a@text","ruleContentUrl" to "a@href","ruleBookContent" to "img@src"))
        assertTrue(native.readUsable)
        controller.sourcesChanged(listOf(native));await(controller)
        assertEquals("合成小辣椒漫画",aggregateHomeBooks(controller.sections).single().book.title)
        assertTrue(controller.diagnostics[native.id]!!.any{it.result=="成功 · 1 部漫画"})
        val searchOnly=native.copy(rules=native.rules.filterKeys{!it.startsWith("ruleRecommend")})
        assertTrue(searchOnly.searchUsable)
        assertFalse(searchOnly.discoveryUsable)
        assertTrue(searchOnly.canEnable)
        controller.sourcesChanged(listOf(searchOnly));await(controller)
        assertTrue(controller.sections.isEmpty())
        assertTrue(controller.diagnostics[searchOnly.id]!!.any{it.result.contains("未提供")})
    }

    @Test fun fastPartialResultSurvivesNavigationAndExplicitRetryOverridesCooldown()=runBlocking {
        val slow=sourceSimple(1);val fast=sourceSimple(2)
        var disk="[]"
        val controller=DiscoveryController(this,fetch={task->
            if(task.provider.id==slow.id)delay(20_000)
            result(task)
        },debounceMs=0,readCache={disk},writeCache={disk=it})
        controller.sourcesChanged(listOf(slow,fast))
        withTimeout(5_000){while(controller.sections.isEmpty())delay(5)}
        assertEquals(fast.id,controller.sections.single().providerId)
        controller.setHomeVisible(false)
        assertEquals(fast.id,decodeRecommendationCache(disk).single().section.providerId)
        var attempts=0
        val retry=DiscoveryController(this,fetch={task->
            if(task.query!=null)emptyList() else {
                if(++attempts==1)throw IOException("HTTP 403")
                result(task)
            }
        },debounceMs=0)
        retry.sourcesChanged(listOf(fast));await(retry)
        assertTrue(retry.diagnostics[fast.id]!!.any{it.result=="网站拒绝访问"})
        retry.setHomeVisible(false)
        retry.retry(fast.id)
        await(retry)
        assertEquals(2,attempts)
        assertEquals(1,retry.sections.size)
    }

    @Test fun actualSearchFallbackIsLabeledAndCacheSurvivesWithoutFabrication()=runBlocking {
        val a=source(100)
        val metadata=a.copy(rules=a.rules.filterKeys{it!="ruleBookContent"})
        var disk="[]"
        val calls=mutableListOf<DiscoveryTask>()
        val c=DiscoveryController(this,fetch={task->calls+=task;result(task)},debounceMs=0,
            readCache={disk},writeCache={disk=it})
        c.sourcesChanged(listOf(metadata));await(c)
        assertTrue(calls.isEmpty())
        c.sourcesChanged(listOf(a));await(c)
        assertEquals("漫画",calls.single().query)
        val item=aggregateHomeBooks(c.sections).single()
        assertTrue(item.searchFallback)
        assertEquals("搜索发现",homeFeedHeading(item))
        assertTrue(decodeRecommendationCache(disk).single().section.searchFallback)
        c.sourcesChanged(listOf(a.copy(active=false)));await(c)
        assertTrue(c.sections.isEmpty())
    }

    @Test fun titleQualityAndSearchIdentityRemainConservative(){
        val a=source(1)
        val b=source(2)
        fun item(p:Provider,url:String,title:String,author:String)=Book(p.id+url,title,p.name,
            sid=p.id,url="https://fixture.invalid/$url",author=author)
        val original=item(a,"1","  <b>合成漫画</b> &amp; 续篇  ","创作者")
        val alternative=item(b,"2","合成漫画 & 续篇","创作者")
        val unrelated=item(b,"3","合成漫画 & 续篇","另一位")
        val junk=item(a,"4","下一页","")
        assertNull(normalizedComicBook(junk))
        val groups=searchCards49(listOf(original,original,alternative,unrelated,junk),listOf(a,b),emptyMap(),emptyList())
        assertEquals(2,groups.size)
        assertEquals(2,groups.first().confirmed.size)
        assertEquals("合成漫画 & 续篇",groups.first().representative.title)
        assertEquals("另一位",groups.last().representative.author)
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

