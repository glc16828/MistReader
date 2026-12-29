package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test
import org.jsoup.Jsoup

class DynamicPageRendererTest {
    private val chapter = "https://fixture.invalid/chapter"

    @Test fun offlineDocumentUsesStrictCspAndDoesNotDeleteOriginalPolicy() {
        val html = """<html><head><meta http-equiv="Content-Security-Policy" content="script-src 'none'">
            <meta http-equiv="refresh" content="0;url=https://other.invalid/">
            <base href="https://other.invalid/"></head><body><iframe src="https://other.invalid/"></iframe></body></html>"""
        val parsed = Jsoup.parse(DynamicPageRenderer.offlineDocument(html))
        assertEquals(2, parsed.select("meta[http-equiv=Content-Security-Policy]").size)
        assertTrue(parsed.selectFirst("meta[http-equiv=Content-Security-Policy]")!!.attr("content").contains("connect-src 'none'"))
        assertFalse(parsed.selectFirst("meta[http-equiv=Content-Security-Policy]")!!.attr("content").contains("unsafe-eval"))
        assertTrue(parsed.select("base,iframe,meta[http-equiv=refresh]").isEmpty())
    }

    @Test fun publicInputRejectsDependenciesPackedScriptsAndRestrictions() {
        val unavailable = listOf(
            """<html><script src="/external.js"></script></html>""",
            """<html><script type="module">console.log(1)</script></html>""",
            """<html><script>!function(p,a,c,k,e,d){}</script></html>""",
            """<html><body>禁止任何形式的下載</body></html>"""
        )
        unavailable.forEach { assertTrue(runCatching { DynamicPageRenderer.checkInput(it, chapter) }.isFailure) }
        assertTrue(runCatching { DynamicPageRenderer.checkInput("<html></html>", "https://fixture.invalid/chapter?token=x") }.isFailure)
        assertTrue(runCatching { DynamicPageRenderer.checkInput("<html></html>", "http://127.0.0.1/chapter") }.isFailure)
        DynamicPageRenderer.checkInput("<html><script>document.body.innerHTML='ok'</script></html>",chapter)
    }

    @Test fun safeSnapshotExcludesSensitiveAndNonVisibleState() {
        val html = """<body><div id="pages"><img src="/a.webp" onerror="malicious()" data-token="secret">
            <img src="https://cdn.invalid/b.jpg?signature=x"><img src="http://127.0.0.1/c.jpg">
            <script>private data</script><div hidden><img src="/hidden.jpg"></div>
            <a href="/next" title="Next">next</a><input value="token"><button>需要授权阅读</button></div></body>"""
        val snapshot = Jsoup.parse(DynamicPageRenderer.safeSnapshot(html, chapter))
        assertEquals(listOf("/a.webp"), snapshot.select("img[src]").map { it.attr("src") })
        assertEquals("/next", snapshot.selectFirst("a")!!.attr("href"))
        assertTrue(snapshot.select("script,[onerror],[data-token],[hidden],input").isEmpty())
        assertFalse(snapshot.text().contains("private data"))
        assertEquals("需要授权阅读", snapshot.selectFirst("button")!!.text())
    }
}
