package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

/** Generic fictional public listing: no external sites or stored chapter content. */
class PublicWebPlugin42Test {
    @Test fun publicListingLinksAndChapterImagesAreDeclarative() {
        val provider=Provider(mapOf(
            "bookSourceName" to "本地公开列表样例",
            "bookSourceUrl" to "https://index.example.invalid/",
            "ruleSearchUrl" to "https://index.example.invalid/filter?free=1&page={{page}}",
            "ruleSearchQueryMode" to "publicIndex",
            "ruleSearchIndexPages" to "2",
            "ruleSearchList" to "@css:div.Card:has(a.link[href^=\"/topic/\"])",
            "ruleSearchName" to "@css:.title@text",
            "ruleSearchNoteUrl" to "@css:a.link@href##^/topic/([0-9]+)$##https://mobile.example.invalid/item/\$1/list@Header:{User-Agent:SampleMobile}",
            "ruleSearchCoverUrl" to "@css:a.link img[src^=\"https://\"]@src",
            "ruleChapterList" to "@css:#chapters a.chapter[href^=\"/read/\"]||@css:a.first[data-href^=\"/read/\"]",
            "ruleChapterName" to "title||text",
            "ruleContentUrl" to "href||data-href@Header:{User-Agent:SampleMobile}",
            "ruleBookContent" to "@css:.actual-page img.page[src^=\"https://\"]@src"
        ),active=true)
        assertTrue(provider.searchUnsupportedReason.orEmpty(),provider.searchUsable)
        assertTrue(provider.readUnsupportedReason.orEmpty(),provider.readUsable)
        val index=Rules.root("""<div class="Card"><a class="link" href="/topic/42"><span class="title">测试作品</span><img src="https://cdn.example.invalid/cover.jpg"></a></div>""")
        val entry=Network.searchBooks(provider,index,provider.host,"测试").single()
        assertEquals("https://mobile.example.invalid/item/42/list",entry.url)
        assertEquals("SampleMobile",entry.requestHeaders.orEmpty()["User-Agent"])
        assertTrue(Network.searchBooks(provider,index,provider.host,"其它").isEmpty())
        val chapters=Rules.root("""<div id="chapters"><a class="chapter" href="/read/1" title="第一话">点击</a><a class="chapter" href="/read/2">第二话</a></div>""")
        val nodes=Rules.values(chapters,provider["ruleChapterList"],true)
        assertEquals(2,nodes.size)
        assertEquals("第一话",Rules.value(nodes[0],provider["ruleChapterName"]))
        assertEquals("/read/2",Rules.value(nodes[1],provider.contentUrlRule))
        val reader=Rules.root("""<div class="actual-page"><img class="page" src="https://cdn.example.invalid/page.webp"></div><img src="https://cdn.example.invalid/cover.jpg">""")
        assertEquals(listOf("https://cdn.example.invalid/page.webp"),Rules.values(reader,provider["ruleBookContent"]))
        assertTrue(Rules.values(Rules.root("<div>需账号登录</div>"),provider["ruleBookContent"]).isEmpty())
    }
}
