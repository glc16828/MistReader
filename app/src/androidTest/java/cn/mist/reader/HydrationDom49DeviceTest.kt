package cn.mist.reader

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android/JVM parser entry point used by Network.pages; synthetic data
 * only. No need for internet, account, browser or external fixture setup. */
@RunWith(AndroidJUnit4::class)
class HydrationDom49DeviceTest {
    private val origin = "https://fixture.invalid"
    private val data = """{"chapter":[{"isFree":true,"totalPages":2,"images":[{"url":"/one.webp"},{"url":"/two.jpg"}]}]}"""
    private val rules = mapOf(
        "bookSourceName" to "设备公开 JSON 装载合成测试",
        "bookSourceUrl" to origin,
        "bookSourceType" to "comic",
        "ruleSearchUrl" to "/search?q={{key}}",
        "ruleSearchList" to "$.books[*]",
        "ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters[*]",
        "ruleChapterName" to "$.name",
        "ruleContentUrl" to "$.url",
        "rulePageRender" to HYDRATION_DOM_MODE,
        // Match the actual unique fixed assignment even without a script id.
        "ruleHydrationBinding" to "window.__CHAPTER_DATA__",
        "ruleHydrationArray" to "$['chapter'][0].images",
        "ruleBookContent" to "$.url"
    )
    private val page = """<html><body><script>window.__CHAPTER_DATA__=$data;</script><div id="app"></div><script src="/bundle.js"></script></body></html>"""

    @Test fun importExportAndExactHydrationPathOnAndroid() {
        val raw = Gson().toJson(mapOf("format" to "mist-source", "version" to 2, "rules" to rules))
        val imported = importSourceBatch(raw)
        assertEquals(1, imported.fullNative)
        val p = imported.accepted.single()
        assertTrue(p.readUnsupportedReason.orEmpty(), p.readUsable)
        assertTrue(SourceCapability.PAGES in SourceRouter.capabilities(p))
        assertTrue(isPublicDomProjection(p))
        val result = selectLiteralDomPageValues(p, Rules.root(page), "$origin/chapter")
        assertEquals(listOf("$origin/one.webp", "$origin/two.jpg"),result)
        val restored = importSourceBatch(exportNativeSourcePack(listOf(p))).accepted.single()
        assertEquals(p.remoteIdentity,restored.remoteIdentity)
        assertEquals(result, selectLiteralDomPageValues(restored, Rules.root(page), "$origin/chapter"))
    }

    @Test fun lockedPartialOrAmbiguousHydrationRejectedOnAndroid() {
        val p = Provider(rules,true)
        val invalidPages = listOf(
            page.replace("\"isFree\":true", "\"isFree\":true,\"requiresLogin\":true"),
            page.replace("\"isFree\":true", "\"isFree\":false,\"isFree\":true"),
            page.replace("\"totalPages\":2", "\"totalPages\":3"),
            page.replace("\"url\":\"/two.jpg\"", "\"other\":null"),
            page.replace("/two.jpg", "https://elsewhere.invalid/two.jpg"),
            page.replace(";</script>", ";fetch('/other');</script>"),
            page.replace("</body>", "<script>window.__CHAPTER_DATA__=$data;</script></body>")
        )
        invalidPages.forEach { html ->
            assertTrue(runCatching { selectLiteralDomPageValues(p, Rules.root(html), "$origin/chapter") }.isFailure)
        }
        assertFalse(p.copy(rules = rules + ("rulePageRender" to "dom")).readUsable)
    }
}
