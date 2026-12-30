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
    @Test fun native50ExplicitDictionaryProjection() {
        val response=Rules.root("""{"catalog":{"c1":{"title":"示例","url":"/one"}}}""")
        val rule="""@pipe:{"select":"$.catalog","steps":[{"op":"entries"}]}"""
        val row=Rules.values(response,rule,true).single()
        assertEquals("c1",Rules.value(row,"$.key"))
        assertEquals("/one",Rules.value(row,"$.value.url"))
    }

    @Test fun native49CompoundSelectorAndPipelineFixture() {
        val root=Rules.root("""{"rows":[{"label":"A","visible":true,"rank":1},{"label":"B","visible":false,"rank":3}]}""")
        assertEquals("A",Rules.value(root,"$.rows[?(@.visible == true && @.rank >= 1)].label"))
    }

    @Test fun nativePipelineLiteralData() {
        val parsed=Rules.root("""<script id="state">window.PUBLIC={"pages":["/a","/b"]};</script>""")
        val rule="""@pipe:{"select":"@css:script#state","steps":[{"op":"scriptData"},{"op":"decodeJson","mode":"assignment","name":"window.PUBLIC"},{"op":"select","rule":"$.pages[*]","mode":"values"}]}"""
        assertEquals(listOf("/a","/b"),Rules.values(parsed,rule))
    }

    @Test fun unresolvedTemplateUrlIsNotNavigable() {
        assertEquals("",absolute("https://fixture.invalid","/comic/{{name}}"))
    }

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
        assertEquals(listOf(Screen.Home,Screen.Shelf,Screen.Sources,Screen.Settings),rootTabs)
        assertFalse(Screen.Discover in rootTabs)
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
        val invalid = valid.copy(rules=valid.rules+("bookSourceName" to "失败图源测试")+("ruleSearchName" to "@js:foo")+("ruleBookContent" to "@js:foo"))
        ui.runOnIdle {
            ui.activity.lib.persistSources(listOf(valid,invalid))
            ui.activity.lib.go(Screen.Sources)
        }
        ui.waitUntil(12000){ui.activity.lib.sourceReasons.size==2 && !ui.activity.lib.sourcesSaving}
        ui.onNodeWithText("已选 1/2").assertDoesNotExist()
        ui.onNodeWithContentDescription("原生规则待适配",useUnmergedTree=true).assertExists()
        ui.onNodeWithTag("source-search").assertDoesNotExist()
        ui.onNodeWithTag("source-list").performTouchInput { swipeDown() }
        ui.onNodeWithTag("source-search").assertExists()
        ui.onNodeWithTag("source-search").performClick().performTextInput("失败图源")
        ui.onNodeWithText("界面检测测试").assertDoesNotExist()
        ui.onNodeWithContentDescription("收起搜索").performClick()
        ui.onNodeWithTag("source-search").assertDoesNotExist()
        ui.onNodeWithText("界面检测测试").performTouchInput { longClick() }
        ui.onNodeWithText("已选 1/2").assertExists()
        ui.onNodeWithText("全选",substring=false).performClick()
        ui.onNodeWithText("已选 2/2").assertExists()
        ui.onNodeWithText("取消全选").assertExists()
        ui.onNodeWithText("更多",substring=false).performClick()
        ui.onNodeWithText("校验所选",substring=false).performClick()
        ui.onNodeWithText("校验 2 个图源").assertExists()
        ui.onNodeWithText("漫画名称（选填）").assertExists()
        ui.onNodeWithText("取消",substring=false).performClick()
        ui.onNodeWithText("已选 2/2").assertExists()
        ui.runOnIdle { assertFalse(ui.activity.lib.testingSources) }
        ui.onNodeWithText("更多",substring=false).performClick()
        ui.onNodeWithText("停用所选",substring=false).performClick()
        ui.runOnIdle { assertFalse(ui.activity.lib.providers.first{it.id==valid.id}.active) }
        ui.waitUntil(12000){!ui.activity.lib.sourcesSaving}
        ui.onNodeWithText("更多",substring=false).performClick()
        ui.onNodeWithText("启用所选",substring=false).performClick()
        ui.runOnIdle {
            assertTrue(ui.activity.lib.providers.first{it.id==valid.id}.active)
            assertFalse(ui.activity.lib.providers.first{it.id==invalid.id}.active)
        }
        ui.waitUntil(12000){!ui.activity.lib.sourcesSaving}
        ui.onNodeWithText("删除").performClick()
        ui.onNodeWithText("删除 2 个图源？").assertExists()
        ui.onNodeWithTag("panel-surface").assertIsDisplayed()
        ui.onNodeWithContentDescription("关闭窗口").assertDoesNotExist()
        ui.onNodeWithText("取消").performClick()
        ui.runOnIdle { assertEquals(2,ui.activity.lib.providers.size) }
        ui.onNodeWithContentDescription("退出选择").performClick()
        shot("sources")
        ui.onNodeWithText("失败图源测试").performClick()
        ui.onNodeWithText("打开原网站").assertDoesNotExist()
        ui.runOnIdle { assertNull(org.robolectric.Shadows.shadowOf(ui.activity).nextStartedActivity) }
        ui.runOnIdle { assertEquals(Screen.SourceBrowse,ui.activity.lib.screen) }
        ui.onNodeWithContentDescription("图源诊断").performClick()
        ui.onNodeWithText("导出诊断").assertExists()
        ui.onNodeWithText("刷新诊断").assertExists()
        ui.onNodeWithText("制源调试器").assertDoesNotExist()
        ui.onNodeWithContentDescription("关闭窗口").performClick()
        // Advanced rule debugging remains available under deliberate rule editing,
        // not in the compact user-facing diagnostics menu.
        ui.onNodeWithContentDescription("更多").performClick()
        ui.onNodeWithText("编辑图源").performClick()
        ui.onNodeWithTag("panel-surface").assertIsDisplayed()
        ui.onNodeWithText("编辑原生规则").performScrollTo().performClick()
        ui.onNodeWithTag("source-rule-editor").assertIsDisplayed()
        ui.onNodeWithTag("panel-surface").assertDoesNotExist()
        ui.onNodeWithText("制源调试器").assertExists().performScrollTo().performClick()
        ui.onNodeWithText("开始分步调试").assertExists()
        ui.onNodeWithText("搜索",substring=false).assertExists()
        ui.onNodeWithText("画页",substring=false).assertExists()
        ui.onNodeWithText("推荐",substring=false).assertExists()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.runOnIdle { assertEquals(Screen.Sources,ui.activity.lib.screen) }
        ui.runOnIdle { ui.activity.lib.persistSources(emptyList()) }
        ui.waitUntil(12000){!ui.activity.lib.sourcesSaving}
    }

    @Test
    fun incompatibleSavedSourceIsNotAutoDeletedAndCanBeSelectedManually() {
        ui.waitUntil(12000){ui.activity.lib.ready}
        val invalid=Provider(mapOf(
            "bookSourceName" to "确认失败样本","bookSourceUrl" to "https://failed.invalid",
            "ruleSearchName" to "@js:foo"),true)
        val pending=Provider(mapOf(
            "bookSourceName" to "未校验样本","bookSourceUrl" to "https://pending.invalid",
            "ruleSearchUrl" to "/search?q={{searchKey}}",
            "ruleSearchList" to "li","ruleSearchName" to "a@text","ruleSearchNoteUrl" to "a@href"),true)
        ui.runOnIdle {
            val lib=ui.activity.lib
            lib.persistSources(listOf(invalid,pending))
            lib.go(Screen.Sources)
        }
        ui.waitUntil(12000){!ui.activity.lib.sourcesSaving && ui.activity.lib.sourceReasons.size==2}
        ui.runOnIdle {
            val lib=ui.activity.lib
            lib.testSources(listOf(invalid),"测试漫画")
        }
        ui.waitUntil(12000){!ui.activity.lib.testingSources && ui.activity.lib.sourceInfo[invalid.id]?.status=="原生待适配"}
        ui.runOnIdle { assertTrue(ui.activity.lib.failedSourceIds.isEmpty()) }
        ui.onNodeWithText("1 个确认失败").assertDoesNotExist()
        ui.onNodeWithText("确认失败样本").performTouchInput { longClick() }
        ui.onNodeWithText("删除",substring=false).performClick()
        ui.onNodeWithText("删除 1 个图源？").assertExists()
        ui.onNodeWithText("确认删除").performClick()
        ui.waitUntil(12000){!ui.activity.lib.sourcesSaving}
        ui.runOnIdle { assertEquals(listOf(pending.id),ui.activity.lib.providers.map{it.id}) }
    }

    @Test
    fun importPreviewRejectsRetiredPluginsWithoutPersisting() {
        ui.waitUntil(12000){ui.activity.lib.ready}
        val media=mapOf(
            "bookSourceName" to "插件界面测试",
            "bookSourceUrl" to "https://test.invalid",
            "ruleSearchUrl" to "/search?q={{searchKey}}",
            "ruleSearchList" to "li", "ruleSearchName" to "a@text", "ruleSearchNoteUrl" to "a@href"
        )
        val plugin=mapOf("format" to "mistplugin","apiVersion" to 1,"id" to "test.ui",
            "version" to "1.0.0","capabilities" to listOf("search"),"rules" to media)
        ui.runOnIdle {
            val lib=ui.activity.lib
            lib.go(Screen.Sources)
            val file=File(ui.activity.cacheDir,"retired-plugin-preview.json")
            file.writeText(gson.toJson(listOf(plugin)))
            lib.prepareSourceImport(android.net.Uri.fromFile(file))
        }
        ui.waitUntil(12000){ui.activity.lib.previewImportReport!=null}
        ui.runOnIdle{
            assertTrue(ui.activity.lib.previewImportReport!!.accepted.isEmpty())
            assertTrue(ui.activity.lib.providers.none{it.name=="插件界面测试"})
        }
        ui.onNodeWithText("保存",substring=false).assertIsNotEnabled()
        ui.onNodeWithText("取消",substring=false).performClick()
        ui.runOnIdle{assertNull(ui.activity.lib.previewImportReport)}
    }

    @Test
    fun collectionCoverLongPressDeletionKeepsLatestProgressAndRemovesOwnedCache() {
        ui.waitUntil(12000) { ui.activity.lib.ready }
        val book = Book("test-collection","收藏封面测试",sid="fixture-source",url="https://fixture.invalid/work")
        ui.runOnIdle {
            val l=ui.activity.lib
            l.shelf=listOf(book)
            l.history=listOf(Spot(book,Chapter("全一话"),0,4))
            val folder=java.util.UUID.randomUUID().toString()
            File(l.files,folder).mkdirs()
            File(l.files,folder+"/0").writeText("fixture")
            l.saved=listOf(Saved(book,Chapter("全一话"),folder,1,7,0))
            ui.activity.lib.go(Screen.Shelf)
        }
        ui.onNodeWithText(book.title).assertExists()
        ui.onNodeWithContentDescription(book.title).performTouchInput { longClick() }
        ui.onNodeWithText("已选 1 部漫画").assertExists()
        ui.onNodeWithContentDescription("已选择").assertExists()
        ui.onNodeWithText("更多",substring=false).performClick()
        ui.onNodeWithText("更换封面").assertExists()
        ui.onNodeWithText("作品详情").assertExists()
        ui.onNodeWithContentDescription("关闭快捷菜单").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("删除",substring=false).performClick()
        ui.onNodeWithText("删除 1 部收藏？").assertExists()
        ui.onNodeWithText("确认删除").performClick()
        ui.runOnIdle {
            assertTrue(ui.activity.lib.shelf.none{it.id==book.id})
            assertTrue(ui.activity.lib.history.any{it.book.id==book.id})
            assertTrue(ui.activity.lib.saved.none{sameOwnedBook(it.book,book)})
        }
        shot("collection")
    }

    @Test
    fun read() {
        ui.waitUntil(12000) { ui.activity.lib.ready }
        ui.onNodeWithText("鲸落云端").assertDoesNotExist()
        ui.onAllNodesWithText("推荐").assertCountEquals(2)
        ui.onNodeWithText("图源").performClick()
        ui.runOnIdle { assertEquals(Screen.Sources,ui.activity.lib.screen) }
        ui.onNodeWithContentDescription("导入图源").performClick()
        ui.onNodeWithText("链接导入").assertExists().performClick()
        ui.onNodeWithText("链接导入").assertExists()
        ui.onNodeWithContentDescription("关闭窗口").performClick()
        ui.runOnIdle { ui.activity.lib.back() }
        ui.onNodeWithText("设置").performClick()
        ui.onNodeWithText("属于你的雾漫").assertDoesNotExist()
        // A compact navigation root: six entries, source preferences separated from reader controls.
        listOf("外观设置","阅读设置","图源设置","存储空间","备份恢复","关于雾漫").forEach{
            ui.onNodeWithText(it,substring=false).assertExists()
        }
        ui.onNodeWithText("图源与诊断").assertDoesNotExist()
        ui.onNodeWithText("图源管理").assertDoesNotExist()
        ui.onNodeWithText("主题模式").assertDoesNotExist()
        ui.onNodeWithText("触感反馈").assertDoesNotExist()
        ui.onNodeWithText("阅读方式").assertDoesNotExist()
        ui.onNodeWithText("阅读亮度").assertDoesNotExist()
        shot("settings")
        ui.runOnIdle {
            assertEquals(1,ui.activity.appearance.theme)
            assertFalse(ui.activity.appearance.pureBlack)
            assertEquals(PaletteCover,ui.activity.appearance.palette)
            assertTrue(ui.activity.lib.touch)
            assertFalse(ui.activity.lib.reduceMotionPreference)
            assertFalse(ui.activity.lib.resumeOnStartup)
            assertTrue(ui.activity.lib.remindFavorite)
            assertFalse(ui.activity.lib.readerAlwaysOn)
            assertFalse(ui.activity.lib.incognito)
            assertTrue(ui.activity.lib.readerShowStatusBar)
            assertFalse(ui.activity.lib.readerAutoCrop)
            assertFalse(ui.activity.lib.readerShowBottomInfo)
            assertFalse(ui.activity.lib.readerVolumePaging)
        }
        ui.onNodeWithText("外观设置").performClick()
        ui.onNodeWithText("触感反馈").assertExists()
        ui.onNodeWithText("减弱动态效果").assertExists()
        ui.onNodeWithText("主题模式").performClick()
        ui.onAllNodesWithText("深色",substring=false).onLast().performClick()
        ui.runOnIdle { assertTrue(ui.activity.lib.dark) }
        ui.onNodeWithText("纯黑背景").performClick()
        ui.runOnIdle {
            assertTrue(ui.activity.appearance.pureBlack)
            assertEquals(androidx.compose.ui.graphics.Color.Black,ui.activity.appearance.pageBackground(true))
        }
        shot("appearance-dark")
        ui.onNodeWithText("主题模式").performClick()
        ui.onAllNodesWithText("浅色",substring=false).onLast().performClick()
        ui.onNodeWithText("主题色").performClick()
        ui.onNodeWithText("自定义颜色").assertDoesNotExist()
        ui.onAllNodesWithText("封面取色").onLast().performClick()
        ui.runOnIdle { assertEquals(PaletteCover, ui.activity.appearance.palette) }
        ui.onNodeWithText("主题色").performClick()
        ui.onAllNodesWithText("简约黑白",substring=false).onLast().performClick()
        ui.runOnIdle {
            assertEquals(PaletteDefault, ui.activity.appearance.palette)
            assertFalse(ui.activity.lib.dark)
            assertTrue(ui.activity.appearance.pureBlack)
            assertEquals(androidx.compose.ui.graphics.Color(0xfff8f8f8),ui.activity.appearance.pageBackground(false))
            assertEquals(androidx.compose.ui.graphics.Color(0xff242424), ui.activity.appearance.primary(false))
        }
        ui.onNodeWithContentDescription("返回设置").performClick()
        ui.onNodeWithText("阅读设置").performClick()
        ui.onNodeWithText("阅读习惯",substring=false).assertExists()
        ui.onNodeWithText("阅读显示",substring=false).assertExists()
        ui.onNodeWithText("阅读辅助",substring=false).assertExists()
        ui.onNodeWithText("智能去白边").assertExists()
        ui.onNodeWithText("阅读方式").assertExists()
        ui.onNodeWithText("阅读背景").assertExists()
        ui.onNodeWithText("屏幕方向").assertExists()
        ui.onNodeWithText("智能校验").assertDoesNotExist()
        ui.onNodeWithText("智能换源").assertDoesNotExist()
        ui.onNodeWithText("不保存历史").assertDoesNotExist()
        ui.onNodeWithText("阅读亮度").assertDoesNotExist()
        ui.onNodeWithContentDescription("返回设置").performClick()
        ui.onNodeWithText("图源设置").performClick()
        ui.onNodeWithText("智能校验").assertExists()
        ui.onNodeWithText("智能换源").assertExists()
        ui.runOnIdle {
            assertTrue(ui.activity.lib.smartSourceValidation)
            assertTrue(ui.activity.lib.readerSmartSwitch)
        }
        ui.onNodeWithContentDescription("返回设置").performClick()
        repeat(2) {
            ui.onNodeWithText("图源").performClick()
            ui.runOnIdle { assertEquals(Screen.Sources,ui.activity.lib.screen);ui.activity.lib.back() }
            ui.runOnIdle { assertEquals(Screen.Home,ui.activity.lib.screen) }
            ui.onNodeWithText("设置").performClick()
            ui.onNodeWithText("外观设置").assertExists()
            ui.onNodeWithText("主题模式").assertDoesNotExist()
        }
        ui.onNodeWithText("关于雾漫").performClick()
        ui.onNodeWithText("雾漫",substring=false).assertExists()
        ui.onNodeWithText("检查更新").assertIsEnabled()
        ui.onNodeWithText("项目地址").assertExists()
        ui.onNodeWithText("开源许可").assertExists()
        ui.onNodeWithText("导出诊断报告").assertExists()
        ui.onNodeWithContentDescription("返回设置").performClick()
        ui.runOnIdle { ui.activity.lib.back() }
        shot("home")
        // Built-in artwork is a local test fixture, no longer presented on recommendation home.
        ui.runOnIdle { ui.activity.lib.changeReadingPreference("remindFavorite",false);ui.activity.lib.open(stories.first { it.title == "鲸落云端" }) }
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
        // Four compact buttons; quick controls are collapsed initially and mutually exclusive.
        ui.onNodeWithContentDescription("阅读亮度").assertDoesNotExist()
        ui.onNodeWithContentDescription("屏幕").performClick()
        ui.onNodeWithContentDescription("阅读亮度").assertIsNotEnabled()
        ui.onNodeWithContentDescription("亮度跟随系统，点击手动调节").performClick()
        ui.onNodeWithContentDescription("阅读亮度").assertIsEnabled()
        ui.onNodeWithContentDescription("手动亮度，点击跟随系统").performClick()
        ui.onNodeWithContentDescription("阅读亮度").assertIsNotEnabled()
        ui.onNodeWithContentDescription("画面").performClick()
        ui.onNodeWithContentDescription("阅读亮度").assertDoesNotExist()
        ui.onNodeWithText("阅读方式").assertExists()
        ui.onNodeWithContentDescription("画面").performClick()
        ui.onNodeWithText("阅读方式").assertDoesNotExist()
        ui.onNodeWithContentDescription("画页导航").performClick()
        ui.onNodeWithText("画页导航").assertExists()
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.onNodeWithText("方式").assertDoesNotExist()
        ui.onNodeWithText("背景").assertDoesNotExist()
        ui.onNodeWithContentDescription("缓存").assertExists()
        // Settings opens the shared global reading settings directly.
        ui.onNodeWithContentDescription("设置").performClick()
        ui.onNodeWithText("阅读设置").assertExists()
        ui.onNodeWithText("屏幕方向").performScrollTo().performClick()
        ui.onNodeWithText("固定竖屏").assertExists()
        ui.onNodeWithText("固定横屏").assertExists()
        ui.onAllNodesWithText("跟随系统",substring=false).onLast().performClick()
        ui.runOnIdle { assertEquals(0,readerState(ui.activity.lib).profile.orientation) }
        ui.onNodeWithText("保持屏幕常亮").assertExists()
        ui.runOnIdle { ui.activity.lib.changeReadingPreference("readerAlwaysOn",true) }
        ui.waitForIdle()
        ui.runOnIdle { assertTrue(ui.activity.lib.readerAlwaysOn) }
        ui.runOnIdle { ui.activity.lib.changeReadingPreference("readerAlwaysOn",false) }
        ui.onNodeWithText("阅读方式").performScrollTo().performClick()
        ui.onAllNodesWithText("左→右翻页",substring=false).onLast().performClick()
        ui.waitForIdle()
        ui.runOnIdle { assertEquals(1,readerState(ui.activity.lib).profile.mode) }
        ui.onNodeWithContentDescription("关闭").performClick()
        ui.onNodeWithText("上一页").assertDoesNotExist()
        ui.onNodeWithText("下一页").assertDoesNotExist()
        ui.onNodeWithContentDescription("阅读进度").performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(1f) }
        ui.waitUntil(5000) { ui.activity.lib.pos == 1 }
        ui.onNodeWithContentDescription("画面").performClick()
        ui.onNodeWithText("上下滚动").performClick()
        ui.waitForIdle()
        ui.runOnIdle { assertEquals(0,readerState(ui.activity.lib).profile.mode); assertEquals(1,ui.activity.lib.pos) }
        ui.onNodeWithText("左→右翻页").performClick()
        ui.waitForIdle()
        ui.runOnIdle { assertEquals(1,readerState(ui.activity.lib).profile.mode); assertEquals(1,ui.activity.lib.pos) }
        ui.onNodeWithText("纯黑").performClick()
        ui.runOnIdle { assertEquals(0,readerState(ui.activity.lib).profile.background) }
        ui.onNodeWithText("纯白").performClick()
        ui.runOnIdle { assertEquals(1,readerState(ui.activity.lib).profile.background) }
        ui.onNodeWithText("自动").performClick()
        ui.runOnIdle { assertEquals(2,readerState(ui.activity.lib).profile.background) }
        ui.onNodeWithContentDescription("画面").performClick()
        ui.onNodeWithText("阅读背景").assertDoesNotExist()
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
    @Test
    fun automaticChapterKeepsHiddenReaderControls() {
        ui.waitUntil(12000){ui.activity.lib.ready}
        val book=stories.first { it.title == "鲸落云端" }.copy(id="reader-chrome-local-45",local=true)
        ui.runOnIdle {
            val lib=ui.activity.lib
            lib.changeReadingPreference("remindFavorite",false)
            lib.open(book)
        }
        ui.onNodeWithText("开始阅读").performClick()
        ui.waitUntil(12000){ val lib=ui.activity.lib; lib.screen==Screen.Reader&&!lib.busy&&lib.pages.size==4 }
        ui.runOnIdle {
            val lib=ui.activity.lib
            lib.chapters=listOf(lib.chapters.first(),Chapter("下一话测试"))
            changeReaderProfile(lib){it.copy(mode=1)}
        }
        ui.onNodeWithContentDescription("阅读进度").performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.SetProgress){it(3f)}
        ui.waitUntil(5000){ui.activity.lib.pos==3}
        ui.onRoot().performTouchInput { click(center) }
        ui.waitForIdle()
        ui.onNodeWithContentDescription("设置").assertDoesNotExist()
        // The local fixture may be wider than the viewport if rotated: exercise the exact
        // chapter request used by the automatic end-swipe path, with the chrome already hidden.
        ui.runOnIdle { ui.activity.lib.read(1) }
        ui.waitUntil(12000){val lib=ui.activity.lib;lib.part==1&&!lib.busy&&lib.pages.size==4}
        ui.onNodeWithContentDescription("设置").assertDoesNotExist()
        ui.onRoot().performTouchInput { click(center) }
        ui.waitForIdle()
        ui.onNodeWithContentDescription("设置").assertExists()
    }

    @Test
    fun favoriteReaderBackRestoresOnlyShelfAndHome() {
        ui.waitUntil(12000){ui.activity.lib.ready}
        val book=stories.first().copy(id="history-handoff-35",title="历史返回测试",local=true)
        ui.runOnIdle {
            val lib=ui.activity.lib
            lib.history=listOf(Spot(book,Chapter("全一话"),1,4))
            lib.shelf=listOf(book)
            lib.go(Screen.Shelf)
        }
        ui.onAllNodesWithText("收藏").assertCountEquals(2)
        ui.onNodeWithText(book.title).performClick()
        ui.waitUntil(12000){
            val lib=ui.activity.lib
            lib.screen==Screen.Reader&&!lib.busy&&lib.pages.isNotEmpty()
        }
        ui.onNodeWithContentDescription("阅读进度").assertExists()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onAllNodesWithText("收藏").assertCountEquals(2)
        ui.onNodeWithText(book.title).assertExists()
        ui.onNodeWithContentDescription("阅读进度").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(Screen.Shelf,ui.activity.lib.screen)
            ui.activity.onBackPressedDispatcher.onBackPressed()
        }
        ui.onAllNodesWithText("推荐").assertCountEquals(2)
        ui.onNodeWithText("历史").assertDoesNotExist()
        ui.runOnIdle { assertEquals(Screen.Home,ui.activity.lib.screen) }
    }

    @Test
    fun dockCollapsesAndReversesFromUserScroll() {
        ui.waitUntil(12000){ui.activity.lib.ready}
        val books=(0..27).map{i->stories.first().copy(id="dock-35-$i",title="滑动测试 $i",local=true)}
        ui.runOnIdle {
            val lib=ui.activity.lib
            lib.shelf=books
            lib.history=listOf(Spot(books.first(),Chapter("全一话"),1,4))
            ui.activity.appearance.selectCompact(true)
            ui.activity.appearance.selectMergedSearch(false)
            lib.go(Screen.Shelf)
        }
        ui.onNodeWithText("图源").assertExists()
        ui.onRoot().performTouchInput {
            swipe(start=androidx.compose.ui.geometry.Offset(visibleSize.width*.5f,visibleSize.height*.73f),
                end=androidx.compose.ui.geometry.Offset(visibleSize.width*.5f,visibleSize.height*.27f),durationMillis=450)
        }
        ui.onNodeWithText("正在阅读").assertExists()
        ui.onNodeWithContentDescription("推荐").assertExists()
        ui.onNodeWithText("图源").assertDoesNotExist()
        ui.onRoot().performTouchInput {
            swipe(start=androidx.compose.ui.geometry.Offset(visibleSize.width*.5f,visibleSize.height*.27f),
                end=androidx.compose.ui.geometry.Offset(visibleSize.width*.5f,visibleSize.height*.73f),durationMillis=450)
        }
        ui.onNodeWithText("图源").assertExists()
        ui.onNodeWithText("正在阅读").assertDoesNotExist()
        ui.runOnIdle { ui.activity.appearance.selectMergedSearch(true);ui.activity.appearance.selectCompact(false) }
        ui.onNodeWithText("搜索").assertExists()
        ui.onRoot().performTouchInput {
            swipe(start=androidx.compose.ui.geometry.Offset(visibleSize.width*.5f,visibleSize.height*.73f),
                end=androidx.compose.ui.geometry.Offset(visibleSize.width*.5f,visibleSize.height*.27f),durationMillis=450)
        }
        ui.onNodeWithText("图源").assertExists()
        ui.onNodeWithText("正在阅读").assertDoesNotExist()
        ui.runOnIdle {
            assertFalse(ui.activity.appearance.compactDock)
            assertTrue(ui.activity.appearance.mergedSearch)
            ui.activity.appearance.reload()
            assertFalse(ui.activity.appearance.compactDock)
            assertTrue(ui.activity.appearance.mergedSearch)
        }
    }

}
