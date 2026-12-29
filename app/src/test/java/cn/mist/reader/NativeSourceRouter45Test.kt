package cn.mist.reader

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

/** Synthetic offline regression: native dispatch and rejection of retired formats. */
class NativeSourceRouter45Test {
    private val rules=mapOf(
        "bookSourceName" to "本地合成测试站", "bookSourceUrl" to "https://fictional.invalid",
        "ruleSearchUrl" to "/search?q={{searchKey}}", "ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url",
        "ruleRecommendUrl" to "/recommended", "ruleChapterList" to "$.chapters",
        "ruleChapterName" to "$.name", "ruleContentUrl" to "$.url", "ruleBookContent" to "$.images"
    )
    private class FixtureBackend:NativeSourceBackend {
        var calls=0
        override fun search(p:Provider,query:String,page:Int):List<Book> {
            calls++
            return listOf(Book("fixture/book","合成漫画",p.name,sid=p.id,url=p.host+"/comic"))
        }
        override fun discover(p:Provider,feed:DiscoveryFeedRule):List<Book> { calls++;return emptyList() }
        override fun catalog(p:Provider,b:Book):Pair<Book,List<Chapter>> { calls++;return b to listOf(Chapter("合成章节","/read")) }
        override fun pages(p:Provider,b:Book,c:Chapter):SourcePageResult { calls++;return SourcePageResult.Pages(listOf("fixture-page")) }
    }
    @Test fun legacyNativeSourceStillDispatches() {
        val p=Provider(rules,active=true)
        val b=FixtureBackend()
        val router=SourceDispatcher(b)
        val book=router.search(p,"合成",1).single()
        val catalog=router.catalog(p,book)
        assertEquals(listOf("fixture-page"),router.pages(p,catalog.first,catalog.second.single()))
        assertEquals(3,b.calls)
    }
    @Test fun retiredManifestImportIsRejected() {
        val raw=mapOf("format" to "mistplugin","rules" to rules)
        val report=importSourceBatch(com.google.gson.Gson().toJson(raw))
        assertTrue(report.accepted.isEmpty())
        assertEquals(1,report.rejected.size)
    }
    @Test fun malformedOrLegacyMetadataNeverReachesAnyBackend() {
        val p=Provider(rules+("mistPluginId" to "old-fixture"),active=true)
        val malformed=p.copy(rules=p.rules+("mistPluginApiVersion" to "99"))
        val sparse=Provider(rules+("mistPluginUnrecognized" to "x"),active=true)
        val backend=FixtureBackend()
        val router=SourceDispatcher(backend)
        for(old in listOf(p,malformed,sparse,Provider(rules+("format" to "mistplugin"),active=true))) {
            assertFalse(old.canEnable)
            assertTrue(discoveryFeeds(old).isEmpty())
            assertTrue(SourceRouter.capabilities(old).isEmpty())
            val book=Book("fixture/book","旧记录",old.name,sid=old.id,url=old.host+"/comic")
            for(allowDisabled in listOf(false,true)) {
                assertTrue(runCatching { router.search(old,"合成",1,allowDisabled) }.isFailure)
                assertTrue(runCatching { router.catalog(old,book,allowDisabled) }.isFailure)
                assertTrue(runCatching { router.pages(old,book,Chapter("合成章节","/read"),allowDisabled) }.isFailure)
            }
        }
        assertEquals(0,backend.calls)
    }
}
