package cn.mist.reader

import com.google.gson.Gson
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class SourceEngineV2Test {
    private val fixture=mapOf(
        "bookSourceName" to "公开合成测试",
        "bookSourceUrl" to "https://fixture.invalid",
        "ruleSearchUrl" to "/search?q={{key}}",
        "ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters",
        "ruleChapterName" to "$.name",
        "ruleContentUrl" to "$.url",
        "ruleBookContent" to "$.pages[*]"
    )
    private fun body(request:Request)=Buffer().apply{request.body!!.writeTo(this)}.readUtf8()

    @Test fun nativeEnvelopeAndPackVersioned() {
        val source=mapOf("format" to "mist-source","version" to 2,"rules" to fixture)
        val pack=mapOf("format" to "mist-source-pack","version" to 2,"sources" to listOf(source,source))
        val report=importSourceBatch(Gson().toJson(pack))
        assertEquals(2,report.total)
        assertEquals(1,report.duplicateCount)
        assertTrue(report.accepted.single().usable)
        assertEquals("雾漫原生 v2",report.accepted.single()["sourceImportFormat"])
        assertTrue(importSourceBatch(Gson().toJson(source+("version" to 9))).accepted.isEmpty())
        assertTrue(importSourceBatch(Gson().toJson(pack+("version" to 9))).accepted.isEmpty())
    }

    @Test fun nativeDataTransformsDoNotExecuteAnyScript() {
        val node=Rules.root("""{"title":"a--a","url":"/comic/7","pages":"https://fixture.invalid/1.png\nhttps://fixture.invalid/2.png"}""")
        val affix=compileNativeAlias("""$.url@js:'https://fixture.invalid'+result""")
        assertTrue(affix.startsWith("@native:"))
        assertEquals("https://fixture.invalid/comic/7",Rules.value(node,affix))
        val replace=compileNativeAlias("""$.title@js:result.replace("a","b")""")
        assertEquals("b--a",Rules.value(node,replace))
        val native="""@native:{"select":"$.pages","op":"splitLines"}"""
        assertEquals(listOf("https://fixture.invalid/1.png","https://fixture.invalid/2.png"),Rules.values(node,native))
        assertEquals(2,Rules.values(Rules.root("""[{"id":1},{"id":2}]"""),"""@js:JSON.parse(result)""",true).size)
        assertEquals("",Rules.value(node,"""$.url@js:java.ajax(result)"""))
        assertEquals("",Rules.value(node,"""@native:{"select":"$.url","op":"execute"}"""))
        assertEquals("",Rules.value(node,"""@native:{"select":"$.url","op":"affix","prefix":"https://fixture.invalid/?token=","suffix":""}"""))
    }

    @Test fun boundedCaptureOfPublicLiteralData() {
        val source=Rules.root("""<script>publicImages.push("https://fixture.invalid/1.png");publicImages.push("https://fixture.invalid/2.png");</script>""")
        val legacy="""@js:var s=String(result);var re=/publicImages\.push\("([^"]+)"\)/g;var m;var out=[];while((m=re.exec(s))!==null){out.push(m[1]);}out;"""
        val canonical=compileNativeAlias(legacy)
        assertTrue(canonical.startsWith("@native:"))
        assertEquals(listOf("https://fixture.invalid/1.png","https://fixture.invalid/2.png"),Rules.values(source,canonical))
        assertTrue(Rules.values(source,canonical+"}").isEmpty())
        assertTrue(Rules.values(source,"""@native:{"select":"@raw","op":"capture","pattern":"(a+)+","group":1}""").isEmpty())
    }

    @Test fun legacyHeaderAndPostRemainConstrainedToPublicSearch() {
        val get=Provider(fixture+("ruleSearchUrl" to """@Header:{"Accept":"application/json"}/search?q=searchKey"""))
        assertTrue(get.usable)
        assertEquals("https://fixture.invalid/search?q=%E4%BA%91",get.query("云",1))
        val post=Provider(fixture+("ruleSearchUrl" to "/search@keyword=searchKey&page=searchPage"))
        assertTrue(post.usable)
        val req=searchRequest(post,"a&b",3)
        assertEquals("POST",req.method)
        assertEquals("keyword=a%26b&page=3",body(req))
        for(bad in listOf("/login@keyword=searchKey","/search@password=searchKey","https://else.invalid/search@keyword=searchKey")) {
            assertFalse(Provider(fixture+("ruleSearchUrl" to bad)).searchUsable)
        }
        assertFalse(post.copy(rules=post.rules+("ruleSearchMethod" to "GET")).searchUsable)
    }

    @Test fun legadoExplicitOptionsConvertButNeverLoginOrCredentials() {
        val request=mapOf("method" to "POST","body" to "keyword={{key}}&page={{page}}",
            "headers" to mapOf("Accept" to "application/json"))
        val source=mapOf("bookSourceName" to "声明式转换","bookSourceUrl" to "https://fixture.invalid",
            "bookSourceType" to 2,"searchUrl" to "/search,"+Gson().toJson(request),
            "ruleSearch" to mapOf("bookList" to "$.books","name" to "$.title","bookUrl" to "$.url"),
            "ruleToc" to mapOf("chapterList" to "$.chapters","chapterName" to "$.name","chapterUrl" to "$.url"),
            "ruleContent" to mapOf("content" to "$.pages"))
        val p=importSourceBatch(Gson().toJson(source)).accepted.single()
        assertTrue(p.usable)
        assertEquals("keyword=%E4%BA%91&page=2",body(searchRequest(p,"云",2)))
        val denied=source+("searchUrl" to "/search,"+Gson().toJson(request+("headers" to mapOf("Cookie" to "private=bad"))))
        assertTrue(importSourceBatch(Gson().toJson(denied)).accepted.isEmpty())
        val unknown=source+("searchUrl" to "/search,"+Gson().toJson(request+("webView" to true)))
        assertTrue(importSourceBatch(Gson().toJson(unknown)).accepted.isEmpty())
    }

    @Test fun legacyLiteralExclusionAndNodeIndex() {
        val json=Rules.root("""{"title":"Trailer preview"}""")
        val rule=compileNativeAlias("""$.title@js:/trailer/i.test(result) ? '' : result""")
        assertTrue(rule.startsWith("@native:"))
        assertEquals("",Rules.value(json,rule))
        assertEquals("Comic",Rules.value(Rules.root("""{"title":"Comic"}"""),rule))
        val html=Rules.root("""<select class="chapters"><option>choose</option><option>1</option><option>2</option></select>""")
        assertEquals(listOf("1","2"),Rules.values(html,"class.chapters@option!0",true).map{Rules.value(it,"text")})
        assertEquals(listOf("choose","1"),Rules.values(html,"class.chapters@option!-1",true).map{Rules.value(it,"text")})
    }

    @Test fun unsupportedCatalogueFetchIsNotCountedAsComplete() {
        val p=Provider(fixture+("ruleChapterUrl" to "@js:java.ajax('secret')"))
        assertTrue(p.searchUsable)
        assertFalse(p.catalogUsable)
        assertFalse(p.usable)
    }
}
