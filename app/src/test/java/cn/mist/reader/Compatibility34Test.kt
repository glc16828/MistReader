package cn.mist.reader

import com.google.gson.Gson
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class Compatibility34Test {
    private fun source(vararg overrides:Pair<String,String>):Provider = Provider(mapOf(
        "bookSourceName" to "公开格式测试", "bookSourceUrl" to "https://test.invalid",
        "ruleSearchUrl" to "/search?q=searchKey&p=searchPage", "ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url", "ruleChapterList" to "li",
        "ruleChapterName" to "a@text", "ruleContentUrl" to "a@href", "ruleBookContent" to "img@src"
    )+overrides.toMap(),true)

    @Test fun distinguishesSearchGrammarFromProprietaryReaderRules() {
        val encoded=source("ruleChapterList" to ":_R002_fixture", "ruleBookContent" to ":_H006_fixture")
        assertTrue(encoded.searchUsable)
        assertNull(encoded.searchUnsupportedReason)
        assertNotNull(encoded.readUnsupportedReason)
        assertFalse(encoded.usable)
        // V2 supports the old form notation only for explicit, public same-origin search endpoints.
        val form=source("ruleSearchUrl" to "/search@keyword=searchKey")
        assertTrue(form.searchUsable)
        assertEquals("POST",searchRequest(form,"fixture",1).method)
        val badSearch=source("ruleSearchUrl" to "/login@keyword=searchKey")
        assertFalse(badSearch.searchUsable)
        assertNull(badSearch.readUnsupportedReason)
        assertFalse(badSearch.usable)
        val decoder=source("ruleBookContentDecoder" to "@js:eval(result)")
        assertFalse(decoder.usable)
        // Native search rules can be checked independently without claiming the reader works.
        var seen=false
        try {
            Network.trackCalls({ call->seen=true;call.cancel() }) { Network.search(encoded,"x",1) }
            fail("cancelled fixture request unexpectedly completed")
        }catch(_:IOException){assertTrue(seen)}
    }

    @Test fun legacyCharsetMetadataIsNotSentAsUrlAndEncodesQueryCorrectly() {
        val gbk=source("ruleSearchUrl" to "/s?q=searchKey|char=gbk")
        assertTrue(gbk.unsupportedReason,gbk.usable)
        assertEquals("https://test.invalid/s?q=%D4%C6",gbk.query("云",1))
        assertEquals("https://test.invalid/s?q=%D4%C6",source("ruleSearchUrl" to "/s?q=searchKey|charset=GB2312").query("云",1))
        assertEquals("https://test.invalid/s?q=%E4%BA%91",source("ruleSearchUrl" to "/s?q=searchKey|char=utf-8").query("云",1))
        assertFalse(source("ruleSearchUrl" to "/s?q=searchKey|char=unknown").usable)
    }

    @Test fun fixedCurrentPageAliasesNeverExecuteJavaScript() {
        val html=Rules.root("<body><a href='/chapter'>A</a></body>")
        val page="https://test.invalid/comic"
        assertEquals(page,Rules.value(html,"@js:baseUrl",pageUrl=page))
        assertEquals("/chapter",Rules.value(html,"a@href@js:result ? result : baseUrl",pageUrl=page))
        assertEquals(page,Rules.value(html,".missing@href@js:result ? result : baseUrl",pageUrl=page))
        assertEquals("",Rules.value(html,"@js:baseUrl + evil()",pageUrl=page))
        assertEquals("",Rules.value(html,"@js:baseUrl",pageUrl="http://127.0.0.1/"))
        val samePage=source("ruleContentUrl" to "-")
        assertTrue(samePage.unsupportedReason,samePage.usable)
        assertEquals("@pageUrl",samePage.contentUrlRule)
        assertFalse(source("ruleContentUrl" to "").usable)
        assertFalse(source("ruleChapterList" to "@js:baseUrl").usable)
        val declared=source("ruleBookContent" to "img@src<js>result+'@header:{User-Agent:mobile}'</js>")
        assertTrue(declared.unsupportedReason,declared.usable)
        assertEquals("/p.jpg",Rules.value(Rules.root("<img src='/p.jpg'>"),declared["ruleBookContent"]))
        val request=Network.imageRequest(Network.picture(declared,page,"/p.jpg",declared["ruleBookContent"]))
        assertEquals("mobile",request.header("User-Agent"))
    }

    @Test fun retainsOnlyLeadingDeclarativeFallbackBeforeSpecialCode() {
        val p=source("ruleSearchName" to "class.title@text||@js:evil()")
        assertTrue(p.unsupportedReason,p.usable)
        assertTrue(p.compatibilityWarnings.any { "未执行" in it })
        assertEquals("标题",Rules.value(Rules.root("<span class='title'>标题</span>"),p["ruleSearchName"]))
        assertEquals("",Rules.value(Rules.root("<span>其他</span>"),p["ruleSearchName"]))
        assertFalse(source("ruleSearchName" to "@js:evil()||class.title@text").usable)
        assertFalse(source("ruleBookContent" to "img@src&&@js:evil()").usable)
    }

    @Test fun boundedJsonFiltersAndLiteralCssAttributeMatching() {
        val json=Rules.root("""{"books":[{"title":"A","style":30},{"title":"B","style":73},{"other":"x"}]}""")
        assertEquals(listOf("A"),Rules.values(json,"$.books[?(@.style=~/30/)].title"))
        assertEquals(listOf("A","B"),Rules.values(json,"$.books[?(@.title)].title"))
        assertEquals(listOf("B"),Rules.values(json,"$.books[?(@.style==73)].title"))
        assertTrue(source("ruleSearchList" to "$.books[?(@.title)]").usable)
        assertFalse(source("ruleSearchList" to "$.books[?(@.title.trim())]").usable)
        assertFalse(source("ruleSearchList" to "$.books[?(@.title=~/(a+)+/)]").usable)
        val html=Rules.root("<img class='page' src='a.jpg'><img class='page' src='b.png'>")
        assertEquals(listOf("a.jpg"),Rules.values(html,"@css:.page[src~=jpg]@src"))
        assertTrue(source("ruleBookContent" to "@css:.page[src~=jpg]@src").usable)
        assertFalse(source("ruleBookContent" to "@css:.page[src~=(a+)+]@src").usable)
    }

    @Test fun explicitAliasesAndPublicBrowserTarget() {
        val canonical=source().rules.toMutableMap()
        val aliases=mapOf("bookSourceName" to "sourceName","bookSourceUrl" to "sourceUrl",
            "ruleSearchUrl" to "searchUrl","ruleSearchList" to "ruleSearchBookList",
            "ruleSearchName" to "ruleSearchBookName","ruleSearchNoteUrl" to "ruleSearchBookUrl",
            "ruleChapterList" to "ruleCatalogList","ruleContentUrl" to "ruleChapterLink","ruleBookContent" to "ruleImageList")
        for((key,alias) in aliases)canonical[alias]=canonical.remove(key)!!
        val imported=parseSources(Gson().toJson(listOf(canonical))).single()
        assertTrue(imported.unsupportedReason,imported.usable)
        assertEquals("https://test.invalid/",publicSourceWebsite(imported))
        for(raw in listOf("https://user:pass@test.invalid/","http://127.0.0.1/","http://localhost/",
            "http://[::1]/","http://192.168.1.2/","https://test.invalid/?%74oken=private","javascript:alert(1)"))
            assertNull(publicSourceWebsite(source("bookSourceUrl" to raw)))
    }
}
