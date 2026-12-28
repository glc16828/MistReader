package cn.mist.reader

import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class Engine40Test {
    private fun provider(vararg fields:Pair<String,String>)=Provider(mapOf(
        "bookSourceName" to "Public fixture", "bookSourceUrl" to "https://test.invalid/",
        "ruleSearchUrl" to "/api/search","ruleSearchList" to "$.results",
        "ruleSearchName" to "$.name","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters","ruleContentUrl" to "$.url","ruleBookContent" to "$.images"
    )+fields)
    private fun body(r:okhttp3.Request)=Buffer().also{r.body!!.writeTo(it)}.readUtf8()

    @Test fun searchPostFormAndJsonAreBoundedAndInert() {
        val form=provider("ruleSearchMethod" to "POST","ruleSearchBody" to "keyword={{key}}&page={{page-1}}")
        assertTrue(form.searchUnsupportedReason,form.searchUsable)
        val request=searchRequest(form,"云&x=evil",3)
        assertEquals("POST",request.method)
        assertEquals("keyword=%E4%BA%91%26x%3Devil&page=2",body(request))
        val json=provider("ruleSearchMethod" to "POST","ruleSearchContentType" to "application/json",
            "ruleSearchBody" to """{"keyword":"{{key}}","page":"{{page}}","size":20}""")
        val result=Rules.root(body(searchRequest(json,"x\"&",2)))
        assertEquals("x\"&",Rules.value(result,"$.keyword"))
        assertEquals("2",Rules.value(result,"$.page"))
        var checked=false
        try {
            Network.trackCalls({call->
                checked=true
                assertEquals("POST",call.request().method)
                assertEquals("keyword=%E4%BA%91&page=2",body(call.request()))
                assertNull(call.request().header("Cookie"))
                call.cancel()
            }){Network.search(form,"云",3)}
            fail("Cancellation expected")
        } catch(_:java.io.IOException){assertTrue(checked)}
    }

    @Test fun unsupportedMethodsBodiesAndTargetsAreRejected() {
        for(fields in listOf(
            arrayOf("ruleSearchMethod" to "PUT"),
            arrayOf("ruleSearchMethod" to "POST","ruleSearchUrl" to "/api/login","ruleSearchBody" to "q={{key}}"),
            arrayOf("ruleSearchMethod" to "POST","ruleSearchUrl" to "https://other.invalid/search","ruleSearchBody" to "q={{key}}"),
            arrayOf("ruleSearchMethod" to "POST","ruleSearchBody" to "password=abc"),
            arrayOf("ruleSearchMethod" to "POST","ruleSearchBody" to "q={{function()}}"),
            arrayOf("ruleSearchMethod" to "POST","ruleSearchBody" to "q=1&key=2&token=abc"),
            arrayOf("ruleSearchMethod" to "POST","ruleSearchBody" to "q=1","ruleSearchContentType" to "application/xml"),
            arrayOf("ruleSearchMethod" to "GET","ruleSearchBody" to "q=1")
        )) assertNotNull(provider(*fields).searchUnsupportedReason)
    }

    @Test fun pagesFollowExplicitLinksUntilCycleAndRejectCrossOrigin() {
        val root=Rules.root("""{"images":["a"],"next":"/2"}""")
        val fetched=mutableListOf<String>()
        val items=boundedRulePages(root to "https://test.invalid/1","$.next",12,emptyMap(),
            {url,_ ->
                fetched+=url
                Rules.root("""{"images":["b"],"next":"/1"}""") to url
            }) {node,_->Rules.values(node,"$.images").map{it.toString()}}
        assertEquals(listOf("a","b"),items)
        assertEquals(listOf("https://test.invalid/2"),fetched)
        for(next in listOf("https://other.invalid/2","http://test.invalid/2","/2?token=xxx","http://127.0.0.1/")) {
            val node=Rules.root("""{"images":["a"],"next":"$next"}""")
            val out=boundedRulePages(node to "https://test.invalid/1","$.next",12,emptyMap(),
                {_,_->error("unsafe next fetched")}) {n,_->Rules.values(n,"$.images")}
            assertEquals(1,out.size)
        }
    }

    @Test fun jsonPathNumericalComparisonsAndArrayOperations() {
        val node=Rules.root("""{"items":[{"n":1},{"n":2},{"n":3},{"n":4}]}""")
        assertEquals(listOf("3","4"),Rules.values(node,"$.items[?(@.n>=3)].n"))
        assertEquals(listOf("2","3"),Rules.values(node,"$.items[1:3].n"))
        assertEquals(listOf("4","1"),Rules.values(node,"$.items[-1,0].n"))
    }
}
