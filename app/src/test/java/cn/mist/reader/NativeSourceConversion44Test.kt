package cn.mist.reader

import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class NativeSourceConversion44Test {
    private val source=mapOf("bookSourceName" to "fixture","bookSourceUrl" to "https://fixture.invalid",
        "bookSourceType" to "comic","ruleSearchUrl" to "/q?q={{key}}","ruleSearchList" to "@css:li",
        "ruleSearchName" to "text","ruleSearchNoteUrl" to "href",
        "ruleChapterList" to "@css:li","ruleContentUrl" to "href","ruleBookContent" to "img@src")
    private fun encode(value:Any)=Gson().toJson(value)

    @Test fun sameSearchDifferentImageAndChapterRulesRemainDistinct() {
        val a=source
        val b=source+("ruleBookContent" to "img@data-src")
        val c=source+("ruleChapterList" to "@css:article")
        val imported=importSourceBatch(encode(listOf(a,b,c,a)))
        assertEquals(3,imported.accepted.size)
        assertEquals(1,imported.duplicateCount)
        assertEquals(3,imported.accepted.map{it.id}.distinct().size)
        val legacy=Provider(a,false)
        val saved=mergeImportedSources(listOf(legacy),imported.accepted)
        assertEquals(3,saved.size)
        assertFalse(saved.first{it.id==legacy.id}.active)
        assertEquals(saved.map{it.id},validatedProviderRecords(JsonParser.parseString(encode(saved)).asJsonArray).map{it.id})
    }
    @Test fun conversionRoundTripsAndRejectsCredentialExportsAndRetiredPlugin() {
        val good=source+("ruleChapterList" to "@css:li@js:result.reverse()")
        val secret=source+mapOf("bookSourceName" to "secret","loginUrl" to "https://fixture.invalid/login?token=do-not-emit")
        val partial=source+mapOf("bookSourceName" to "partial","ruleBookContent" to "@js:java.ajax('no')")
        val plugin=mapOf("format" to "mistplugin","rules" to source)
        val report=analyzeNativeSourceConversion(encode(listOf(good,good,secret,partial,plugin)))
        assertEquals(5,report.total)
        assertEquals(2,report.staticComplete)
        assertEquals(1,report.partial)
        assertEquals(1,report.duplicates)
        assertEquals(1,report.rejected)
        assertEquals(1,report.candidateCount)
        assertFalse(report.candidateJson.contains("do-not-emit"))
        assertFalse(report.candidateJson.contains("@js:"))
        assertEquals(1,importSourceBatch(report.candidateJson).fullNative)
        assertTrue(report.entries.any{it.status=="待适配" && it.detail.contains("插件")})
    }
    @Test fun inertFixtureNeverClaimsLiveReadability() {
        val report=analyzeNativeSourceConversion(encode(source))
        val json=JsonParser.parseString(report.candidateJson).asJsonObject.getAsJsonArray("sources")[0].toString()
        val checks=analyzeNativeSourceFixtures(json,"<li href='/book'>漫画</li>","<li href='/chapter'>章节</li>",
            "<script>alert('never')</script><img src='/image.jpg'>")
        assertEquals(listOf(1,1,1),checks.map{it.matched})
        assertTrue(checks.all{it.detail.contains("未")})
    }
    @Test fun malformedAndDeepInputIsBounded() {
        assertTrue(importSourceBatch("[{invalid:1}]").rejected.isNotEmpty())
        assertTrue(importSourceBatch("[".repeat(50)+"{}"+"]".repeat(50)).rejected.isNotEmpty())
    }
    @org.junit.Test fun explicitSafeFallbackSurvivesImportWithoutExternalScript() {
        val raw=mapOf("bookSourceName" to "备用规则","bookSourceUrl" to "https://fixture.invalid",
            "ruleSearchUrl" to "/search?q={{key}}","ruleSearchList" to "li",
            "ruleSearchName" to "class.title@text||@js:external()","ruleSearchNoteUrl" to "a@href",
            "ruleChapterList" to "li","ruleContentUrl" to "a@href","ruleBookContent" to "img@src")
        val report=importSourceBatch(com.google.gson.Gson().toJson(raw))
        val p=report.accepted.single()
        org.junit.Assert.assertTrue(p.usable)
        org.junit.Assert.assertEquals("class.title@text",p["ruleSearchName"])
        org.junit.Assert.assertFalse(p.rules.values.any{it.contains("external()")})
    }
}
