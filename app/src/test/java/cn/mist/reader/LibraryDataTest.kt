package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class LibraryDataTest {
    private val fixture = Provider(mapOf(
        "bookSourceName" to "测试图源",
        "bookSourceUrl" to "https://example.invalid",
        "ruleSearchUrl" to "/search?q=searchKey&p=searchPage",
        "ruleSearchList" to "class.item",
        "ruleSearchName" to "tag.a@text",
        "ruleSearchNoteUrl" to "tag.a@href",
        "ruleChapterList" to "class.chapter",
        "ruleContentUrl" to "tag.a@href",
        "ruleBookContent" to "tag.img@src",
    ))
    @Test fun backupRoundTripAndIdentity() {
        val book=Book("remote-id","示例漫画","测试","",sid=fixture.id,url="https://example.invalid/comic")
        val chapter=Chapter("第一章","https://example.invalid/chapter/1")
        val spot=Spot(book,chapter,5,10,123)
        val backup=ReaderBackup(providers=listOf(fixture), shelf=listOf(book), history=listOf(spot), marks=listOf(spot),
            categories=listOf("待看","待看"), metadata=mapOf(book.id to BookMeta(
                categories=listOf("待看"),known=setOf(chapterKey(chapter)),read=setOf(chapterKey(chapter))
            )))
        val restored=validatedBackup(gson.toJson(backup))
        assertEquals(listOf("待看"),restored.categories)
        assertEquals(listOf(fixture),restored.providers)
        assertEquals(listOf(book),restored.shelf)
        assertEquals(listOf(spot),restored.history)
        assertEquals(0,restored.metadata[book.id]?.unread)
        assertEquals(1,restored.metadata[book.id]?.chapterCount)
    }

    @Test fun rejectsUnsupportedShapeAndUnsafeFilePage() {
        assertTrue(runCatching { validatedBackup("""{"version":0}""") }.isFailure)
        val unsafe=Book("remote-id","示例",sid=fixture.id,url="https://example.invalid",pages=listOf("/local/123/0"))
        assertTrue(runCatching { validatedBackup(gson.toJson(ReaderBackup(shelf=listOf(unsafe)))) }.isFailure)
    }

    @Test fun executableReadRuleNeverEnabledButSafeSearchCanRemainActive() {
        val unsafe=fixture.copy(rules=fixture.rules+("ruleBookContent" to "@js: arbitrary()"),active=true)
        val restored=validatedBackup(gson.toJson(ReaderBackup(providers=listOf(unsafe))))
        assertEquals(1,restored.providers.size)
        assertTrue(restored.providers.single().active)
        assertTrue(restored.providers.single().searchUsable)
        assertFalse(restored.providers.single().readUsable)
        assertFalse(restored.providers.single().usable)
        val whollyUnsafe=unsafe.copy(rules=unsafe.rules+("ruleSearchList" to "@js: arbitrary()"))
        val disabled=validatedBackup(gson.toJson(ReaderBackup(providers=listOf(whollyUnsafe)))).providers.single()
        assertFalse(disabled.active)
        assertFalse(disabled.canEnable)
    }

    @Test fun chapterIdentityUsesNameForLocalAndNormalizedTitle() {
        assertEquals("全一话", chapterKey(Chapter("全一话")))
        assertEquals("comic一", normalizeBookTitle("Comic· 一"))
    }

    @Test fun importedDefaultsPreserveExplicitSwitchesAndHealthDistinguishesNetwork() {
        val disabled=fixture.copy(active=false)
        val other=fixture.copy(rules=fixture.rules+("bookSourceName" to "新图源"))
        val merged=mergeImportedSources(listOf(disabled),listOf(fixture,other))
        assertFalse(merged.first { it.id==disabled.id }.active)
        assertTrue(merged.first { it.id==other.remoteIdentity }.active)
        assertEquals("失败",sourceFailureStatus("响应不是图片"))
        assertEquals("失败",sourceFailureStatus("未解析到章节，请检查图源"))
        assertEquals("待检查",sourceFailureStatus("HTTP 429"))
        assertEquals("待检查",sourceFailureStatus("timeout"))
        assertEquals("待检查",sourceFailureStatus("未找到匹配漫画；请尝试其他关键词"))
    }

    @Test fun migratingDoesNotEraseExistingTargetProgressOrCategories() {
        val original=BookMeta(categories=listOf("旧分类"),read=setOf("old"))
        val target=BookMeta(categories=listOf("目标分类"),status="在看",read=setOf("target"))
        val result=mergeMigratedMeta(original,target,setOf("mapped"),setOf("mapped","target","unread"))
        assertEquals(setOf("mapped","target"),result.read)
        assertEquals(listOf("目标分类","旧分类"),result.categories)
        assertEquals("在看",result.status)
        assertEquals(1,result.unread)
    }
}
