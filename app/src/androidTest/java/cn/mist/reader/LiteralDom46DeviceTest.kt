package cn.mist.reader

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs without a browser, account, network or assumptions/skips.
 * Exercises actual source import, native dispatcher capability, and the same
 * chapter extraction function called by Network.pages on Android.
 */
@RunWith(AndroidJUnit4::class)
class LiteralDom46DeviceTest {
    @Test fun nativeLiteralDomProjectionAndFailureOnAndroid() {
        val rules = mapOf(
            "bookSourceName" to "设备字面 DOM 合成测试",
            "bookSourceUrl" to "https://fixture.invalid",
            "bookSourceType" to "comic",
            "ruleSearchUrl" to "/search?q={{key}}",
            "ruleSearchList" to "$.books[*]",
            "ruleSearchName" to "$.title",
            "ruleSearchNoteUrl" to "$.url",
            "ruleChapterList" to "$.chapters[*]",
            "ruleContentUrl" to "$.url",
            "rulePageRender" to "literalDom",
            "ruleBookContent" to "@css:#reader img[src]@src",
        )
        val raw = Gson().toJson(mapOf("format" to "mist-source", "version" to 2, "rules" to rules))
        val result = importSourceBatch(raw)
        assertEquals(1, result.fullNative)
        val source = result.accepted.single()
        assertTrue(SourceCapability.PAGES in SourceRouter.capabilities(source))
        val chapter = """
            <html><body><main id="reader"></main>
            <script>
              const a = document.createElement('img'); a.src = '/one.webp';
              document.getElementById('reader').appendChild(a);
              const b = document.createElement('img'); b.setAttribute('src', '/two.jpg');
              document.getElementById('reader').appendChild(b);
            </script></body></html>
        """.trimIndent()
        val address = "https://fixture.invalid/chapter"
        checkLiteralDomResponse("text/html; charset=UTF-8", false, false)
        assertTrue(runCatching { checkLiteralDomResponse("text/html", true, false) }.isFailure)
        assertEquals(listOf("https://fixture.invalid/one.webp", "https://fixture.invalid/two.jpg"),
            selectLiteralDomPageValues(source, Rules.root(chapter), address))
        val tampered = chapter.replace("</script>", "fetch('/private');</script>")
        assertTrue(runCatching { selectLiteralDomPageValues(source, Rules.root(tampered), address) }.isFailure)
        val locked = chapter.replace("<main", "<p>本章节需要购买</p><main")
        assertTrue(runCatching { selectLiteralDomPageValues(source, Rules.root(locked), address) }.isFailure)
        assertFalse(source.copy(rules = source.rules + ("rulePageRender" to "dom")).readUsable)
    }
}
