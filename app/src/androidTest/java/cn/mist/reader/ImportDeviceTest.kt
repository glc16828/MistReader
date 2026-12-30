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
    private fun await(scenario: ActivityScenario<Main>, stage:String="", condition: (Library) -> Boolean) {
        val start=System.currentTimeMillis()
        val deadline = start + 45_000L
        var state = ""
        do {
            var ready = false
            scenario.onActivity {
                val lib=it.lib
                ready=condition(lib)
                if(stage.isNotBlank())state="ready=${lib.ready}; importing=${lib.importing}; phase=${lib.sourceImportPhase}; saving=${lib.sourcesSaving}; preview=${lib.previewSources.size}; providers=${lib.providers.size}"
            }
            if (ready) {
                if(stage.isNotBlank())println("848 source stage $stage: ${System.currentTimeMillis()-start} ms")
                return
            }
            Thread.sleep(100)
        } while (System.currentTimeMillis() < deadline)
        fail("等待图源保存或 Activity 重新加载超时 $stage $state")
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
            var oldSmart=true
            activity.onActivity{ oldSmart=it.lib.smartSourceValidation;it.lib.changeSmartSourceValidation(false) }
            try {
            activity.onActivity { host ->
                host.lib.go(Screen.Sources)
                val sourceFile = File(host.cacheDir, "provider-regression.json")
                sourceFile.writeText(Gson().toJson(listOf(fixture(name))))
                host.lib.importSource(Uri.fromFile(sourceFile))
            }
            await(activity) { !it.importing && !it.sourcesSaving && it.providers.any { p -> p.name == name } }
            activity.onActivity { host ->
                val imported=host.lib.providers.first { it.name == name }
                assertTrue(imported.usable)
                assertFalse(host.lib.testingSources)
                assertFalse(host.lib.sourceInfo.containsKey(imported.id))
                assertTrue(host.lib.providerFile.baseFile.isFile)
                assertTrue(host.lib.providerFile.readFully().isNotEmpty())
            }
            activity.recreate()
            await(activity) { it.ready && it.providers.any { p -> p.name == name } }
            activity.onActivity { host ->
                host.lib.go(Screen.Sources)
                assertTrue(host.lib.providers.first { it.name == name }.active)
                val id = host.lib.providers.first { it.name == name }.id
                host.lib.setSourceEnabled(setOf(id), false)
                assertFalse(host.lib.providers.first { it.id == id }.active)
                host.lib.setSourceEnabled(setOf(id), true)
                assertTrue(host.lib.providers.first { it.id == id }.active)
                // Remove only the disposable fixture, never erase an existing library.
                host.lib.persistSources(host.lib.providers.filterNot { it.name == name })
            }
            await(activity) { !it.sourcesSaving && it.providers.none { p -> p.name == name } }
            }finally{ activity.onActivity{it.lib.changeSmartSourceValidation(oldSmart)} }
        }
    }
    @Test
    fun largeProviderPackPersistsAfterRecreation() {
        val prefix = "大包回归-" + System.currentTimeMillis() + "-"
        ActivityScenario.launch(Main::class.java).use { activity ->
            await(activity) { it.ready }
            var oldSmart=true
            activity.onActivity{ oldSmart=it.lib.smartSourceValidation;it.lib.changeSmartSourceValidation(false) }
            try {
            // 848 synthetic records, similar to the large import size, with no live sources.
            val data = (0 until 848).map { i ->
                fixture(prefix + i) + ("sourceRemark" to "本地测试".repeat(300))
            }
            activity.onActivity { host ->
                host.lib.go(Screen.Sources)
                val input = File(host.cacheDir, "large-provider-regression.json")
                input.writeText(Gson().toJson(data))
                host.lib.prepareSourceImport(Uri.fromFile(input))
            }
            await(activity,"preview") { !it.importing && it.previewSources.size == 848 }
            activity.onActivity { it.lib.confirmSourceImport() }
            await(activity,"save") { !it.importing && !it.sourcesSaving && it.providers.count { p -> p.name.startsWith(prefix) } == 848 }
            activity.onActivity { host ->
                assertFalse(host.lib.testingSources)
                assertTrue(host.lib.providers.filter { it.name.startsWith(prefix) }.none{it.id in host.lib.sourceInfo})
            }
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            activity.recreate()
            await(activity,"recreate") { it.ready && it.providers.count { p -> p.name.startsWith(prefix) } == 848 }
            activity.onActivity { host ->
                host.lib.go(Screen.Sources)
                val group = host.lib.providers.filter { it.name.startsWith(prefix) }
                assertEquals(848, group.count { it.active })
                val ids = group.map { it.id }.toSet()
                host.lib.setSourceEnabled(ids, false)
                assertTrue(host.lib.providers.filter { it.id in ids }.none { it.active })
                host.lib.setSourceEnabled(ids, true)
                assertTrue(host.lib.providers.filter { it.id in ids }.all { it.active })
                host.lib.setSourceEnabled(ids, false)
                host.lib.persistSources(host.lib.providers.filterNot { it.name.startsWith(prefix) })
            }
            await(activity,"cleanup") { !it.sourcesSaving && it.providers.none { p -> p.name.startsWith(prefix) } }
            }finally{ activity.onActivity{it.lib.changeSmartSourceValidation(oldSmart)} }
        }
    }

    @Test
    fun androidDns64AndMixedAddressCompatibility() {
        fun ip(s:String) = java.net.InetAddress.getByName(s)
        val translated = ip("64:ff9b::2ba1:dac2")
        val local = ip("64:ff9b::c0a8:101")
        val public6 = ip("2606:4700::6810:b470")
        assertTrue(publicAddress(translated))
        assertFalse(publicAddress(local))
        assertEquals(listOf(translated,public6),approvedDnsAddresses(listOf(local,translated,public6)))
        val carrierPrefix=ip("64:ff9b:1:abcd::").address.copyOfRange(0,12)
        assertTrue(publicAddress(ip("64:ff9b:1:abcd::2ba1:dac2"),carrierPrefix))
        assertFalse(publicAddress(ip("64:ff9b:1:abcd::c0a8:101"),carrierPrefix))
    }

    @Test
    fun readerBrightnessSupportsManualAndSystemOnly() {
        ActivityScenario.launch(Main::class.java).use { activity ->
            await(activity) { it.ready }
            activity.onActivity { host ->
                host.lib.screen = Screen.Reader
                host.lib.light = 2
                host.lib.manual = 0.42f
            }
            await(activity) { kotlin.math.abs(it.host.window.attributes.screenBrightness - 0.42f) < 0.01f }
            activity.onActivity { it.lib.manual = 0.76f }
            await(activity) { kotlin.math.abs(it.host.window.attributes.screenBrightness - 0.76f) < 0.01f }
            activity.onActivity { it.lib.light = 1 }
            await(activity) { it.host.window.attributes.screenBrightness == -1f }
            activity.onActivity {
                it.lib.light = 2
                it.lib.manual = 0.65f
            }
            await(activity) { kotlin.math.abs(it.host.window.attributes.screenBrightness - 0.65f) < 0.01f }
            activity.onActivity { it.lib.screen = Screen.Home }
            await(activity) { it.host.window.attributes.screenBrightness == -1f }
        }
    }

    @Test
    fun readingKeepsRealStatusBarWhileHidingNavigation() {
        ActivityScenario.launch(Main::class.java).use { activity ->
            await(activity) { it.ready }
            await(activity) { lib -> lib.host.window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.statusBars())==true }
            var navBefore=false
            activity.onActivity { host ->
                navBefore=host.window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.navigationBars())==true
                host.lib.open(stories.first())
            }
            await(activity) { it.screen==Screen.Detail && !it.busy && it.chapters.isNotEmpty() }
            activity.onActivity{ it.lib.read(0) }
            await(activity) { it.screen==Screen.Reader && it.pages.isNotEmpty() && !it.busy }
            await(activity) { lib ->
                val insets = lib.host.window.decorView.rootWindowInsets
                insets != null && insets.isVisible(android.view.WindowInsets.Type.statusBars()) &&
                    !insets.isVisible(android.view.WindowInsets.Type.navigationBars())
            }
            activity.onActivity { it.lib.back() }
            await(activity) { it.screen==Screen.Detail }
            activity.onActivity { it.lib.back() }
            await(activity) { it.screen==Screen.Home }
            // The platform owns the navigation handle, so don't demand that an
            // emulator with a hidden initial navigation bar suddenly paint one.
            await(activity) { lib ->
                val window=lib.host.window
                val insets=window.decorView.rootWindowInsets
                insets!=null && insets.isVisible(android.view.WindowInsets.Type.statusBars()) &&
                  window.insetsController?.systemBarsBehavior==android.view.WindowInsetsController.BEHAVIOR_DEFAULT &&
                  (!navBefore||insets.isVisible(android.view.WindowInsets.Type.navigationBars()))
            }
        }
    }

    @Test
    fun favoriteResumeReturnsDirectlyToShelfAndHome() {
        val book = stories.first().copy(id = "history-device-regression-" + System.currentTimeMillis(), title = "本地历史回归", local = true)
        ActivityScenario.launch(Main::class.java).use { activity ->
            await(activity) { it.ready }
            repeat(2) {
                activity.onActivity { host ->
                    host.lib.go(Screen.Home)
                    host.lib.history = (listOf(Spot(book, Chapter("全一话"), 0, book.pages!!.size)) +
                        host.lib.history.filterNot { it.book.id == book.id })
                    host.lib.shelf=(listOf(book)+host.lib.shelf).distinctBy{it.id}
                    host.lib.go(Screen.Shelf)
                    host.lib.openFavorite(book)
                }
                await(activity) { it.screen == Screen.Reader && !it.busy && it.pages.isNotEmpty() }
                activity.onActivity { host ->
                    host.lib.light = 2
                    host.lib.manual = .46f
                }
                await(activity) { kotlin.math.abs(it.host.window.attributes.screenBrightness - .46f) < .01f }
                activity.onActivity { it.lib.back() }
                await(activity) { it.screen == Screen.Shelf && it.host.window.attributes.screenBrightness == -1f }
                activity.onActivity { it.lib.back() }
                await(activity) { it.screen == Screen.Home && it.host.window.decorView.isAttachedToWindow }
            }
            activity.onActivity { host ->
                host.lib.shelf=host.lib.shelf.filterNot{it.id==book.id}
                host.lib.history = host.lib.history.filterNot { it.book.id == book.id }
                host.lib.flushHistory()
            }
        }
    }

}
