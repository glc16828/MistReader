package cn.mist.reader

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class LiteralDom46Test {
    private val origin = "https://fixture.invalid"
    private val chapter = "$origin/chapter"
    private val program = """
        const first = document.createElement('img');
        first.src = '/one.webp';
        first.className = 'picture-page';
        document.getElementById('pages').appendChild(first);
        let second = document.createElement("img");
        second.setAttribute("src", "/two.jpg");
        second.setAttribute("class", "picture-page");
        second.setAttribute("width", "900");
        document.getElementById('pages').appendChild(second);
    """.trimIndent()

    private fun provider(extra: Map<String, String> = emptyMap()) = Provider(
        mapOf(
            "bookSourceName" to "字面 DOM 合成测试",
            "bookSourceUrl" to origin,
            "bookSourceType" to "comic",
            "ruleSearchUrl" to "/search?q={{key}}",
            "ruleSearchList" to "$.works[*]",
            "ruleSearchName" to "$.title",
            "ruleSearchNoteUrl" to "$.url",
            "ruleChapterList" to "$.chapters[*]",
            "ruleContentUrl" to "$.url",
            "rulePageRender" to LITERAL_DOM_MODE,
            "ruleBookContent" to "@css:#pages img.picture-page[src]@src",
        ) + extra, true
    )

    private fun html(script: String = program, target: String = """<div id="pages"></div>""") =
        "<html><body>$target<script>$script</script></body></html>"

    private fun refs(input: String = html(), p: Provider = provider(), address: String = chapter): List<Any> =
        selectLiteralDomPageValues(p, Rules.root(input), address, emptyMap())

    private fun rejected(input: String = html(), p: Provider = provider(), address: String = chapter) {
        try {
            refs(input, p, address)
            fail("Unsafe/incomplete page was accepted")
        } catch (expected: Exception) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }
    }

    @Test fun originalNativeImportAndReaderSelectionUseInertProjection() {
        val source = provider()
        val envelope = Gson().toJson(mapOf("format" to "mist-source", "version" to 2, "rules" to source.rules))
        val report = importSourceBatch(envelope)
        assertEquals(1, report.fullNative)
        val imported = report.accepted.single()
        assertTrue(imported.readUsable)
        assertEquals(listOf("$origin/one.webp", "$origin/two.jpg"), refs(p = imported))
        assertTrue(SourceCapability.PAGES in SourceRouter.capabilities(imported))
    }

    @Test fun arbitraryStatementsAndControlFlowFailTheWholeDocument() {
        rejected(html(program + "\nfetch('/private');"))
        rejected(html("if (isMember) {$program}"))
        rejected(html("const x = document.createElement('img'); x.src = '/a.webp' + token; document.getElementById('pages').appendChild(x);"))
        rejected(html(program + "\nfirst.src = '/different.webp';"))
        rejected(html(program + "\nconst third = document.createElement('img'); third.src = '/third.webp';"))
        rejected(html(program + "\n<script src='external.js'>"))
        rejected(html("/* ignored text cannot be skipped */\n" + program))
    }

    @Test fun visibilityExternalDependenciesAndPartialSelectorsAreNotGuessed() {
        rejected(html(target = """<div id="pages" hidden></div>"""))
        rejected(html(target = """<section aria-hidden="true"><div id="pages"></div></section>"""))
        rejected(html(target = """<div id="pages" style="display:none"></div>"""))
        rejected(html(target = """<div id="pages"><img src="/existing.webp"></div>"""))
        rejected(html(target = """<div id="pages"></div><div id="pages"></div>"""))
        rejected("<script>$program</script><div id='pages'></div>")
        rejected(html().replace("<body>", "<head><link rel='stylesheet' href='style.css'></head><body>"))
        rejected(html().replace("</body>", "<script src='/script.js'></script></body>"))
        rejected(html().replace("<body>", "<body onload='other()'>"))
        rejected(p = provider(mapOf("ruleBookContent" to "@css:#pages img:first-child@src")))
        rejected(p = provider(mapOf("ruleBookContent" to "https://fixture.invalid/not-a-projected.webp")))
        rejected(html(target = """<details><div id="pages"></div></details>"""))
    }

    @Test fun restrictedPagesAndNetworkLikeReferencesFailClosed() {
        rejected(html(target = """<p>本章节需要购买</p><div id="pages"></div>"""))
        rejected(html(target = """<p>本章节需要登录</p><div id="pages"></div>"""))
        rejected(html(target = """<p>禁止下载本章节</p><div id="pages"></div>"""))
        rejected(html(target = """<p>Verify you are human</p><div id="pages"></div>"""))
        rejected(html(program.replace("/one.webp", "https://other.invalid/one.webp")))
        rejected(html(program.replace("/one.webp", "http://fixture.invalid/one.webp")))
        rejected(html(program.replace("/one.webp", "file:///one.webp")))
        rejected(html(program.replace("/one.webp", "https://fixture.invalid/one.webp?sig=secret")))
        rejected(html(program.replace("/one.webp", "/non-image")))
        rejected(address = "$chapter?chapter=1")
        rejected(address = "https://other.invalid/chapter")
    }

    @Test fun generalBrowserAndCombinedRequestModesRemainUnsupported() {
        for (value in listOf("dom", "js", "webview", "literalDOM")) {
            assertFalse(provider(mapOf("rulePageRender" to value)).readUsable)
        }
        assertFalse(provider(mapOf("bookSourceUrl" to "http://fixture.invalid")).readUsable)
        for (field in listOf("ruleImageResolve", "ruleContentNextUrl", "ruleContentRequestSteps", "ruleContentPaging")) {
            assertFalse(provider(mapOf(field to "img@src")).readUsable)
        }
        assertTrue(provider(mapOf("rulePageRender" to "")).readUsable)
    }

    @Test fun responsePoliciesAreNotInterpretedAsVisibleDom() {
        checkLiteralDomResponse("text/html; charset=UTF-8", false, false)
        checkLiteralDomResponse("application/xhtml+xml", false, false)
        assertTrue(runCatching { checkLiteralDomResponse("text/html", true, false) }.isFailure)
        assertTrue(runCatching { checkLiteralDomResponse("text/html", false, true) }.isFailure)
        assertTrue(runCatching { checkLiteralDomResponse("application/json", false, false) }.isFailure)
        assertTrue(runCatching { checkLiteralDomResponse("text/html", false, false, "attachment; filename=page.html") }.isFailure)
        assertTrue(runCatching { checkLiteralDomResponse(null, false, false) }.isFailure)
    }

    @Test fun sizeAndStatementBudgetsAndCancellation() {
        rejected(html(target = "<div id='pages'></div><p>" + "x".repeat(160_100) + "</p>"))
        rejected(html(target = "<div>".repeat(100)+"<div id='pages'></div>"+"</div>".repeat(100)))
        val oversized = (1..97).joinToString("\n") { i ->
            "const image$i = document.createElement('img'); image$i.src = '/$i.webp'; document.getElementById('pages').appendChild(image$i);"
        }
        rejected(html(oversized))
        Thread.currentThread().interrupt()
        try {
            refs()
            fail("Cancelled projection succeeded")
        } catch (expected: java.util.concurrent.CancellationException) {
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
