package cn.mist.reader

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

/** Synthetic offline regression: old plugin IDs survive; execution is permanently retired. */
class SourcePluginTest {
    private val rules=mapOf(
        "bookSourceName" to "本地合成测试站", "bookSourceUrl" to "https://fictional.invalid",
        "ruleSearchUrl" to "/search?q={{searchKey}}", "ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url",
        "ruleRecommendUrl" to "/recommended", "ruleChapterList" to "$.chapters",
        "ruleChapterName" to "$.name", "ruleContentUrl" to "$.url", "ruleBookContent" to "$.images"
    )
    private fun manifest():Provider {
        val json=JsonParser.parseString("""{"format":"mistplugin","apiVersion":1,"id":"cn.mist.fixture","version":"1.2.0","capabilities":["search","discover","catalog","pages","account"],"rules":${com.google.gson.Gson().toJson(rules)}}""").asJsonObject
        return requireNotNull(MistPluginManifest.parse(json))
    }
    private class FixtureBackend:NativeSourceBackend {
        var calls=0
        override fun search(p:Provider,query:String,page:Int):List<Book> {
            calls++
            return listOf(Book("fixture/book","合成漫画",p.name,sid=p.id,url=p.host+"/comic"))
        }
        override fun discover(p:Provider,feed:DiscoveryFeedRule):List<Book> { calls++;return emptyList() }
        override fun catalog(p:Provider,b:Book):Pair<Book,List<Chapter>> { calls++;return b to listOf(Chapter("合成章节","/read")) }
        override fun pages(p:Provider,b:Book,c:Chapter):SourcePageResult { calls++;return SourcePageResult.Pages(listOf("fixture-page")) }
        override fun accountStatus(p:Provider):SourceAccountStatus { calls++;return SourceAccountStatus.SignedIn }
    }
    @Test fun legacyNativeSourceStillDispatches() {
        val p=Provider(rules,active=true)
        val b=FixtureBackend()
        val router=SourceDispatcher(b)
        assertNull(MistPluginManifest.ofProvider(p))
        val book=router.search(p,"合成",1).single()
        val catalog=router.catalog(p,book)
        assertEquals(listOf("fixture-page"),router.pages(p,catalog.first,catalog.second.single()))
        assertEquals(3,b.calls)
        assertEquals(SourceAccountStatus.Unsupported,router.accountStatus(p))
    }
    @Test fun oldMetadataKeepsIdentityAndIsDisabled() {
        val p=manifest()
        assertEquals("cn.mist.fixture",MistPluginManifest.ofProvider(p)?.id)
        assertFalse(p.active)
        val updated=p.copy(active=true,rules=p.rules+mapOf("ruleSearchUrl" to "/new-search?q={{key}}","mistPluginVersion" to "2.0.0"))
        assertEquals(p.id,updated.id)
        assertFalse(updated.canEnable)
        assertFalse(updated.searchUsable)
        assertFalse(updated.catalogUsable)
        assertFalse(updated.readUsable)
        assertFalse(updated.discoveryUsable)
        assertTrue(updated.enableUnsupportedReason.orEmpty().contains("已停用"))
        assertTrue(SourceRouter.capabilities(updated).isEmpty())
        assertFalse(MistPluginManifest.upgradeKnownPublicIndexDemo(updated).active)
        assertEquals(updated.id,MistPluginManifest.upgradeKnownPublicIndexDemo(updated).id)
    }
    @Test fun malformedOrLegacyMetadataNeverReachesAnyBackend() {
        val p=manifest().copy(active=true)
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
            assertEquals(SourceAccountStatus.Unsupported,router.accountStatus(old))
        }
        assertEquals(0,backend.calls)
    }
}
