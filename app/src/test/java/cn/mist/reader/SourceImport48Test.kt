package cn.mist.reader

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class SourceImport48Test {
    private val rules=mapOf("bookSourceName" to "测试","bookSourceUrl" to "https://fixture.invalid",
        "ruleSearchUrl" to "/q?q={{key}}","ruleSearchList" to "li","ruleSearchName" to "text",
        "ruleSearchNoteUrl" to "href","ruleChapterList" to "li","ruleContentUrl" to "href","ruleBookContent" to "img@src")
    private val p=Provider(rules+("sourceImportFormat" to "旧格式"),active=false)
    @Test fun previewAndCommitSeparateLibraryAndFileDuplicates() {
        val b=rules+("ruleBookContent" to "img@data-src")
        val batch=importSourceBatch(Gson().toJson(listOf(rules,rules,b)))
        val plan=batch.mergePlan(listOf(p))
        assertEquals(1,plan.existingDuplicates);assertEquals(1,plan.fileDuplicates)
        assertEquals(1,plan.additions.size);assertEquals(1,plan.variants.size)
        val merged=mergeImportedSources(listOf(p),batch.accepted)
        assertEquals(2,merged.size);assertSame(p,merged.first())
        assertEquals(effectiveSourceFingerprint(p.rules),effectiveSourceFingerprint(merged.first().rules))
    }
    @Test fun aliasEquivalentAndProvenanceAreExactButAccessNotesAreNot() {
        val alias=Provider(rules-"ruleBookContent"+mapOf("ruleImageList" to "img@src","ruleChapterUrl" to "","ruleBookContentDecoder" to ""))
        assertEquals(p.remoteIdentity,alias.remoteIdentity)
        assertSame(p,mergeImportedSources(listOf(p),listOf(alias)).single())
        val restricted=alias.copy(rules=alias.rules+("bookSourceComment" to "仅支持预览"))
        assertNotEquals(p.remoteIdentity,restricted.remoteIdentity)
        assertEquals(2,mergeImportedSources(listOf(p),listOf(restricted)).size)
    }
    @Test fun editNoChangeIsExactAndClearRemovesAliases() {
        val legacy=Provider(rules-"ruleBookContent"+("ruleImageList" to "img@src"))
        assertSame(legacy,editedSourceRules(legacy,mapOf("ruleBookContent" to "img@src","ruleRecommendUrl" to "")))
        val clear=editedSourceRules(legacy,mapOf("ruleBookContent" to ""))
        assertEquals("",clear["ruleBookContent"]);assertFalse(clear.rules.containsKey("ruleImageList"))
        assertEquals(legacy.id,clear.id);assertNotEquals(legacy.remoteIdentity,clear.remoteIdentity)
    }
    @Test fun subscriptionEquivalentDoesNotUpdateButChangeDoes() {
        val url="https://fixture.invalid/pack.json"
        val first=planSubscriptionUpdate(listOf(p),listOf(p),url,null)
        val alias=Provider(rules-"ruleBookContent"+("ruleImageList" to "img@src"))
        val same=planSubscriptionUpdate(first.providers,listOf(alias),url,first.subscription)
        assertEquals(0,same.subscription.updated);assertSame(p,same.providers.single())
        val updated=planSubscriptionUpdate(same.providers,listOf(alias.copy(rules=alias.rules+("ruleImageList" to "img@data-src"))),url,same.subscription)
        assertEquals(1,updated.subscription.updated);assertEquals(p.id,updated.providers.single().id)
        assertNotEquals(effectiveSourceFingerprint(p.rules),effectiveSourceFingerprint(updated.providers.single().rules))
    }
}
