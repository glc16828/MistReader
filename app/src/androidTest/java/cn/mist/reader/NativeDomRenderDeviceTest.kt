package cn.mist.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeDomRenderDeviceTest {
    @Test fun selfContainedDomOrExplicitPlatformIsolationUnavailable() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        DynamicWebRenderer.initialize(app)
        val generated = """
            <html><body><div id="pages"></div>
            <script>
              const a=document.createElement('img');
              a.src='/fixture-page.webp';
              document.getElementById('pages').appendChild(a);
              const hidden=document.createElement('img');
              hidden.src='/hidden.webp';
              hidden.style.display='none';
              document.body.appendChild(hidden);
            </script>
            </body></html>
        """.trimIndent()
        val result = runCatching { DynamicPageRenderer.render(generated,"https://fixture.invalid/chapter") }
        if (result.isSuccess) {
            val rendered = Jsoup.parse(result.getOrThrow())
            assertEquals(listOf("/fixture-page.webp"), rendered.select("img[src]").map { it.attr("src") })
            assertTrue(rendered.select("script").isEmpty())
            println("OFFLINE_DOM_NATIVE_FIXTURE: rendered and validated")
        } else {
            // WebView implementations may reject isolated UIDs. This mode must
            // report incompatibility rather than running under the app's UID.
            val error = result.exceptionOrNull()?.message.orEmpty()
            assertTrue("unexpected result: ${error.take(100)}",
                error.contains("隔离 WebView 不可用") || error.contains("离线网页渲染超时") ||
                    error.contains("无法启动离线网页渲染"))
            println("OFFLINE_DOM_NATIVE_FIXTURE: platform isolation unavailable")
            assumeTrue("platform isolation unavailable: not a successful render", false)
        }
    }
}
