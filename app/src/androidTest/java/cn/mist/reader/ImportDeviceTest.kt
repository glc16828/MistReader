package cn.mist.reader

import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportDeviceTest {
    private fun await(scenario: ActivityScenario<Main>, condition: (Library) -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000L
        do {
            var ready = false
            scenario.onActivity { ready = condition(it.lib) }
            if (ready) return
            Thread.sleep(100)
        } while (System.currentTimeMillis() < deadline)
        fail("等待图源保存或 Activity 重新加载超时")
    }

    private fun fixture(name: String): Map<String, String> = mapOf(
        "bookSourceName" to name,
        "bookSourceUrl" to "https://test.invalid",
        "ruleSearchUrl" to "/search?q={{searchKey}}&p={{searchPage}}",
        "ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title",
        "ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "li",
        "ruleChapterName" to "a@text",
        "ruleContentUrl" to "a@href",
        "ruleBookContent" to "img@src",
    )

    @Test
    fun androidRegexEngineAndProviderPersistence() {
        val name = "设备回归测试-" + System.currentTimeMillis()
        val provider = Provider(fixture(name))
        // These calls execute Android's real regex engine instead of OpenJDK/Robolectric.
        assertTrue(provider.usable)
        assertEquals("https://test.invalid/search?q=%E4%BA%91&p=2", provider.query("云", 2))
        assertEquals("/read?id=123", Rules.value(Rules.root("""{"id":"123"}"""), "/read?id={\$.id}"))
        ActivityScenario.launch(Main::class.java).use { activity ->
            await(activity) { it.ready }
            activity.onActivity { host ->
                host.lib.go(Screen.Sources)
                val sourceFile = File(host.cacheDir, "provider-regression.json")
                sourceFile.writeText(Gson().toJson(listOf(fixture(name))))
                host.lib.importSource(Uri.fromFile(sourceFile))
            }
            await(activity) { !it.importing && it.providers.any { p -> p.name == name } }
            activity.onActivity { host ->
                assertTrue(host.lib.providers.first { it.name == name }.usable)
                assertTrue(host.lib.providerFile.baseFile.isFile)
                assertTrue(host.lib.providerFile.readFully().isNotEmpty())
            }
            activity.recreate()
            await(activity) { it.ready && it.providers.any { p -> p.name == name } }
            activity.onActivity { host ->
                host.lib.go(Screen.Sources)
                assertFalse(host.lib.providers.first { it.name == name }.active)
                // Remove only the disposable fixture, never erase an existing library.
                host.lib.persistSources(host.lib.providers.filterNot { it.name == name })
            }
            await(activity) { it.providers.none { p -> p.name == name } }
        }
    }
}
