package cn.mist.reader

import com.google.gson.Gson
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test

/** All inputs are fabricated public response shapes; no copyrighted content, real source, or network. */
class NativeEngine49Test {
    private val origin="https://fixture.invalid"
    private fun pipe(text:String)="@pipe:"+text.trimIndent()
    private fun provider(extra:Map<String,String> = emptyMap())=Provider(mapOf(
        "bookSourceName" to "合成公开图源", "bookSourceUrl" to origin, "bookSourceType" to "comic",
        "ruleSearchUrl" to "/search?q={{key}}", "ruleSearchList" to "$.books[*]",
        "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters[*]", "ruleChapterName" to "$.title",
        "ruleContentUrl" to "$.url", "ruleBookContent" to "$.images[*]"
    )+extra,true)
    private fun wrap(p:Provider)=Gson().toJson(mapOf("format" to "mist-source","version" to 2,"rules" to p.rules))

    @Test fun compoundJsonPathTypedPredicatesAndStridedSlice() {
        val root=Rules.root("""{"items":[{"name":"A","free":true,"n":1},{"name":"B","free":true,"n":2},{"name":"C","free":false,"n":3},{"name":"D","free":true,"n":0}],"pages":[0,1,2,3,4]}""")
        assertEquals(listOf("A","B"),Rules.values(root,"$.items[?(@.free == true && (@.n >= 2 || @.name == 'A'))].name"))
        assertEquals(listOf("0","2","4"),Rules.values(root,"$.pages[::2]"))
        assertEquals(listOf("4","2","0"),Rules.values(root,"$.pages[::-2]"))
        assertEquals(listOf("1","3"),Rules.values(root,"$.pages[1:5:2]"))
        assertEquals(emptyList<Any>(),Rules.values(root,"$.pages[::0]"))
        assertFalse(provider(mapOf("ruleBookContent" to "$.pages[::0]")).readUsable)
        assertFalse(provider(mapOf("ruleBookContent" to "@css:img[")).readUsable)
        assertFalse(provider(mapOf("ruleBookContent" to "$.pages[?(@.x == alert(1))]")).readUsable)
        assertEquals(listOf("B","C"),Rules.values(root,"$.items[?(@.name =~ /B|C/)].name"))
    }

    @Test fun mixedJsonHtmlXPathCssEntersActualSearchAndCatalogParsers() {
        val html="""<section><a class="card" href="/a"><h3>  虚构 A </h3><img data-src="/cover.webp"></a>
            <a class="card" href="/b"><h3>虚构 B</h3><img data-src="/cover2.png"></a></section>"""
        val root=Rules.root(JsonObject().apply{addProperty("html",html)}.toString())
        val list=pipe("""
          {"select":"$.html","mode":"values","steps":[{"op":"parseHtml"},
            {"op":"select","rule":"@xpath://a[@class='card']"},
            {"op":"object","fields":{"name":"@css:h3::text","url":"@xpath:@href","cover":"@css:img::attr(data-src)"}}]}
        """)
        val p=provider(mapOf("ruleSearchList" to list,"ruleSearchName" to "$.name",
            "ruleSearchCoverUrl" to "$.cover","ruleChapterList" to list,"ruleChapterName" to "$.name"))
        assertTrue(p.searchUnsupportedReason,p.searchUsable)
        assertTrue(p.readUnsupportedReason,p.readUsable)
        val result=Network.searchBooks(p,root,"$origin/search","虚构")
        assertEquals(listOf("虚构 A","虚构 B"),result.map{it.title})
        assertEquals(listOf("$origin/a","$origin/b"),result.map{it.url})
        assertTrue(result.all{it.sid==p.id})
        assertEquals("$origin/cover.webp",Network.imageRequest(result.first().cover).url.toString())
        val catalog=Network.catalogEntries(p,root,"$origin/book",emptyMap(),true)
        assertEquals(listOf("虚构 A","虚构 B"),catalog.map{it.name})
        assertTrue(catalog.none{it.syntheticName})
        val fallback=p.copy(rules=p.rules+("ruleChapterName" to "$.missing"))
        assertTrue(Network.catalogEntries(fallback,root,"$origin/book",emptyMap(),true).all{it.syntheticName})
        assertEquals("虚构 A",Rules.value(Rules.root(html),"@xpath:normalize-space(//h3/text())"))
        assertEquals(1,importSourceBatch(wrap(p)).fullNative)
    }

    @Test fun explicitImageCandidatesUseAdvertisedResponsiveAndLazyUrlsInOrder() {
        val p=provider(mapOf("ruleBookContent" to pipe("""
          {"select":"@css:.reader img","steps":[{"op":"imageCandidate","attributes":["data-srcset","data-src","src"]}]}
        """)))
        val root=Rules.root("""<article class="reader">
          <img data-srcset="/small.webp 320w, /large.webp 800w" src="/placeholder.gif">
          <img data-src="../page2.avif" src="/placeholder.gif">
          <img src="/page3.png">
        </article>""")
        val page="$origin/chapter/1"
        val refs=Network.pageReferences(p,root,page,emptyMap(),true)
        val requests=refs.map{(value,base)->Network.imageRequest(Network.picture(p,base,value,p["ruleBookContent"])).url.toString()}
        assertEquals(listOf("$origin/large.webp","$origin/page2.avif","$origin/page3.png"),requests)
        assertTrue(runCatching{Network.pageReferences(p,Rules.root("""<article class="reader"><img src="/one.png"><img src="http://127.0.0.1/a"></article>"""),page,emptyMap(),true)}.isFailure)
        assertTrue(runCatching{Network.pageReferences(p,Rules.root("""<article class="reader"><img src="/one.png"><img src="/bad?signature=value"></article>"""),page,emptyMap(),true)}.isFailure)
        assertFalse(provider(mapOf("ruleBookContent" to p["ruleBookContent"].replace("data-srcset","data-access-token"))).readUsable)
    }

    @Test fun incompleteImageUnionAndCapFailClosed() {
        val base=provider()
        val union=pipe("""{"select":"@css:img","steps":[{"op":"imageCandidate","attributes":["data-src"]}]}""")
        val broken=base.copy(rules=base.rules+("ruleBookContent" to (union+"&&@css:a@href")))
        val root=Rules.root("""<img><a href="/other.png">A</a>""")
        assertTrue(runCatching{Network.pageReferences(broken,root,origin,emptyMap(),true)}.isFailure)
        val fallback=base.copy(rules=base.rules+("ruleBookContent" to (union+"||@css:a@href")))
        assertEquals(listOf("/other.png" to origin),Network.pageReferences(fallback,root,origin,emptyMap(),true))
        val huge=Rules.root("""{"images":["""+List(4001){i->"\"/$i.png\""}.joinToString(",")+"]}")
        assertTrue(runCatching{Network.pageReferences(base,huge,origin,emptyMap(),true)}.isFailure)
    }

    @Test fun parseHtmlNeverExecutesScriptOrBypassesExplicitRestriction() {
        val rule=pipe("""{"select":"$.html","steps":[{"op":"parseHtml"},{"op":"select","rule":"@css:img@src","mode":"values"}]}""")
        fun root(html:String)=Rules.root(JsonObject().apply{addProperty("html",html)}.toString())
        val safe=root("""<p>公开示例</p><img src="/one.png"><script>document.write('<img src="/hidden.png">')</script>""")
        assertEquals(listOf("/one.png"),Rules.values(safe,rule))
        val locked=root("""<div>本章节需要购买</div><img src="/one.png">""")
        val result=runCatching{Rules.values(locked,rule+"||$.fallback")}
        assertTrue(result.exceptionOrNull() is SourceAccessException)
        assertNull(boundedResponseJson("""{"unquoted":3,}"""))
        assertNull(boundedResponseJson("[".repeat(50)+"0"+"]".repeat(50)))
        assertNull(boundedResponseJson("""{"message":"本章节需要购买","message":"公开"}"""))
        assertNull(boundedStrictJson("["+List(50_001){"0"}.joinToString(",")+"]"))
        assertNull(boundedResponseJson("["+List(160_001){"0"}.joinToString(",")+"]"))
        assertNull(boundedResponseJson("""{"n":1e999999999}"""))
        assertEquals(SourcePageResult.Locked,detectSourcePageRestriction(Rules.root("""{"requiresPurchase":true,"images":["/a.png"]}""")))
        assertEquals(SourcePageResult.AccountRequired,detectSourcePageRestriction(Rules.root("""{"requiresLogin":true}""")))
        assertNull(detectSourcePageRestriction(Rules.root("""{"vip":true,"paid":true}""")))
    }

    @Test fun urlAndTextTransformsDecodeOnlyFinitePublicData() {
        val root=Rules.root("""{"encoded":"/page?name=A%20B+%E4%B8%AD&amp;v=1","urlsafe":"5Lit5paH","bad":"%FF","nested":[[["A","B"]],[["C"]]]}""")
        val rule=pipe("""{"select":"$.encoded","steps":[{"op":"decodeEntities"},{"op":"percentDecode"},{"op":"resolveUrl"}]}""")
        assertEquals("$origin/page?name=A%20B+%E4%B8%AD&v=1",Rules.value(root,rule,emptyMap(),origin))
        assertEquals("中文",Rules.value(root,pipe("""{"select":"$.urlsafe","steps":[{"op":"base64UrlUtf8"}]}""")))
        assertTrue(Rules.values(root,pipe("""{"select":"$.bad","steps":[{"op":"percentDecode"}]}""")).isEmpty())
        assertEquals(listOf("A","B","C"),Rules.values(root,pipe("""{"select":"$.nested","steps":[{"op":"flatten","depth":2}]}""")))
    }

    @Test fun fivePublicStagesAndFinalBindingNeverRefetchCurrentPage() {
        val raw="""[{"bind":{"work":"$.id"}},{"select":"$.next"},{"select":"$.next"},{"select":"$.next"},{"bind":{"lastChapter":"$.id"}}]"""
        val steps=parsePublicReadSteps(raw)
        val requested=mutableListOf<String>()
        val addresses=listOf("$origin/b","$origin/c","$origin/d")
        val flow=runPublicReadSteps(Rules.root("""{"id":"42","next":"/b"}""") to "$origin/a",origin,steps){url,_->
            requested+=url
            val body=when(url){addresses[0]->"""{"next":"/c"}""";addresses[1]->"""{"next":"/d"}""";else->"""{"id":"9"}"""}
            Rules.root(body) to url
        }
        assertEquals(addresses,requested)
        assertEquals(mapOf("work" to "42","lastChapter" to "9"),flow.variables)
        assertTrue(runCatching{parsePublicReadSteps("["+List(6){"""{"select":"$.next"}"""}.joinToString(",")+"]")}.isFailure)
        assertTrue(runCatching{runPublicReadSteps(Rules.root("""{"id":"42","next":"/a"}""") to "$origin/a",origin,steps){_,_->error("forbidden request")}}.isFailure)
    }

    @Test fun explicitOffsetPagingTraversesCompleteDirectoryAndRejectsInconsistentResponse() {
        val raw="""{"mode":"offset","parameter":"offset","currentRule":"$.offset","totalRule":"$.total","pageSizeRule":"$.size"}"""
        val paging=parsePublicPaging(raw)
        val p=provider(mapOf("ruleChapterPaging" to raw))
        fun response(offset:Int)=Rules.root("""{"offset":$offset,"total":5,"size":2,"chapters":[{"title":"C${offset+1}","url":"/ch/${offset+1}"}${if(offset<4)""",{"title":"C${offset+2}","url":"/ch/${offset+2}"}""" else ""}]}""") to "$origin/list?work=7&offset=$offset"
        val calls=mutableListOf<String>()
        val entries=publicStructuredPages(response(0),origin,paging,24,emptyMap(),{next,_->
            calls+=next;response(next.substringAfter("offset=").toInt())
        }){node,address->Network.catalogEntries(p,node,address,emptyMap(),true)}
        assertEquals((1..5).map{"C$it"},entries.map{it.name})
        assertEquals(listOf("$origin/list?work=7&offset=2","$origin/list?work=7&offset=4"),calls)
        val invalid=response(2).first to "$origin/list?offset=0"
        assertTrue(runCatching{publicStructuredPages(response(0),origin,paging,24,emptyMap(),{_,_->error("must fail before fetching")}){_,_->listOf("partial")}}.isFailure)
        assertTrue(runCatching{paging.next(invalid.first,invalid.second,origin,emptyMap())}.isFailure)
        assertTrue(runCatching{parsePublicPaging(raw.replace("offset\",\"parameter\":\"offset","offset\",\"parameter\":\"token"))}.isFailure)
    }

    @Test fun traceRecordsStageCountsButNotNodeValues() {
        val trace=mutableListOf<String>()
        val data=Rules.root("""{"x":"private-like-sample"}""")
        SourceNetworkTrace.track(trace::add){
            Rules.values(data,pipe("""{"select":"$.x","steps":[{"op":"decodeJson"},{"op":"take","count":1}]}"""))
        }
        assertTrue(trace.any{"第 1 步" in it})
        assertFalse(trace.joinToString().contains("private-like-sample"))
    }
}
