package cn.mist.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import java.io.FileOutputStream
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class RulesTest {
    @Test
    fun unlimitedProviders() {
        val all =
            (1..120).map { i ->
                val map = Provider.keys.associateWith { "a" }.toMutableMap()
                map["bookSourceName"] = "测试$i"
                map["bookSourceUrl"] = "https://test.invalid"
                map["ruleSearchUrl"] = "/search?q={{searchKey}}&p={{searchPage}}"
                Provider(map, true)
            }
        val joined = merge(all, parseSources(gson.toJson(all.map { it.rules })))
        assertEquals(120, joined.count { it.active })
        assertEquals("https://test.invalid/search?q=%E4%BA%91&p=2", joined.first().query("云", 2))
        assertFalse(merge(emptyList(), all).first().active)
        assertFalse(
            all.first().copy(rules = all.first().rules + ("ruleBookContent" to "@js:foo")).usable
        )
    }

    @Test
    fun selectors() {
        val n = Rules.root("<ul id='books'><li><a href='/one'>第一话</a></li></ul>")
        val li = Rules.values(n, "@css:#books li", true).single()
        assertEquals("第一话", Rules.value(li, "a@text"))
        assertEquals("/one", Rules.value(li, "//a/@href"))
        assertEquals(
            "A",
            Rules.value(Rules.root("""{"books":[{"name":"A"}]}"""), "$['books'][0].name"),
        )
        assertTrue(luxLevel(0f) > 0f && luxLevel(8f) < luxLevel(400f) && luxLevel(50000f) <= 1f)
        assertTrue(natural("p2") < natural("p10"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeTest {
    @get:Rule val ui = createAndroidComposeRule<Main>()

    private fun shot(name: String) {
        ui.waitForIdle()
        ui.runOnIdle {
            val view = ui.activity.window.decorView
            val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(b))
            File("build/preview").mkdirs()
            FileOutputStream("build/preview/$name.png").use {
                b.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test
    fun read() {
        ui.waitUntil(12000) { ui.activity.lib.ready }
        ui.onAllNodesWithText("首页").assertCountEquals(2)
        ui.onNodeWithContentDescription("图源").performClick()
        ui.onNodeWithText("链接导入").assertExists()
        ui.runOnIdle { ui.activity.lib.back() }
        ui.onNodeWithText("设置").performClick()
        ui.onNodeWithText("沉浸全屏").assertExists()
        ui.onNodeWithText("深色模式").performClick()
        ui.runOnIdle { assertTrue(ui.activity.lib.dark) }
        shot("settings")
        ui.onNodeWithText("深色模式").performClick()
        ui.runOnIdle { ui.activity.lib.back() }
        shot("home")
        ui.onNodeWithText("鲸落云端").performClick()
        ui.onNodeWithText("开始阅读").assertExists()
        shot("detail")
        ui.onNodeWithText("开始阅读").performClick()
        ui.waitUntil(5000) { ui.activity.lib.pages.size == 4 }
        ui.onNodeWithContentDescription("书签").performClick()
        ui.runOnIdle { assertEquals(1, ui.activity.lib.marks.size) }
        shot("reader")
        ui.onNodeWithText("单页").performClick()
        ui.onNodeWithText("下一页").performClick()
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(1, ui.activity.lib.pos)
            ui.activity.lib.back()
            ui.activity.lib.back()
        }
        ui.runOnIdle {
            assertEquals(Screen.Home, ui.activity.lib.screen)
            ui.activity.lib.back()
            assertTrue(ui.activity.lib.lastBack > 0)
        }
    }
}
