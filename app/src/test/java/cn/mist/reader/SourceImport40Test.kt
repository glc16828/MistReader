package cn.mist.reader

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class SourceImport40Test {
    private val native = mapOf(
        "bookSourceName" to "原生", "bookSourceUrl" to "https://fixture.invalid",
        "ruleSearchUrl" to "/q?q={{key}}", "ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title", "ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters", "ruleChapterName" to "$.name",
        "ruleContentUrl" to "$.url", "ruleBookContent" to "$.pages[*]",
    )
    private val legado = """
        {"bookSourceName":"阅读漫画","bookSourceUrl":"https://fixture.invalid",
         "bookSourceType":2,"searchUrl":"/query?q={{key}}&p={{page}}",
         "ruleSearch":{"bookList":"$.books","name":"$.title","bookUrl":"$.url","coverUrl":"$.cover"},
         "ruleBookInfo":{"intro":"$.intro","tocUrl":"$.chaptersUrl"},
         "ruleToc":{"chapterList":"$.chapters","chapterName":"$.name","chapterUrl":"$.url","nextTocUrl":"$.next"},
         "ruleContent":{"content":"$.pages[*]","nextContentUrl":"$.next"},
         "exploreUrl":"推荐::/recommend",
         "ruleExplore":{"bookList":"$.books","name":"$.title","bookUrl":"$.url"}}
    """.trimIndent()
    @Test fun mapExplicitLegadoComic() {
        val report=importSourceBatch(legado)
        val p=report.accepted.single()
        assertTrue(p.usable)
        assertEquals("阅读 JSON",p["sourceImportFormat"])
        assertEquals("$.chaptersUrl",p["ruleChapterUrl"])
        assertEquals("$.next",p["ruleChapterNextUrl"])
        assertEquals("$.next",p["ruleContentNextUrl"])
        assertEquals("https://fixture.invalid/query?q=%E4%BA%91&p=3",p.query("云",3))
        assertEquals(1,report.fullNative)
        assertTrue(importSourceBatch(legado.replace("\"bookSourceType\":2","\"bookSourceType\":0")).accepted.isEmpty())
    }
    @Test fun mixedPacksKeepGoodDeduplicateAndDescribeExcluded() {
        val data=listOf(native,native,native+mapOf("bookSourceName" to "坏规则","ruleSearchUrl" to ":_Ropaque_"),
            native+mapOf("bookSourceName" to "专用章","ruleBookContentDecoder" to "decoder"))
        val report=importSourceBatch(Gson().toJson(data))
        assertEquals(4,report.total)
        assertEquals(2,report.accepted.size)
        assertEquals(1,report.duplicateCount)
        assertEquals(1,report.searchOnly)
        assertEquals(1,report.fullNative)
        assertEquals("坏规则",report.rejected.single().name)
        assertEquals(3,report.rejected.single().index)
        assertTrue(report.rejected.single().reason.contains("专用"))
    }
    @Test fun legacyAliasesAndCatalogOnly() {
        val alias=mapOf("sourceName" to "明文","sourceUrl" to "https://fixture.invalid",
            "searchUrl" to "/q?q=searchKey","searchList" to "$.books","searchName" to "$.title",
            "searchBookUrl" to "$.url","chapterList" to "$.chapters","chapterName" to "$.name",
            "chapterLink" to "$.url","ruleImageList" to "$.pages[*]")
        assertTrue(importSourceBatch(Gson().toJson(alias)).accepted.single().usable)
        val catalog=mapOf("bookSourceName" to "目录","bookSourceUrl" to "https://fixture.invalid",
            "ruleRecommendUrl" to "/recommend","ruleRecommendList" to "$.books",
            "ruleRecommendName" to "$.title","ruleRecommendNoteUrl" to "$.url")
        val report=importSourceBatch(Gson().toJson(catalog))
        assertEquals(1,report.catalogOnly)
        assertFalse(report.accepted.single().searchUsable)
        assertTrue(report.accepted.single().canEnable)
        val local=catalog+("bookSourceUrl" to "http://127.0.0.1")
        assertTrue(importSourceBatch(Gson().toJson(local)).accepted.isEmpty())
    }
    @Test fun yidaOnlyExplicitPortableJsonNotScripts() {
        val converted=mapOf("format" to "yds","type" to "manga","name" to "适配",
            "host" to "https://fixture.invalid","rules" to native.mapValues {
                if(it.key=="ruleSearchUrl") "/q?q=\$keyWord&p=\$pageIndex" else it.value
            })
        val report=importSourceBatch(Gson().toJson(converted))
        assertEquals("https://fixture.invalid/q?q=abc&p=2",report.accepted.single().query("abc",2))
        assertTrue(importSourceBatch("""{"format":"yds","type":"video","name":"非漫画","rules":{}}""").accepted.isEmpty())
        assertTrue(importSourceBatch("""{"format":"yds","type":"manga","script":"tools.http.get(...)"}""").accepted.isEmpty())
        assertTrue(importSourceBatch("opaque-script").rejected.isNotEmpty())
    }
    @Test fun invalidNewImportDoesNotChangeOldRecords() {
        val old=Provider(native+("ruleSearchUrl" to ":_Ropaque_"))
        val report=importSourceBatch(Gson().toJson(old.rules))
        assertTrue(report.accepted.isEmpty())
        assertEquals(listOf(old),mergeImportedSources(listOf(old),report.accepted))
    }
    @Test fun pluginImportRequiresVersionAndKeepsSubscriptionIdentity() {
        fun manifest(id:String,version:Int=1)=Gson().toJson(mapOf(
            "format" to "mistplugin","id" to id,"version" to "1.0.0",
            "apiVersion" to version, "capabilities" to listOf("search","catalog","pages"),
            "rules" to native))
        val old=importSourceBatch(manifest("fixture.one")).accepted.single()
        val replacement=importSourceBatch(manifest("fixture.two")).accepted.single()
        assertNotEquals(old.id,replacement.id)
        assertTrue(importSourceBatch(manifest("fixture.one",2)).accepted.isEmpty())
        assertEquals(old.id,importSourceBatch(Gson().toJson(old.rules)).accepted.single().id)
        val first=planSubscriptionUpdate(emptyList(),listOf(old),"https://fixture.invalid/source.json",null)
        val newer=planSubscriptionUpdate(first.providers,listOf(replacement),"https://fixture.invalid/source.json",first.subscription)
        assertEquals(setOf(old.id,replacement.id),newer.providers.map { it.id }.toSet())
        assertEquals(1,newer.subscription.disappeared)
    }
}
