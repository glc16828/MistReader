package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class SearchProgress48Test {
    private val host="https://fixture.invalid"
    private fun book(id:String)=Book(id,id,url="$host/$id")
    private fun reply(vararg ids:String,more:Boolean)=SearchPageResult(ids.map(::book),more)

    @Test fun duplicateAgainstShelfIsNotExhaustionAndFailuresDoNotAdvance() {
        val first=SourceSearchProgress().accept(reply("A",more=true))
        assertEquals(2,first.page)
        assertFalse(first.ended)
        // No accept callback on timeout: retry retains page 2, independent of other sources.
        val other=SourceSearchProgress().accept(reply("C",more=false))
        assertTrue(other.ended)
        assertEquals(2,first.page)
        assertTrue(first.accept(reply("B",more=false)).ended)
    }

    @Test fun emptyRepeatedAndBoundedPagesEnd() {
        val first=SourceSearchProgress().accept(reply("A",more=true))
        val repeat=first.accept(reply("A",more=true))
        assertFalse(repeat.ended)
        assertTrue(repeat.accept(reply("A",more=true)).ended)
        val two=first.accept(reply("B",more=true))
        assertTrue(two.accept(reply("A",more=true)).accept(reply("B",more=true)).ended)
        assertTrue(first.accept(reply(more=true)).ended)
        assertTrue(SourceSearchProgress(page=50).accept(reply("B",more=true)).ended)
    }

    @Test fun explicitTemplatesAndNextLinksOnly() {
        fun p(url:String)=Provider(mapOf("bookSourceName" to "fixture","bookSourceUrl" to host,"ruleSearchUrl" to url),true)
        assertFalse(searchTemplateHasNext(p("/search?q={{key}}"),"a",1))
        assertTrue(searchTemplateHasNext(p("/search?q={{key}}&page={{page}}"),"a",1))
        assertFalse(searchTemplateHasNext(p("/search?q={{key}}&page={{page}}"),"a",50))
        val form=p("/search").copy(rules=p("/search").rules+mapOf("ruleSearchMethod" to "POST","ruleSearchBody" to "q={{key}}&page={{page}}"))
        assertTrue(searchTemplateHasNext(form,"a",1))
        fun response(next:String)=Rules.root("""{"next":"$next"}""") to "$host/catalog?page=1"
        assertTrue(explicitSearchNext(host,response("?page=2"),"$.next",emptyMap()))
        assertFalse(explicitSearchNext(host,response("https://other.invalid/catalog?page=2"),"$.next",emptyMap()))
        assertFalse(explicitSearchNext(host,response("?page=1"),"$.next",emptyMap()))
        assertFalse(explicitSearchNext(host,response("?token=private"),"$.next",emptyMap()))
    }

    @Test fun strictChapterNavigationNeverCallsIncompleteChapterComplete() {
        fun node(next:String)=Rules.root("""{"next":"$next","items":["one"]}""")
        val first=node("/2") to "$host/1"
        val all=boundedRulePages(first,"$.next",4,emptyMap(),true,{url,_->node("") to url}){n,_->Rules.values(n,"$.items")}
        assertEquals(2,all.size)
        for(next in listOf("/1","https://other.invalid/2","/2?token=private")) {
            try {
                boundedRulePages(node(next) to "$host/1","$.next",4,emptyMap(),true,{_,_->error("unsafe request")}){n,_->Rules.values(n,"$.items")}
                fail("Expected incomplete pagination error")
            } catch(_:java.io.IOException) { }
        }
        try {
            boundedRulePages(first,"$.next",1,emptyMap(),true,{_,_->error("over budget")}){n,_->Rules.values(n,"$.items")}
            fail("Expected limit error")
        }catch(_:java.io.IOException){}
    }
}
