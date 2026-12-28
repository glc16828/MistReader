package cn.mist.reader

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real Android regex implementation, not just the desktop JVM. */
@RunWith(AndroidJUnit4::class)
class DiscoveryImportDeviceTest {
    private fun manifest(feed:String, hasSearch:Boolean=false):String {
        val fields=mutableMapOf(
            "bookSourceName" to "公开首话试验",
            "bookSourceUrl" to "https://fixture.invalid/",
            "ruleFindUrl" to feed,
            "ruleFindList" to "@css:div.work",
            "ruleFindName" to "@css:h3.title@text",
            "ruleFindNoteUrl" to "https://fixture.invalid/topic/116/",
            "ruleFindCoverUrl" to "@css:img.cover[src]@src",
            "ruleChapterList" to "@css:a.firstBtn[data-href=\"/comic/627\"]",
            "ruleChapterName" to "text",
            "ruleContentUrl" to "data-href",
            "ruleBookContent" to "@css:.img-box img.img[src]@src",
        )
        if(hasSearch) fields.putAll(mapOf("ruleSearchUrl" to "/search?q={{key}}",
            "ruleSearchList" to "$.books","ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url"))
        return Gson().toJson(mapOf("format" to "mistplugin","apiVersion" to 1,
            "id" to "fixture.discovery.device","version" to "0.1.0",
            "capabilities" to (listOf("discover","catalog","pages") + if(hasSearch) listOf("search") else emptyList()),
            "rules" to fields))
    }
    @Test fun discoverOnlyPluginImportsAndProducesHomeBookOnAndroid() {
        val report=importSourceBatch(manifest("发现::/topic/116/"))
        assertEquals(report.rejected.toString(),1,report.accepted.size)
        assertTrue(report.rejected.isEmpty())
        val p=report.accepted.single().copy(active=true)
        assertFalse(p.searchUsable)
        assertTrue(p.discoveryUsable)
        assertTrue(p.readUsable)
        assertEquals(setOf(SourceCapability.DISCOVER,SourceCapability.CATALOG,SourceCapability.PAGES),SourceRouter.capabilities(p))
        val feed=discoveryFeeds(p).single()
        val html="""<div class="work"><h3 class="title">测试漫画</h3><img class="cover" src="/cover.jpg"></div>"""
        val books=Network.discoveryBooks(p,feed,Rules.root(html),feed.address)
        assertEquals(1,books.size)
        assertEquals("测试漫画",books.single().title)
        assertTrue(books.single().cover.isNotBlank())
        val section=DiscoveryTask(p,feed).section().copy(books=books,updatedAt=1L)
        assertEquals("测试漫画",aggregateHomeBooks(listOf(section)).single().book.title)
    }
    @Test fun fixedBrowsePaginationWorksButSearchPlaceholdersAreRejected() {
        val ok=importSourceBatch(manifest("推荐::/featured?p={{page}}"))
        assertEquals(1,ok.accepted.size)
        assertEquals("https://fixture.invalid/featured?p=1",discoveryFeeds(ok.accepted.single().copy(active=true)).single().address)
        for(rule in listOf("推荐::/search?q={{key}}","推荐::/search?q={{searchKey}}","推荐::/search?q=searchKey")) {
            val bad=importSourceBatch(manifest(rule))
            assertTrue(bad.accepted.isEmpty())
            assertEquals("公开首话试验",bad.rejected.single().name)
            assertTrue(bad.rejected.single().reason.contains("推荐"))
        }
    }
    @Test fun ordinarySearchSourcesCanAlsoDiscoverOnAndroid() {
        val report=importSourceBatch(manifest("推荐::/featured",true))
        val p=report.accepted.single().copy(active=true)
        assertTrue(p.searchUsable)
        assertTrue(p.discoveryUsable)
        assertEquals(1,discoveryFeeds(p).size)
    }
}
