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
    fun managementNavigationUsesOneScreen() {
        assertTrue(usesDirectManagementNavigation(Screen.Settings,Screen.Sources))
        assertTrue(usesDirectManagementNavigation(Screen.Sources,Screen.Settings))
        assertFalse(usesDirectManagementNavigation(Screen.Home,Screen.Reader))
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
    fun sourceManagementShowsImmediateBulkState() {
        ui.waitUntil(12000) { ui.activity.lib.ready }
        val valid = Provider(mapOf(
            "bookSourceName" to "界面检测测试",
            "bookSourceUrl" to "https://test.invalid",
            "ruleSearchUrl" to "/search?q={{searchKey}}",
            "ruleSearchList" to "li", "ruleSearchName" to "a@text", "ruleSearchNoteUrl" to "a@href",
            "ruleChapterList" to "li", "ruleChapterName" to "a@text", "ruleContentUrl" to "a@href",
            "ruleBookContent" to "img@src"),true)
        val invalid = valid.copy(rules=valid.rules+("bookSourceName" to "失败图源测试")+("ruleBookContent" to "@js:foo"))
        ui.runOnIdle {
            ui.activity.lib.persistSources(listOf(valid,invalid))
            ui.activity.lib.go(Screen.Sources)
        }
        ui.waitUntil(12000){ui.activity.lib.sourceReasons.size==2 && !ui.activity.lib.sourcesSaving}
        ui.onNodeWithText("已选 1 个图源").assertDoesNotExist()
        ui.onNodeWithText("原生规则待适配",substring=true).assertExists()
        ui.onNodeWithContentDescription("图源管理菜单").performClick()
        ui.onNodeWithText("选择全部图源").assertExists().performClick()
        ui.onNodeWithText("已选 2 个图源").assertExists()
        ui.onNodeWithContentDescription("退出选择").performClick()
        // Static native incompatibility is not a confirmed network failure; long-press to select.
        ui.onNodeWithText("界面检测测试").performTouchInput { longClick() }
        ui.onNodeWithText("已选 1 个图源").assertExists()
        ui.onNodeWithText("失败图源测试").performClick()
        ui.onNodeWithText("已选 2 个图源").assertExists()
        ui.onNodeWithText("停用所选").performClick()
        ui.runOnIdle { assertFalse(ui.activity.lib.providers.first{it.id==valid.id}.active) }
        // Long-press a normal source again if batch action cleared selection.
        if (ui.onAllNodesWithText("启用所选").fetchSemanticsNodes().isEmpty()) {
            ui.onNodeWithText("界面检测测试").performTouchInput { longClick() }
            ui.onNodeWithText("失败图源测试").performClick()
        }
        ui.onNodeWithText("启用所选").performClick()
        ui.runOnIdle {
            assertTrue(ui.activity.lib.providers.first{it.id==valid.id}.active)
            assertFalse(ui.activity.lib.providers.first{it.id==invalid.id}.active)
        }
        if (ui.onAllNodesWithText("删除所选").fetchSemanticsNodes().isEmpty()) {
            ui.onNodeWithText("界面检测测试").performTouchInput { longClick() }
            ui.onNodeWithText("失败图源测试").performClick()
        }
        ui.onNodeWithText("删除所选").performClick()
        ui.onNodeWithText("删除 2 个图源？").assertExists()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { assertEquals(2,ui.activity.lib.providers.size) }
        shot("sources")
        ui.runOnIdle { ui.activity.lib.go(Screen.Discover) }
        ui.onNodeWithText("图源网站").assertExists()
        ui.onNodeWithText("失败图源测试").assertExists()
        ui.onNodeWithText("失败图源测试").performClick()
        ui.runOnIdle {
            val intent=org.robolectric.Shadows.shadowOf(ui.activity).nextStartedActivity
            assertEquals(android.content.Intent.ACTION_VIEW,intent.action)
            assertEquals("https://test.invalid/",intent.data.toString().let{if(it.endsWith("/"))it else "$it/"})
        }
        shot("discover")
        ui.runOnIdle { ui.activity.lib.persistSources(emptyList()) }
        ui.waitUntil(12000){!ui.activity.lib.sourcesSaving}
    }

    @Test
    fun collectionCoverLongPressRemovalKeepsHistory() {
        ui.waitUntil(12000) { ui.activity.lib.ready }
        val book = stories.first().copy(id="test-collection",title="收藏封面测试",local=true)
        ui.runOnIdle {
            ui.activity.lib.shelf=listOf(book)
            ui.activity.lib.history=listOf(Spot(book,Chapter("全一话"),0,4))
            ui.activity.lib.go(Screen.Shelf)
        }
        ui.onNodeWithContentDescription(book.title).performTouchInput { longClick() }
        ui.onNodeWithText("移出收藏？").assertExists()
        ui.onNodeWithText("移出收藏",substring=false).performClick()
        ui.runOnIdle {
            assertTrue(ui.activity.lib.shelf.none{it.id==book.id})
            assertTrue(ui.activity.lib.history.any{it.book.id==book.id})
        }
        shot("collection")
    }

    @Test
    fun read() {
        ui.waitUntil(12000) { ui.activity.lib.ready }
        ui.onNodeWithText("鲸落云端").assertDoesNotExist()
        ui.onAllNodesWithText("推荐").assertCountEquals(2)
        ui.onNodeWithText("发现").performClick()
        ui.runOnIdle { assertEquals(Screen.Discover,ui.activity.lib.screen); ui.activity.lib.back() }
        ui.onNodeWithContentDescription("图源").performClick()
        ui.onNodeWithContentDescription("导入图源").performClick()
        ui.onNodeWithText("链接导入").assertExists()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.runOnIdle { ui.activity.lib.back() }
        ui.onNodeWithText("设置").performClick()
        ui.onNodeWithText("属于你的雾漫").assertDoesNotExist()
        ui.onNodeWithText("阅读设置").performClick()
        ui.onNodeWithText("沉浸全屏").assertExists()
        ui.onNodeWithText("自动感光").assertDoesNotExist()
        ui.onNodeWithText("阅读预设").assertDoesNotExist()
        ui.onNodeWithContentDescription("返回设置").performClick()
        shot("settings")
        ui.onNodeWithText("外观与动效").performClick()
        ui.onNodeWithText("深色",substring=false).performClick()
        ui.runOnIdle { assertTrue(ui.activity.lib.dark) }
        shot("appearance-dark")
        ui.onNodeWithText("浅色",substring=false).performClick()
        ui.onNodeWithText("杏茶").performClick()
        ui.runOnIdle { assertEquals(4, ui.activity.appearance.palette) }
        ui.onNodeWithText("墨黑").performClick()
        ui.runOnIdle {
            assertEquals(7, ui.activity.appearance.palette)
            assertFalse(ui.activity.lib.dark)
            assertEquals(androidx.compose.ui.graphics.Color(0xff242424), ui.activity.appearance.primary(false))
        }
        ui.onNodeWithText("暖雾").performClick()
        ui.onNodeWithContentDescription("返回设置").performClick()
        // Direct settings → sources → settings should return without popping to Home.
        repeat(2) {
            ui.onNodeWithText("图源管理").performClick()
            ui.runOnIdle { assertEquals(Screen.Sources,ui.activity.lib.screen) }
            ui.onNodeWithContentDescription("返回").performClick()
            ui.onNodeWithText("图源管理").assertExists()
            ui.runOnIdle { assertEquals(Screen.Settings,ui.activity.lib.screen) }
        }
        ui.onNodeWithText("关于雾漫").performClick()
        ui.onNodeWithText("检查更新").assertExists()
        ui.onNodeWithText("项目地址").assertExists()
        ui.onNodeWithContentDescription("返回设置").performClick()
        ui.runOnIdle { ui.activity.lib.back() }
        shot("home")
        // Built-in artwork is a local test fixture, no longer presented on recommendation home.
        ui.runOnIdle { ui.activity.lib.open(stories.first { it.title == "鲸落云端" }) }
        ui.onNodeWithText("开始阅读").assertExists()
        shot("detail")
        ui.onNodeWithText("开始阅读").performClick()
        ui.waitUntil(5000) { ui.activity.lib.pages.size == 4 }
        ui.onNodeWithContentDescription("换源").assertExists()
        ui.onNodeWithContentDescription("刷新").assertExists()
        ui.onNodeWithContentDescription("阅读进度").assertExists()
        ui.onNodeWithContentDescription("书签").assertDoesNotExist()
        // Bookmark retention no longer depends on top bar placement.
        ui.runOnIdle { ui.activity.lib.mark(); assertEquals(1,ui.activity.lib.marks.size) }
        shot("reader")
        ui.onNodeWithText("章节").performClick()
        ui.onNodeWithText("章节列表 ·",substring=true).assertExists()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.runOnIdle{assertEquals(Screen.Reader,ui.activity.lib.screen)}
        ui.onNodeWithText("单页").performClick()
        ui.onNodeWithText("下一页").performClick()
        ui.waitForIdle()
        ui.runOnIdle { assertEquals(1, ui.activity.lib.pos) }
        ui.onNodeWithContentDescription("刷新").performClick()
        ui.waitUntil(5000) { !ui.activity.lib.busy && ui.activity.lib.pages.size == 4 }
        ui.runOnIdle { assertEquals(1, ui.activity.lib.pos) }
        ui.onNodeWithContentDescription("阅读进度").performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(2f) }
        ui.waitUntil(5000) { ui.activity.lib.pos == 2 }
        ui.runOnIdle {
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
