package cn.mist.reader

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class HydrationDom49Test {
    private val host = "https://fixture.invalid"
    private val chapter = "$host/episode/one"
    private val state =
        """{"chapter":{"access":"free","isVip":false,"requiresLogin":false,"pageCount":2,"pages":[{"image":"/art/1.webp"},{"image":"/art/2.jpg"}]}}"""

    private fun provider(extra: Map<String, String> = emptyMap()) = Provider(mapOf(
        "bookSourceName" to "公开装载测试",
        "bookSourceUrl" to host,
        "bookSourceType" to "comic",
        "ruleSearchUrl" to "/search?q={{key}}",
        "ruleSearchList" to "$.works[*]",
        "ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters[*]",
        "ruleChapterName" to "$.title",
        "ruleContentUrl" to "$.url",
        "rulePageRender" to HYDRATION_DOM_MODE,
        "ruleHydrationScript" to "reader-state",
        "ruleHydrationArray" to "$.chapter.pages",
        "ruleBookContent" to "$.image"
    ) + extra, true)

    private fun page(payload: String = state, type: String = "application/json", extra: String = "") =
        """<html><head><script id="reader-state" type="$type">$payload</script><script src="/public.js"></script></head><body><div id="app"></div>$extra</body></html>"""

    private fun refs(html: String = page(), p: Provider = provider(), address: String = chapter) =
        selectLiteralDomPageValues(p, Rules.root(html), address)

    private fun reject(html: String = page(), p: Provider = provider(), address: String = chapter) {
        val failure = runCatching { refs(html, p, address) }.exceptionOrNull()
        assertNotNull("Incomplete or access-limited input accepted", failure)
        assertTrue(failure?.message.orEmpty().isNotBlank())
    }

    @Test fun typedHydrationUsesNativeImportAndWholeArrayProjection() {
        val envelope = Gson().toJson(mapOf("format" to "mist-source", "version" to 2, "rules" to provider().rules))
        val report = importSourceBatch(envelope)
        assertEquals(1, report.fullNative)
        val imported = report.accepted.single()
        assertTrue(imported.readUnsupportedReason.orEmpty(), imported.readUsable)
        assertTrue(SourceCapability.PAGES in SourceRouter.capabilities(imported))
        assertTrue(isPublicDomProjection(imported))
        assertFalse(isLiteralDom(imported))
        assertEquals(listOf("$host/art/1.webp", "$host/art/2.jpg"), refs(p = imported))
        val exported = importSourceBatch(exportNativeSourcePack(listOf(imported))).accepted.single()
        assertEquals(imported.remoteIdentity, exported.remoteIdentity)
        assertTrue(exported.readUsable)
        assertEquals(refs(p = imported), refs(p = exported))
    }

    @Test fun exactAssignmentIsDataNotScriptExecution() {
        val bound = provider(mapOf("ruleHydrationBinding" to "window.__CHAPTER_DATA__"))
        assertTrue(bound.readUnsupportedReason.orEmpty(), bound.readUsable)
        val envelope = Gson().toJson(mapOf("format" to "mist-source", "version" to 2, "rules" to bound.rules))
        val imported = importSourceBatch(envelope).accepted.single()
        assertEquals(listOf("$host/art/1.webp", "$host/art/2.jpg"),
            refs(page("window.__CHAPTER_DATA__ = $state;", "text/javascript"), imported))
        val tests = listOf(
            "window.__CHAPTER_DATA__ = $state; fetch('/protected');",
            "window.__CHAPTER_DATA__=JSON.parse('data');",
            "/*prefix*/window.__CHAPTER_DATA__=$state;",
            "window.__CHAPTER_DATA__=$state",
            "window.__CHAPTER_DATA__=$state;/*suffix*/",
            "window['__CHAPTER_DATA__']=$state;",
            "window.__OTHER__=$state;",
            "window.__CHAPTER_DATA__=$state + other;",
            "window.__CHAPTER_DATA__=;",
            "window.__CHAPTER_DATA__=$state;;"
        )
        tests.forEach { reject(page(it,"application/javascript"), bound) }
        reject(page("window.__CHAPTER_DATA__ = $state;", "application/javascript"))
        reject(page("window.__CHAPTER_DATA__ = $state;", "application/json"), bound)
    }

    @Test fun bindingWithoutIdMustBeUniqueCompleteAssignment() {
        val bound = provider(mapOf("ruleHydrationScript" to "", "ruleHydrationBinding" to "window.__CHAPTER_DATA__"))
        assertTrue(bound.readUnsupportedReason.orEmpty(), bound.readUsable)
        val text = page("window.__CHAPTER_DATA__=$state;", "text/javascript").replace("id=\"reader-state\" ", "")
        assertEquals(listOf("$host/art/1.webp", "$host/art/2.jpg"), refs(text,bound))
        reject(text.replace("</body>", "<script>window.__CHAPTER_DATA__=$state;</script></body>"),bound)
        reject(text.replace("window.__CHAPTER_DATA__=", "function hydrate(){window.__CHAPTER_DATA__=").replace(";</script>", ";}</script>"),bound)
        assertFalse(provider(mapOf("ruleHydrationScript" to "")).readUsable)
    }

    @Test fun directPathResolvesNestedArrayAndStringItemsWithoutLoss() {
        val payload = """{"entries":[{"data":{"isFree":true,"pages":["/one.webp","/two.webp"]}}]}"""
        val p = provider(mapOf("ruleHydrationArray" to "$.entries[0]['data'][\"pages\"]", "ruleBookContent" to "$"))
        assertTrue(p.readUnsupportedReason.orEmpty(), p.readUsable)
        assertEquals(listOf("$host/one.webp","$host/two.webp"), refs(page(payload),p))
        val mut = payload.replace("/two.webp", "/one.webp")
        reject(page(mut),p)
        reject(page(payload.replace("\"/two.webp\"", "null")),p)
        reject(page(payload.replace("\"/two.webp\"", "7")),p)
    }

    @Test fun rulesMustDeclareOneConcretePathAndNoSensitiveBinding() {
        for (path in listOf("$.chapter.pages[*]", "$..pages", "$.chapter.pages[?(@.ok)]",
            "$.chapter.pages[0,1]", "$.chapter.pages[0]", "$['token'].pages", "$.chapter['bad\"]")) {
            assertFalse("unexpected accepted: $path", provider(mapOf("ruleHydrationArray" to path)).readUsable)
        }
        assertFalse(provider(mapOf("ruleBookContent" to "$.image||$.other")).readUsable)
        assertFalse(provider(mapOf("ruleBookContent" to "$.header@header:Referer=/")).readUsable)
        assertFalse(provider(mapOf("ruleHydrationBinding" to "window.accessToken")).readUsable)
        assertFalse(provider(mapOf("ruleHydrationBinding" to "window.x;window.y")).readUsable)
        assertFalse(provider(mapOf("ruleHydrationScript" to "#reader-state")).readUsable)
        assertFalse(provider(mapOf("rulePageRender" to LITERAL_DOM_MODE)).readUsable)
        assertFalse(provider(mapOf("rulePageRender" to "dom")).readUsable)
        assertFalse(provider(mapOf("ruleContentNextUrl" to "$.next")).readUsable)
        assertFalse(provider(mapOf("bookSourceUrl" to "http://fixture.invalid")).readUsable)
    }

    @Test fun accessStateMustBeExplicitFreeAtTheArrayOwner() {
        reject(page(state.replace("\"access\":\"free\",","")))
        reject(page(state.replace("\"access\":\"free\"", "\"access\":\"paid\"")))
        reject(page(state.replace("\"access\":\"free\"", "\"readable\":true")))
        reject(page(state.replace("\"isVip\":false", "\"isVip\":true")))
        reject(page(state.replace("\"requiresLogin\":false", "\"requiresLogin\":true")))
        reject(page(state.replace("\"isVip\":false", "\"isVip\":\"false\"")))
        reject(page(state.replace("\"isVip\":false", "\"isVip\":false,\"is_vip\":true")))
        reject(page(state.replace("\"isVip\":false", "\"isVip\":true,\"isVip\":false")))
        reject(page(state.replace("\"access\":\"free\"", "\"access\":\"free\",\"token\":\"ignored-token\"")))
        reject(page(state.replace("\"image\":\"/art/2.jpg\"", "\"image\":\"/art/2.jpg\",\"locked\":true")))
        reject(page(state.replace("\"pageCount\":2", "\"pageCount\":2,\"notice\":\"本章节需要购买\"")))
        reject(page(state.replace("\"pageCount\":2", "\"pageCount\":3")))
        reject(page(state.replace("\"pageCount\":2", "\"pageCount\":\"2\"")))
        reject(page(state.replace("\"access\":\"free\",","").replace("{\"chapter\"", "{\"isFree\":true,\"chapter\"")))
        reject(page(state.replace("{\"chapter\"", "{\"access\":\"login\",\"chapter\"")))
        reject(page(extra="<p>本章节需要购买</p>"))
        reject(page(extra="<p>本章节需要登录</p>"))
        reject(page(extra="<p>本章仅供试读</p>"))
    }

    @Test fun refusesExternalReferencesAmbiguousOrHiddenPayload() {
        reject(page(extra="<script id='reader-state' type='application/json'>{}</script>"))
        reject(page(extra="<div id='reader-state'></div>"))
        reject(page().replace("id=\"reader-state\"", "id=\"reader-state\" hidden"))
        reject(page().replace("id=\"reader-state\"", "id=\"reader-state\" src='/other.json'"))
        reject(page().replace("<head>", "<head><base href='https://other.invalid'>"))
        reject(page().replace("<head>", "<head><meta http-equiv='refresh' content='0; url=https://other.invalid'>"))
        reject(page(extra="<iframe src='https://other.invalid'></iframe>"))
        reject(page(state.replace("/art/2.jpg", "https://other.invalid/art/2.jpg")))
        reject(page(state.replace("/art/2.jpg", "http://fixture.invalid/art/2.jpg")))
        reject(page(state.replace("/art/2.jpg", "/art/2.jpg?sig=test")))
        reject(page(state.replace("/art/2.jpg", "data:image/png;base64,text")))
        reject(page(state.replace("/art/2.jpg", "/art/file")))
        reject(address = "$chapter?access=1")
        reject(address = "https://other.invalid/episode/one")
    }

    @Test fun strictBoundsNoPartialArraysAndCancellation() {
        reject(page(state.replace("\"image\":\"/art/2.jpg\"", "\"missing\":true")))
        reject(page(state.replace("\"image\":\"/art/2.jpg\"", "\"image\":[\"/1.jpg\",\"/2.jpg\"]")))
        reject(page(state.replace("\"pageCount\":2,", "\"pageCount\":2,/*comment*/")))
        reject(page(state.dropLast(1) + ",}"))
        val many = (0..96).joinToString(",") { "\"/art/${it}.webp\"" }
        reject(page("""{"chapter":{"access":"free","pages":[$many]}}"""),provider(mapOf("ruleBookContent" to "$")))
        reject(page(state.replace("\"pageCount\":2,", "\"pageCount\":2,\"padding\":\""+"a".repeat(97_000)+"\",")))
        reject(page(state.replace("\"pageCount\":2,", "\"pageCount\":2,\"padding\":"+"[".repeat(35)+"1"+"]".repeat(35)+",")))
        Thread.currentThread().interrupt()
        try {
            refs()
            fail("Interrupted hydration succeeded")
        } catch (_: CancellationException) {
            assertTrue(Thread.currentThread().isInterrupted)
        } finally { Thread.interrupted() }
    }
}
