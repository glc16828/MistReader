package cn.mist.reader

import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream

class NativeEngine45Test {
    private val origin="https://fixture.invalid"
    private fun pipeline(json:String)="@pipe:"+json.trimIndent()
    private val listRule=pipeline("""
        {"select":"@css:script#state","steps":[{"op":"scriptData"},
        {"op":"decodeJson","mode":"assignment","name":"window.PUBLIC"},
        {"op":"select","rule":"$.books[*]"},
        {"op":"filter","rule":"$.name","match":"nonEmpty"},
        {"op":"distinct","rule":"$.id"},
        {"op":"sort","rule":"$.order","type":"number"},
        {"op":"object","fields":{"title":"$.name","url":"$.url"}}
        ]}
    """)
    private fun fixtureProvider(extra:Map<String,String> = emptyMap())=Provider(mapOf(
        "bookSourceName" to "声明式测试",
        "bookSourceUrl" to origin,
        "bookSourceType" to "comic",
        "ruleSearchUrl" to "/search?q={{key}}",
        "ruleSearchList" to listRule,
        "ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters[*]",
        "ruleContentUrl" to "$.url",
        "ruleBookContent" to "$.images[*]"
    )+extra,true)
    @Test fun multiStepNodePipelineImportsAndSearches() {
        val input=Rules.root("""<script id="state">window.PUBLIC={"books":[
            {"id":"B","order":12,"name":"晚","url":"/book/b"},
            {"id":"A","order":2,"name":"早","url":"/book/a"},
            {"id":"A","order":5,"name":"重复","url":"/book/dup"},
            {"id":"X","order":1,"name":"","url":"/book/x"}
        ]};</script>""")
        val p=fixtureProvider()
        assertTrue(p.searchUsable)
        assertTrue(p.readUsable)
        val books=Network.searchBooks(p,input,origin,"测试")
        assertEquals(listOf("早","晚"),books.map{it.title})
        assertEquals(listOf("$origin/book/a","$origin/book/b"),books.map{it.url})
        val wrapper=JsonObject().apply {
            addProperty("format","mist-source");addProperty("version",2)
            add("rules",JsonObject().apply{p.rules.forEach{(k,v)->addProperty(k,v)}})
        }
        val imported=importSourceBatch(wrapper.toString())
        assertEquals(1,imported.fullNative)
        assertEquals(emptyList<SourceImportIssue>(),imported.rejected)
    }

    @Test fun inertJsonpAndCompression() {
        val jsonp=Rules.root("""publicData({"urls":["/b","/a"],"name":"A & B"});""")
        val jsonpRule=pipeline("""
            {"select":"@raw","steps":[{"op":"decodeJson","mode":"jsonp","name":"publicData"},
            {"op":"select","rule":"$.urls[*]","mode":"values"},{"op":"reverse"},
            {"op":"join","delimiter":","}]}
        """)
        assertEquals("/a,/b",Rules.value(jsonp,jsonpRule))
        val bytes=ByteArrayOutputStream().also { out->
            GZIPOutputStream(out).use{it.write("""{"values":["中文","A B"]}""".toByteArray())}
        }.toByteArray()
        val encoded=Base64.getEncoder().encodeToString(bytes)
        val root=Rules.root("""{"blob":"$encoded"}""")
        val compressed=pipeline("""
          {"select":"$.blob","mode":"values","steps":[{"op":"gzipBase64Utf8"},
          {"op":"decodeJson"},{"op":"select","rule":"$.values[*]","mode":"values"},
          {"op":"urlEncode"},{"op":"transform","rule":{"op":"affix","prefix":"/x?q=","suffix":""}}]}
        """)
        assertEquals(listOf("/x?q=%E4%B8%AD%E6%96%87","/x?q=A%20B"),Rules.values(root,compressed))
    }

    @Test fun rejectsExecutableSuffixAndUnknownOps() {
        assertNull(decodePublicJsonLiteral("""window.PUBLIC={"x":1}; doMore()""","assignment","window.PUBLIC"))
        assertNull(decodePublicJsonLiteral("""foo({"x":1}); alert(1)""","jsonp","foo"))
        assertNull(decodePublicJsonLiteral("""foo({x:1});""","jsonp","foo"))
        assertNotNull(decodePublicJsonLiteral("""var PUBLIC={"x":1};""","assignment","PUBLIC"))
        assertTrue(Rules.values(Rules.root("{}"),pipeline("""{"select":"@root","steps":[{"op":"eval","value":"1"}]}""")).isEmpty())
        assertTrue(Rules.values(Rules.root("{}"),pipeline("""{"select":"@root","steps":[{"op":"take","count":4001}]}""")).isEmpty())
        val malformed=fixtureProvider(mapOf("ruleBookContent" to pipeline("""{"select":"@root","steps":[{"op":"fetch","url":"/other"}]}""")))
        assertFalse(malformed.readUsable)
        assertFalse(fixtureProvider(mapOf("rulePageRender" to "js")).readUsable)
        assertFalse(fixtureProvider(mapOf("rulePageRender" to "dom")).readUsable)
    }

    @Test fun cursorRequestsOnlyFollowExplicitSameOrigin() {
        val first=Rules.root("""{"next":"/api/list?cursor=2","items":[1]}""") to "$origin/api/list"
        val second=Rules.root("""{"next":"/api/list?cursor=3","items":[2]}""") to "$origin/api/list?cursor=2"
        val seen=mutableListOf<String>()
        val fetched=cursorResponse(first,"$.next",2){url,_->seen+=url;second}
        assertEquals(listOf("$origin/api/list?cursor=2"),seen)
        assertEquals("2",Rules.value(fetched!!.first,"$.items[0]"))
        val no=cursorResponse(first,"$.next",3){_,_->second}
        assertNull(no)
        val bad=Rules.root("""{"next":"https://other.invalid/api"}""") to "$origin/api/list"
        assertNull(cursorResponse(bad,"$.next",2){_,_-> fail("Must not fetch another origin");second})
        assertNull(samePublicPipelineUrl(origin,"https://fixture.invalid/x?sig=secret"))
        assertNull(samePublicPipelineUrl(origin,"http://fixture.invalid/x"))
        assertNull(samePublicPipelineUrl(origin,"https://user:pass@fixture.invalid/x"))
        assertNull(samePublicPipelineUrl(origin,"https://fixture.invalid/x#fragment"))
        val s=fixtureProvider(mapOf("ruleFindUrl" to "/list","ruleFindNextUrl" to "$.next"))
        assertTrue(discoveryCanRequestPage(s,discoveryFeeds(s).single(),2))
        assertNull(discoveryPageAddress(s,discoveryFeeds(s).single(),2))
    }

    @Test fun intermediatePagesPreserveOrderAndStopOnRestrictedOrCrossOrigin() {
        val seen=mutableListOf<String>()
        val input=listOf("/reader/1" to "$origin/chapter","/reader/2" to "$origin/chapter")
        val pages=resolveIntermediatePages(input,origin,{n,_->Rules.values(n,"$.images[*]").map{it.toString()}},{u,_->
            seen+=u; Rules.root("""{"images":["https://cdn.invalid/${seen.size}.png"]}""") to u
        })
        assertEquals(listOf("$origin/reader/1","$origin/reader/2"),seen)
        assertEquals(listOf("https://cdn.invalid/1.png","https://cdn.invalid/2.png"),pages)
        assertTrue(runCatching{
            resolveIntermediatePages(listOf("https://other.invalid/reader" to origin),origin,{_,_->emptyList()},{_,_->error("Forbidden fetch")})
        }.isFailure)
        assertTrue(runCatching{
            resolveIntermediatePages(input,origin,{_,_->listOf("should-not-use")},{u,_->
                Rules.root("""{"message":"本章节需要购买"}""") to u
            })
        }.isFailure)
        assertTrue(fixtureProvider(mapOf("ruleImageResolve" to "$.image")).readUsable)
    }
}
