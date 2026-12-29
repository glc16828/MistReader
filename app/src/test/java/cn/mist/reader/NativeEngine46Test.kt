package cn.mist.reader

import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

/** Real 4.6 parser on synthetic public response shapes, no private or live content. */
class NativeEngine46Test {
    private val host="https://fixture.invalid"
    private fun pipe(raw:String)="@pipe:"+raw.trimIndent()
    private fun provider(extra:Map<String,String> = emptyMap())=Provider(mapOf(
        "bookSourceName" to "公开数据测试", "bookSourceUrl" to host,
        "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "$.books[*]",
        "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters[*]","ruleChapterName" to "$.title",
        "ruleContentUrl" to "$.url","ruleBookContent" to "$.images[*]"
    )+extra,true)
    private fun nativeImport(p:Provider)=importSourceBatch(Gson().toJson(mapOf("format" to "mist-source","version" to 2,"rules" to p.rules)))
    private val paging="""{"mode":"page","parameter":"page","currentRule":"$.pageInfo.page","totalRule":"$.pageInfo.totalPages"}"""
    private val steps="""[{"select":"$.next","bind":{"comic":"$.id"}},{"select":"$.catalog"}]"""

    @Test fun publicNumberAndTemplateFromVisibleLiteralData() {
        val rule=pipe("""
            {"select":"@css:script#public","steps":[{"op":"scriptData"},
            {"op":"object","fields":{
              "count":{"rule":"@self","capture":"totalPages=([0-9]+)","group":1},
              "base":{"rule":"@self","capture":"imgBaseUrl='([^']+)'","group":1}
            }},
            {"op":"sequence","countRule":"$.count","start":9},
            {"op":"template","pattern":"{base}/{index:pad3}.webp",
             "fields":{"base":"$.base","index":"$.index"}}]}
        """)
        val root=Rules.root("""<script id="public">var totalPages=3; var imgBaseUrl='https://cdn.fixture.invalid/images';</script>""")
        assertEquals((9..11).map{"https://cdn.fixture.invalid/images/"+it.toString().padStart(3,'0')+".webp"},Rules.values(root,rule))
        val report=nativeImport(provider(mapOf("ruleBookContent" to rule)))
        assertEquals(report.rejected.toString(),1,report.fullNative)
        val invalid=Rules.root("""<script id="public">var totalPages=1001; var imgBaseUrl='https://cdn.fixture.invalid/images';</script>""")
        assertTrue(Rules.values(invalid,rule).isEmpty())
        val missing=Rules.root("""<script id="public">var imgBaseUrl='https://cdn.fixture.invalid/images';</script>""")
        assertTrue(Rules.values(missing,rule).isEmpty())
        // A credentialed or private URL cannot escape a new generated template.
        val unsafe=Rules.root("""<script id="public">var totalPages=3; var imgBaseUrl='http://127.0.0.1/images';</script>""")
        assertTrue(Rules.values(unsafe,rule).isEmpty())
    }

    @Test fun conditionalObjectFieldsAndScopedVariables() {
        val rule=pipe("""
            {"select":"$.items[*]","steps":[
             {"op":"object","fields":{"title":{"when":{"rule":"$.title","match":"nonEmpty"},"then":"$.title","else":"$.fallback"},
             "url":"$.url","series":{"variable":"comic"},"type":{"literal":"public"}}},
             {"op":"filter","rule":"$.url","match":"nonEmpty"}]}
        """)
        val nodes=Rules.values(Rules.root("""{"items":[{"title":"A","url":"/1"},{"fallback":"B","url":"/2"},{"title":"C"}]}"""),
            rule,true,mapOf("comic" to "17"))
        assertEquals(listOf("A","B"),nodes.map{Rules.value(it,"$.title")})
        assertTrue(nodes.all{Rules.value(it,"$.series")=="17"&&Rules.value(it,"$.type")=="public"})
        val p=provider(mapOf("ruleSearchList" to rule))
        assertTrue(p.searchUsable)
        val unknown=rule.replace("\"nonEmpty\"","\"eval\"")
        assertFalse(provider(mapOf("ruleSearchList" to unknown)).searchUsable)
    }

    @Test fun numericPaginationUsesObservedResourceAndExplicitResponseFields() {
        val p=parsePublicPaging(paging)
        fun response(page:Int)=Rules.root("""{"pageInfo":{"page":$page,"totalPages":3},"chapters":[{"title":"Chapter $page","url":"/read/$page"}]}""") to "$host/catalog?titleId=5&page=$page&sort=ASC"
        val seen=mutableListOf<String>()
        val all=publicStructuredPages(response(1),host,p,12,emptyMap(),{url,_->
            seen+=url; val page=seen.size+1;response(page)
        }){node,_->Rules.values(node,"$.chapters[*]",true).map{Rules.value(it,"$.title")}}
        assertEquals(listOf("Chapter 1","Chapter 2","Chapter 3"),all)
        assertEquals(listOf("$host/catalog?titleId=5&page=2&sort=ASC","$host/catalog?titleId=5&page=3&sort=ASC"),seen)
        assertTrue(runCatching{publicStructuredPages(response(1),host,p,1,emptyMap(),{_,_->error("must not fetch")}){_,_->listOf("partial")}}.isFailure)
        val invalid=response(1).first to "$host/catalog?page=2"
        assertTrue(runCatching{publicStructuredResponse(invalid,host,p,2,emptyMap()){_,_->error("must not fetch")}}.isFailure)
        val second=publicStructuredResponse(response(1),host,p,2,emptyMap()){_,_->response(2)}
        assertEquals("Chapter 2",Rules.value(second!!.first,"$.chapters[0].title"))
        assertNull(publicStructuredResponse(response(1),host,p,4,emptyMap()){url,_->response(url.substringAfter("page=").substringBefore('&').toInt())})
    }

    @Test fun cursorPaginationStopsAtExplicitEndAndRejectsSecrets() {
        val p=parsePublicPaging("""{"mode":"cursor","parameter":"cursor","nextRule":"$.nextCursor","hasMoreRule":"$.hasMore"}""")
        val first=Rules.root("""{"nextCursor":"public-2","hasMore":true}""") to "$host/list"
        val second=Rules.root("""{"hasMore":false}""") to "$host/list?cursor=public-2"
        val seen=mutableListOf<String>()
        val result=publicStructuredResponse(first,host,p,2,emptyMap()){url,_->seen+=url;second}
        assertNotNull(result)
        assertEquals(listOf("$host/list?cursor=public-2"),seen)
        assertNull(publicStructuredResponse(first,host,p,3,emptyMap()){_,_->second})
        val cycle=Rules.root("""{"hasMore":true,"nextCursor":"public-2"}""") to "$host/list?cursor=public-2"
        assertTrue(runCatching{publicStructuredResponse(first,host,p,3,emptyMap()){_,_->cycle}}.isFailure)
        assertTrue(runCatching{publicStructuredPages(first,host,p,6,emptyMap(),{_,_->cycle}){_,_->listOf("partial")}}.isFailure)
        assertTrue(runCatching{parsePublicPaging(paging.replace("\"page\"","\"token\""))}.isFailure)
        assertNull(guardedFlowAddress(host,"$host/list?%2574oken=hidden"))
        assertNull(guardedFlowAddress(host,"$host/list?signature=hidden"))
        assertNull(guardedFlowAddress(host,"https://user:pass@fixture.invalid/list"))
        assertNull(guardedFlowAddress(host,"http://fixture.invalid/list"))
        assertNull(guardedFlowAddress(host,"https://other.invalid/list"))
        assertNotNull(guardedFlowAddress(host,"$host/search?key=ordinary"))
    }

    @Test fun orderedReadStepsBindPublicDataAndRejectRestrictionBeforeFetch() {
        val plan=parsePublicReadSteps(steps)
        val first=Rules.root("""{"next":"/index","id":"5"}""") to "$host/comic"
        val seen=mutableListOf<String>()
        val response=runPublicReadSteps(first,host,plan){next,_->
            seen+=next
            if(seen.size==1)Rules.root("""{"catalog":"/directory"}""") to next
            else Rules.root("""{"chapters":[{"title":"Chapter","url":"/read"}]}""") to next
        }
        assertEquals(listOf("$host/index","$host/directory"),seen)
        assertEquals("5",response.variables["comic"])
        assertEquals("Chapter",Rules.value(response.node,"$.chapters[0].title"))
        fun reject(text:String,url:String="$host/comic"){
            assertTrue(runCatching{runPublicReadSteps(Rules.root(text) to url,host,plan){_,_->fail("Forbidden fetch");error("unexpected")}}.isFailure)
        }
        reject("""{"message":"本章节需要购买","next":"/index","id":"5"}""")
        reject("""{"next":"https://other.invalid/x","id":"5"}""")
        reject("""{"next":"/index?auth=hidden","id":"5"}""")
        reject("""{"next":"/comic","id":"5"}""")
        reject("""{"next":["/index","/other"],"id":"5"}""")
        // Public request declarations have no method/header or arbitrary URL list.
        assertTrue(runCatching{parsePublicReadSteps("""[{"select":"$.x","method":"POST"}]""")}.isFailure)
        assertTrue(runCatching{parsePublicReadSteps("""[{"select":"https://fixture.invalid/fixed"}]""")}.isFailure)
        assertTrue(runCatching{parsePublicReadSteps("""[{"select":"$.x","bind":{"token":"$.id"}}]""")}.isFailure)
    }

    @Test fun allFlowsRoundtripAndExposeCapabilities() {
        val p=provider(mapOf(
            "ruleSearchUrl" to "/search?q={{key}}&page=1",
            "ruleSearchPaging" to paging,"ruleSearchRequestSteps" to steps,
            "ruleChapterPaging" to paging,"ruleChapterRequestSteps" to steps,
            "ruleContentPaging" to paging,"ruleContentRequestSteps" to steps,
            "ruleFindUrl" to "/catalog?page=1","ruleFindPaging" to paging,"ruleFindRequestSteps" to steps
        ))
        assertTrue(p.searchUnsupportedReason,p.searchUsable)
        assertTrue(p.readUnsupportedReason,p.readUsable)
        assertTrue(p.discoveryUsable)
        val feed=discoveryFeeds(p).single()
        assertTrue(discoveryCanRequestPage(p,feed,2))
        assertEquals(paging,feed.pagingRule)
        val report=nativeImport(p)
        assertEquals(report.rejected.toString(),1,report.fullNative)
        val wrapped=exportNativeSourcePack(report.accepted)
        assertEquals(1,importSourceBatch(wrapped).fullNative)
        // Native JSON may also use structured arrays/objects without escaping.
        val obj=JsonParser.parseString(Gson().toJson(mapOf("format" to "mist-source","version" to 2,"rules" to p.rules))).asJsonObject
        val rules=obj.getAsJsonObject("rules")
        rules.add("ruleChapterPaging",JsonParser.parseString(paging))
        rules.add("ruleChapterRequestSteps",JsonParser.parseString(steps))
        assertEquals(1,importSourceBatch(obj.toString()).fullNative)
        val pinned=p.copy(rules=p.rules+("sourceDisplayPinned" to "true"))
        assertEquals(p.remoteIdentity,pinned.remoteIdentity)
        assertEquals(effectiveSourceFingerprint(p.rules),effectiveSourceFingerprint(pinned.rules))
        assertFalse(provider(mapOf("ruleChapterPaging" to paging,"ruleChapterNextUrl" to "$.next")).catalogUsable)
        assertFalse(provider(mapOf("ruleChapterRequestSteps" to steps,"ruleChapterUrl" to "$.old")).catalogUsable)
        assertFalse(provider(mapOf("ruleBookSource" to "unused","bookSourceUrl" to "http://fixture.invalid","ruleContentPaging" to paging)).readUsable)
        assertFalse(provider(mapOf("ruleFindUrl" to "/catalog","ruleFindPaging" to "{malformed}")).discoveryUsable)
    }
}
