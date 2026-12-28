package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class PublicIndexDiagnosticsTest {
    private val provider=Provider(mapOf(
        "bookSourceName" to "公开目录测试",
        "bookSourceUrl" to "https://fixture.invalid",
        "ruleSearchUrl" to "/catalog",
        "ruleSearchQueryMode" to "publicIndex",
        "ruleSearchList" to "@css:article",
        "ruleSearchName" to "@css:h3@text",
        "ruleSearchNoteUrl" to "@css:a@href",
        "ruleSearchAuthor" to "@css:.author@text",
        "ruleFindUrl" to "/catalog",
        "httpUserAgent" to "Mist fixture desktop",
    ),true)
    private val fixture=Rules.root("""<article><h3>云上的旅人</h3><a href="/book/1">作品</a><span class="author">小舟</span></article>
        <article><h3>月兔</h3><a href="/book/2">作品</a><span class="author">云朵</span></article>
        <article><h3>无效作品</h3><a href="http://127.0.0.1/private">作品</a></article>""")

    @Test fun fixedPublicIndexOnlyReturnsActualTitleOrAuthorMatches() {
        assertTrue(provider.searchUsable)
        assertEquals(listOf("月兔"),Network.searchBooks(provider,fixture,provider.host," 月兔 ").map{it.title})
        assertEquals(listOf("云上的旅人"),Network.searchBooks(provider,fixture,provider.host,"小舟").map{it.title})
        assertTrue(Network.searchBooks(provider,fixture,provider.host,"不存在").isEmpty())
        var called=false
        assertTrue(Network.trackCalls({called=true;it.cancel()}){SourceRouter.search(provider,"月兔",2)}.isEmpty())
        assertFalse(called)
        // The index mode cannot silently become a per-query or POST endpoint.
        assertFalse(provider.copy(rules=provider.rules+("ruleSearchUrl" to "/search?q={{searchKey}}")).searchUsable)
        assertFalse(provider.copy(rules=provider.rules+("ruleSearchMethod" to "POST")).searchUsable)
    }

    @Test fun explicitUserAgentIsUsedByActualSourceRouterRequest() {
        var called=false
        try {
            Network.trackCalls({call->
                called=true
                assertEquals("Mist fixture desktop",call.request().header("User-Agent"))
                assertEquals("https://fixture.invalid/catalog",call.request().url.toString())
                call.cancel()
            }){SourceRouter.search(provider,"月兔",1)}
            fail("cancelled call unexpectedly succeeded")
        } catch(_:IOException){assertTrue(called)}
    }

    @Test fun diagnosticEventsAreBoundedFactsAndNeverEchoBodyOrAddress() {
        val events=mutableListOf<String>()
        SourceNetworkTrace.track(events::add){
            SourceNetworkTrace.http(200,"text/html; secret=do-not-echo",true)
            SourceNetworkTrace.body(122,false)
            Network.searchBooks(provider,fixture,provider.host,"月兔")
            SourceNetworkTrace.failure(UnknownHostException("https://secret.invalid/path?token=private"))
        }
        assertEquals(4,events.size)
        assertTrue(events[0].contains("HTTP 200 · HTML"))
        assertTrue(events[2].contains("选择器匹配 3 项 · 有效 2 项 · 返回 1 项"))
        assertFalse(events.joinToString().contains("secret"))
        assertFalse(events.joinToString().contains("月兔"))
        assertFalse(events.joinToString().contains("private"))
        SourceNetworkTrace.http(404,null,false)
        assertEquals(4,events.size) // no diagnostics outside explicit debug context
    }
    @Test fun exactUneditedDemoMigrationKeepsIdentityAndDisabledChoice() {
        val demo=Provider(mapOf(
            "bookSourceName" to "本地虚构旧插件", "bookSourceUrl" to "https://fixture.invalid/",
            "ruleFindUrl" to "发现::/catalog", "ruleFindList" to "@css:article",
            "ruleFindName" to "@css:h3@text","ruleFindNoteUrl" to "@css:a@href",
            "ruleChapterList" to "@css:a.first","ruleContentUrl" to "href","ruleBookContent" to "@css:img@src",
            "mistPluginApiVersion" to "1","mistPluginId" to "cn.fixture.demo","mistPluginVersion" to "0.1.0",
            "mistPluginCapabilities" to "discover,catalog,pages",
        ),false)
        val fingerprint=stableRulesFingerprint(demo.rules)
        val updated=MistPluginManifest.upgradeExactPublicIndexDemo(demo,fingerprint)
        assertEquals(demo.id,updated.id)
        assertFalse(updated.active)
        assertEquals("0.2.0",MistPluginManifest.ofProvider(updated)?.version)
        assertEquals("publicIndex",updated["ruleSearchQueryMode"])
        assertEquals("https://fixture.invalid/catalog",updated["ruleSearchUrl"])
        assertTrue(updated.searchUsable && updated.readUsable)
        assertEquals(demo["ruleBookContent"],updated["ruleBookContent"])
        assertEquals(demo,MistPluginManifest.upgradeKnownPublicIndexDemo(demo))
        val edited=demo.copy(rules=demo.rules+("ruleFindName" to "@css:h4@text"))
        assertEquals(edited,MistPluginManifest.upgradeExactPublicIndexDemo(edited,fingerprint))
        assertEquals(updated,MistPluginManifest.upgradeExactPublicIndexDemo(updated,fingerprint))
    }
}
