package cn.mist.reader

import com.google.gson.Gson
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DiscoveryRuleTest {
    private fun provider(vararg pairs:Pair<String,String>):Provider = Provider(mapOf(
        "bookSourceName" to "发现测试", "bookSourceUrl" to "https://test.invalid",
        "ruleSearchUrl" to "/search?q={{searchKey}}&p={{searchPage}}",
        "ruleSearchList" to "$.books", "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url",
        "ruleSearchCoverUrl" to "$.cover", "ruleSearchAuthor" to "$.author",
        "ruleChapterList" to "li", "ruleChapterName" to "a@text", "ruleContentUrl" to "a@href",
        "ruleBookContent" to "img@src",
    )+pairs.toMap(),true)

    @Test fun namedSectionsKeepSourceNamesAndRejectUnsafeEntries() {
        val p=provider("ruleFindUrl" to "热门推荐::/home?x=1&y=2\n本周排行::/rank?p={{page}}\n恋爱::/genre/romance\n人气榜::/ranking\n恶意::http://127.0.0.1/a\n脚本::@js:alert(1)\n搜索模板::/s?q={{searchKey}}\n含凭据::/private?%74oken=abc")
        val rules=discoveryFeeds(p)
        assertEquals(listOf("热门推荐","本周排行","恋爱","人气榜"),rules.map{it.title})
        assertEquals(listOf(DiscoveryKind.Recommendation,DiscoveryKind.Ranking,DiscoveryKind.Category,DiscoveryKind.Ranking),rules.map{it.kind})
        assertEquals("https://test.invalid/home?x=1&y=2",rules[0].address)
        assertEquals("https://test.invalid/rank?p=1",rules[1].address)
        assertEquals(4,rules.map { it.id }.distinct().size)
        assertTrue(discoveryFeeds(p.copy(active=false)).isEmpty())
        assertTrue(discoveryFeeds(provider()).isEmpty())
        assertTrue(discoveryFeeds(provider("ruleFindUrl" to "/feed", "ruleFindList" to "@js:evil()")).isEmpty())
        assertEquals(DiscoveryKind.Other,discoveryFeeds(provider("ruleFindUrl" to "/feed")).single().kind)
    }

    @Test fun structuredEntriesSurviveSourceImportAndRetainExplicitType() {
        val p=provider()
        val fields=p.rules.toMutableMap<String,Any>()
        fields["exploreUrl"]=listOf(mapOf("title" to "热门","url" to "/popular"),
            mapOf("title" to "经典之选","url" to "/classic","kind" to "ranking"))
        val imported=parseSources(Gson().toJson(listOf(fields))).single().copy(active=true)
        val feeds=discoveryFeeds(imported)
        assertEquals(listOf("热门","经典之选"),feeds.map{it.title})
        assertEquals(DiscoveryKind.Category,feeds.first().kind) // no fabricated ranking for mere popularity
        assertEquals(DiscoveryKind.Ranking,feeds.last().kind)
    }

    @Test fun parseSampleDiscoveryResponsePreservesActualOrderAndSafeMetadata() {
        val provider=provider("ruleFindUrl" to "榜单::/rank", "ruleFindList" to "$.items", "ruleFindName" to "$.name",
            "ruleFindNoteUrl" to "$.href@Header:{Referer:thisPage}", "ruleFindCoverUrl" to "$.thumb@Header:{Referer:host}",
            "httpUserAgent" to "Mist test")
        val rule=discoveryFeeds(provider).single()
        val node=Rules.root("""{"items":[{"name":"第二部","href":"/b","thumb":"/b.jpg"},{"name":"第一部","href":"/a","thumb":"/a.jpg"},{"name":"重复","href":"/a"},{"name":"本机","href":"http://127.0.0.1/"}]}""")
        val books=Network.discoveryBooks(provider,rule,node,"https://test.invalid/rank")
        assertEquals(listOf("第二部","第一部"),books.map { it.title })
        assertEquals(listOf("https://test.invalid/b","https://test.invalid/a"),books.map { it.url })
        assertTrue(books.all{it.sid==provider.id && it.source==provider.name})
        assertEquals("https://test.invalid/rank",books.first().requestHeaders?.get("Referer"))
        val image=Network.imageRequest(books.first().cover)
        assertEquals("Mist test",image.header("User-Agent"))
        assertEquals("https://test.invalid",image.header("Referer"))
    }

    @Test fun discoveryNetworkCallTracksCancellationAndNeverUsesSearchUrl() {
        val p=provider("ruleRecommendUrl" to "/featured?lang=cn@Header:{Referer:host}")
        val rule=discoveryFeeds(p).single()
        var seen=false
        try {
            Network.trackCalls({ call->
                assertEquals("https://test.invalid/featured?lang=cn",call.request().url.toString())
                assertEquals("https://test.invalid",call.request().header("Referer"))
                seen=true;call.cancel()
            }) { Network.discover(p,rule) }
            fail("cancelled discovery call unexpectedly completed")
        }catch(_:IOException){assertTrue(seen)}
        assertEquals(DiscoveryKind.Recommendation,rule.kind)
    }

    @Test fun exactSourceRuleFingerprintIsOrderIndependentAndChangesOnEdit() {
        val first=linkedMapOf("a" to "b|c", "d" to "e")
        assertEquals(stableRulesFingerprint(first),stableRulesFingerprint(linkedMapOf("d" to "e","a" to "b|c")))
        assertNotEquals(stableRulesFingerprint(first),stableRulesFingerprint(first+ ("a" to "b|c2")))
        assertEquals(64,stableRulesFingerprint(first).length)
    }

    @Test fun plannerBalancesKindsAndBoundsLargeProviderPacks() = runBlocking {
        val enabled=(0..100).map { i -> provider("bookSourceName" to "测试$i",
            "ruleFindUrl" to "推荐::/rec\n分类::/category\n周排行::/rank\n最新::/latest") }
        val plan=buildDiscoveryPlan(enabled)
        assertEquals(101,plan.capableSources)
        assertEquals(404,plan.totalSections)
        assertEquals(72,plan.tasks.size)
        assertEquals(72,plan.tasks.map { it.id }.distinct().size)
        val first=plan.tasks.take(12).map{it.section().kind}
        assertEquals(DiscoveryKind.Recommendation,first.first())
        assertTrue(first.containsAll(listOf(DiscoveryKind.Recommendation,DiscoveryKind.Category,
            DiscoveryKind.Ranking,DiscoveryKind.Updates)))
        assertFalse(plan.tasks.any { it.section().searchFallback })
        val searchOnly=(0..100).map { i->provider("bookSourceName" to "仅搜索$i") }
        assertEquals(3,buildDiscoveryPlan(searchOnly).tasks.size)
        assertTrue(buildDiscoveryPlan(searchOnly).tasks.all { it.section().searchFallback && it.section().kind==DiscoveryKind.Other })
        assertTrue(buildDiscoveryPlan(searchOnly.map { it.copy(active=false) }).tasks.isEmpty())
        assertTrue(buildDiscoveryPlan(emptyList()).tasks.isEmpty())
    }

}
