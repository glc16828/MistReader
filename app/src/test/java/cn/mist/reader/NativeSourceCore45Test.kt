package cn.mist.reader

import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class NativeSourceCore45Test {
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
    @Test fun nativeExportsRoundTripWithoutCredentialOrRetiredFormat() {
        val good=source+("ruleChapterList" to "@css:li@js:result.reverse()")
        val secret=source+mapOf("bookSourceName" to "secret","loginUrl" to "https://fixture.invalid/login?token=do-not-emit")
        val partial=source+mapOf("bookSourceName" to "partial","ruleBookContent" to "@js:java.ajax('no')")
        val plugin=mapOf("format" to "mistplugin","rules" to source)
        val report=importSourceBatch(encode(listOf(good,good,secret,partial,plugin)))
        val export=exportNativeSourcePackReport(report.accepted)
        assertEquals(5,report.total)
        assertEquals(1,report.duplicateCount)
        assertEquals(1,report.rejected.size)
        assertFalse(export.json.contains("do-not-emit"))
        assertFalse(export.json.contains("@js:"))
        val restored=importSourceBatch(export.json)
        // The safe declarative part remains portable after stripping login URL;
        // the source note makes its authorization boundary explicit.
        assertEquals(2,restored.fullNative)
        assertTrue(restored.accepted.first{it.name=="secret"}["bookSourceComment"].contains("登录配置（未导入）"))
        assertFalse(restored.accepted.first{it.name=="secret"}.rules.containsKey("loginUrl"))
    }
    @Test fun presentationEditsDoNotChangeIdentityOrHealth() {
        val p=Provider(source,active=true)
        val edited=p.copy(rules=p.rules+mapOf("bookSourceDisplayName" to "别名","sourceDisplayGroup" to "分组","sourceDisplayRemark" to "备注"))
        assertEquals(p.remoteIdentity,edited.remoteIdentity)
        assertEquals(effectiveSourceFingerprint(p.rules),effectiveSourceFingerprint(edited.rules))
        assertEquals("别名",mergeImportedSources(listOf(edited),listOf(p)).single()["bookSourceDisplayName"])
        val portable=exportNativeSourcePackReport(listOf(edited))
        assertEquals(1,portable.exported)
        assertEquals("别名",importSourceBatch(portable.json).accepted.single()["bookSourceDisplayName"])
    }
    @Test fun aiPromptDoesNotForwardSecretsOrUntrustedScript() {
        val original=encode(source+mapOf("ruleBookContent" to "@js:external('secret-body')","loginUrl" to "https://fixture.invalid/login?token=secret-value"))
        val prompt=nativeSourceAiPrompt("https://fixture.invalid","例子",original)
        assertFalse(prompt.contains("secret-body"))
        assertFalse(prompt.contains("secret-value"))
        assertTrue(prompt.contains("需重新分析"))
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
