package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class DeclarativeRuleTest {
    private fun provider(vararg fields: Pair<String,String>):Provider {
        val defaults=Provider.keys.associateWith {"a"}.toMutableMap()
        defaults["bookSourceName"]="公开测试"
        defaults["bookSourceUrl"]="https://test.invalid"
        defaults["ruleSearchUrl"]="/search?q={{searchKey}}&p={{searchPage}}"
        defaults.putAll(fields)
        return Provider(defaults)
    }

    @Test fun tokensAndArithmetic() {
        assertTrue(provider().usable)
        assertEquals("https://test.invalid/search?q=%E4%BA%91&p=2",provider().query("云",2))
        val p=provider("ruleSearchUrl" to "/s?q={{key}}&offset={{24*(searchPage-1)}}")
        assertTrue(p.unsupportedReason,p.usable)
        assertEquals("https://test.invalid/s?q=%E4%BA%91&offset=48",p.query("云",3))
        assertEquals("",provider("ruleSearchUrl" to "/s?q={{function()}}").query("a",1))
        assertEquals("https://test.invalid/search?q=searchPage&p=2",provider().query("searchPage",2))
    }

    @Test fun cssXPathFallbackUnionRegexAndInterpolation() {
        val n=Rules.root("<div id='books'><div class='item'><a href='/x'>A</a><p>【B】suffix</p></div><div class='item'><a href='/y'>C</a></div></div>")
        val items=Rules.values(n,"@css:#books .item",true)
        assertEquals(2,items.size)
        assertEquals("A",Rules.value(items[0],"@XPath://a/text()"))
        assertEquals("/x",Rules.value(items[0],"//a[@href]/@href"))
        assertEquals("A",Rules.value(items[0],"class.missing@text|tag.a@text"))
        assertEquals(listOf("A","【B】suffix"),Rules.values(items[0],"tag.a@text&&tag.p@text"))
        assertEquals("【B】",Rules.value(items[0],"tag.p@text#(^.*?【.*?】).*$#$1"))
        assertEquals("A",Rules.value(Rules.values(n,"-@css:#books .item",true).last(),"a@text"))
        val j=Rules.root("""{"data":{"comic":{"id":"ab 1"}},"books":[{"title":"first"},{"title":"last"}]}""")
        assertEquals("last",Rules.value(j,"$['books'][-1].title"))
        assertEquals("ab 1",Rules.value(j,"$.data..id"))
        assertEquals("https://test.invalid/read/ab%201",Rules.value(j,"https://test.invalid/read/{\$.data.comic.id}"))
    }

    @Test fun safeVariablesAndHeaders() {
        val j=Rules.root("""{"id":"x y","name":"漫画"}""")
        val r="$.name@put:{comic_id:{{result.id}}}"
        val vars=Rules.variables(j,listOf(r))
        assertEquals("x y",vars["comic_id"])
        assertEquals("漫画",Rules.value(j,r,vars))
        assertEquals("https://test.invalid/read/x%20y",Rules.value(j,"https://test.invalid/read/@get:{comic_id}",vars))
        val p=provider("ruleSearchUrl" to "/s?q=searchKey@Header:{Referer:host,\"Accept-Language\":\"zh-CN\",version:3.1}")
        assertTrue(p.unsupportedReason,p.usable)
        assertEquals("https://test.invalid/s?q=%E7%9B%B8",p.query("相",1))
    }

    @Test fun unsafeRulesAreDiagnosedAndNeverExecuted() {
        assertNotNull(provider("ruleBookContent" to ":_R003_ABC").unsupportedReason)
        assertNotNull(provider("ruleChapterList" to "@js:alert(1)").unsupportedReason)
        assertNotNull(provider("ruleBookContentDecoder" to "special()").unsupportedReason)
        val noCredentials=provider("ruleSearchUrl" to "/s?q=searchKey@Header:{Cookie:private}")
        assertTrue(noCredentials.usable)
        assertTrue(noCredentials.compatibilityWarnings.any { it.contains("凭据请求头") })
        var checked=false
        try {
            Network.trackCalls({ call ->
                assertNull(call.request().header("Cookie"))
                checked=true
                call.cancel()
            }) { Network.search(noCredentials,"x",1) }
            fail("cancelled request unexpectedly completed")
        } catch (_:java.io.IOException) { assertTrue(checked) }
        assertNotNull(provider("ruleSearchUrl" to "/s?q=searchKey&access_token=private").unsupportedReason)
        assertNotNull(provider("ruleSearchUrl" to "/s@action=search").unsupportedReason)
        assertNotNull(provider("ruleSearchUrl" to "https://user:pass@test.invalid/s?q=searchKey").unsupportedReason)
        assertNotNull(provider("ruleSearchUrl" to "http://127.0.0.1/s?q=searchKey").unsupportedReason)
        assertEquals("",absolute("","http://169.254.169.254/latest/meta-data"))
        assertEquals("",absolute("","http://100.64.0.1/a"))
        assertEquals("",absolute("","http://192.168.1.1"))
        assertEquals("",absolute("","http://[::1]"))
        assertEquals("",absolute("","https://test.local/a"))
        assertEquals("",Rules.value(Rules.root("<a href='x'>x</a>"),"@js:doSomething()"))
        assertEquals("",Rules.value(Rules.root("<b>a</b>"),"b@text#(a+)+#x"))
    }

    @Test fun callCancellationRegistration() {
        var called=false
        try {
            Network.trackCalls({called=true;it.cancel()}) { Network.bytes("https://test.invalid/") }
            fail("cancelled request unexpectedly completed")
        } catch (_:java.io.IOException) {
            assertTrue(called)
        }
    }
}
