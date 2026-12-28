package cn.mist.reader

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class StructuredRule43Test {
    private val fixture=mapOf(
        "bookSourceName" to "公开结构化测试",
        "bookSourceUrl" to "https://fixture.invalid",
        "ruleSearchUrl" to "/search?q={{key}}",
        "ruleSearchList" to """@data:{"select":"script#works","path":"$.books[*]","distinctBy":"$.url"}""",
        "ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url",
        "ruleSearchCoverUrl" to "$.cover",
        "ruleChapterList" to """@data:{"select":"div#catalog","attribute":"data-json","path":"$.catalog[*]","reverse":true}""",
        "ruleChapterName" to "$.name",
        "ruleContentUrl" to "$.url",
        "ruleBookContent" to """@data:{"select":"$.payload","path":"$.pages[*].url"}""",
        "ruleContentNextUrl" to "$.next"
    )

    @Test fun fullImportSearchAndChapterFlowFromInertPublicData() {
        val p=importSourceBatch(Gson().toJson(mapOf(
            "format" to "mist-source","version" to 2,"rules" to fixture
        ))).nativeOnly().accepted.single()
        assertTrue(p.usable)
        val root=Rules.root("""<script type="application/json" id="works">{"books":[{"title":"虚构作品","url":"/work","cover":"/cover.jpg"},{"title":"重复","url":"/work"}]}</script>""")
        val books=Network.searchBooks(p,root,p.host,"虚构作品")
        assertEquals(1,books.size)
        assertEquals("虚构作品",books.single().title)
        assertEquals("https://fixture.invalid/work",books.single().url)
        val page=Rules.root("""<div id="catalog" data-json='{"catalog":[{"name":"2","url":"/ch2"},{"name":"1","url":"/ch1"}]}'></div>""")
        assertEquals(listOf("1","2"),Rules.values(page,p["ruleChapterList"],true).map { Rules.value(it,p["ruleChapterName"]) })
        val response=Rules.root("""{"payload":"{\"pages\":[{\"url\":\"/1.png\"},{\"url\":\"/2.png\"}]}","next":"/chapter?page=2"}""")
        assertEquals(listOf("/1.png","/2.png"),Rules.values(response,p["ruleBookContent"]))
        assertEquals("/chapter?page=2",Rules.value(response,p["ruleContentNextUrl"]))
    }

    @Test fun strictJsonNeverRunsScriptsOrInterpretsJavaScriptLiterals() {
        val rule="""@data:{"select":"script#x","path":"$.pages[*]"}"""
        for(html in listOf(
            """<script id="x">{"pages":["/a.png"]}</script>""",
            """<script type="application/json" id="x">window.data={"pages":["/a.png"]}</script>""",
            """<script type="application/json" id="x">{pages:['/a.png']}</script>""",
            """<script type="application/json" id="x">{"pages":["/a.png"]};danger()</script>""",
            """<script type="application/json" id="x">{"pages":["/a.png",]}</script>"""
        ))assertTrue(html,Rules.values(Rules.root(html),rule).isEmpty())
        assertNull(boundedStrictJson("[".repeat(49)+"]".repeat(49)))
        assertNull(boundedStrictJson("{\"x\":"+ "0".repeat(2_000_010)+"}"))
        for(bad in listOf(
            """@data:{"select":"script#x","path":"$.pages[*]","execute":true}""",
            """@data:{"select":"script#x","path":"$.pages[*]","attribute":"onclick"}""",
            """@data:{"select":"script#x","path":"$.pages[*]","limit":4001}""",
            """@data:{"select":"script#x","path":"$.pages[*]","distinctBy":"href"}"""
        ))assertFalse(bad,Provider(fixture+("ruleSearchList" to bad)).searchUsable)
    }

    @Test fun structuredRulesSupportExplicitFallbackAndBoundedNodeOperations() {
        val root=Rules.root("""<a class="work" href="/a">A</a><a class="work" href="/b">B</a><a class="work" href="/a">Duplicate</a><a class="fallback" href="/f">F</a>""")
        val rule="""@nodes:{"select":"@css:a.work","distinctBy":"href","reverse":true,"limit":2}"""
        assertEquals(listOf("B","A"),Rules.values(root,rule,true).map { Rules.value(it,"text") })
        assertEquals(listOf("/f"),Rules.values(root,"""@data:{"select":"script#missing","path":"$.pages"}||@css:a.fallback@href"""))
        assertEquals(listOf("F"),Rules.values(root,"""@css:a.missing@text||@nodes:{"select":"@css:a.fallback","limit":1}"""))
        assertTrue(Provider(fixture+("ruleSearchList" to rule)).searchUsable)
    }

    @Test fun exactPureLegacyFormsAndOptionalPaginationAliases() {
        val json=Rules.root("""{"payload":"{\"works\":[1,2]}","values":[1,2,3]}""")
        assertEquals(listOf("1","2"),Rules.values(json,"""$.payload@js:JSON.parse(result)""").flatMap {
            Rules.values(Rules.root(it.toString()),"$.works")
        })
        assertEquals(listOf("3","2","1"),Rules.values(json,"$.values@js:result.reverse()"))
        assertEquals(listOf("1","2"),Rules.values(json,"$.values@js:result.slice(0,2)"))
        assertTrue(Rules.values(json,"$.values@js:result.reverse();danger()").isEmpty())
        val fields=fixture-"ruleContentNextUrl"
        val p=Provider(fields+("ruleContentUrlNext" to "$.next"))
        assertEquals("$.next",p["ruleContentNextUrl"])
        assertTrue(p.readUsable)
        val older=Provider(fields+("ruleContentUrlNext" to "@js:java.ajax('private')"))
        assertEquals("",older["ruleContentNextUrl"])
        assertTrue(older.readUsable)
    }
}
