package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test
import com.google.gson.Gson

class SourceWorkflow50Test {
    private fun source(marked:Boolean=false)=Provider(mapOf(
        "bookSourceName" to "合成图源",
        "bookSourceUrl" to "https://fixture.invalid",
        "bookSourceGroup" to if(marked)"R18" else "合成",
        "ruleSearchUrl" to "/q?q={{key}}","ruleSearchList" to "$.items","ruleSearchName" to "$.name",
        "ruleSearchNoteUrl" to "$.url","ruleChapterList" to "li","ruleChapterName" to "a@text",
        "ruleContentUrl" to "a@href","ruleBookContent" to "img@src",
        "ruleFindUrl" to "合成栏目::/discover"
    ),active=true)

    @Test fun localClassificationDistinguishesPublicWebsiteRulesAndAmbiguousLinks(){
        assertEquals(AiSourceKind50.Website,detectAiSourceKind50("https://fixture.invalid"))
        assertEquals(AiSourceKind50.RuleLink,detectAiSourceKind50("https://fixture.invalid/rules.json"))
        assertEquals(AiSourceKind50.UnknownLink,detectAiSourceKind50("https://fixture.invalid/works"))
        assertEquals(AiSourceKind50.RulePayload,detectAiSourceKind50("""{"rules":{}}"""))
        assertEquals(AiSourceKind50.Invalid,detectAiSourceKind50("https://fixture.invalid/rules?token=secret"))
        assertEquals(AiSourceKind50.Invalid,detectAiSourceKind50("http://127.0.0.1/"))
    }

    @Test fun shortAndAdvancedPromptsContainEvidenceAndLatestGrammarWithoutExecutingInputs(){
        val p=source()
        val raw=Gson().toJson(mapOf("format" to "mist-source-pack","sources" to listOf(
            mapOf("rules" to p.rules+mapOf("ruleBookContent" to "@js:external('secret-body')",
                "loginUrl" to "https://fixture.invalid/login?token=secret-value")))))
        val short=aiSourcePromptFromInput50(raw,AiSourceKind50.RulePayload,AiSourceProfile50.Short)
        val advanced=aiSourcePromptFromInput50(raw,AiSourceKind50.RulePayload,AiSourceProfile50.Advanced)
        assertTrue(short.length<advanced.length)
        for(prompt in listOf(short,advanced)){
            assertFalse(prompt.contains("secret-body"));assertFalse(prompt.contains("secret-value"))
            assertTrue(prompt.contains("未验证"));assertTrue(prompt.contains("children"))
            assertTrue(prompt.contains("jsonImageCandidate"));assertTrue(prompt.contains("itemTotalRule"))
        }
        val ref=aiSourcePromptFromInput50("https://fixture.invalid/rules.json",AiSourceKind50.RuleLink,AiSourceProfile50.Short)
        assertTrue(ref.contains("第三方公开规则参考链接"))
        assertFalse(ref.contains("站点：https://fixture.invalid/rules.json"))
    }

    @Test fun recommendationProofIsIndependentOfReadingHealthAndDisplayLabels(){
        val p=source(marked=true);val now=100_000L;val fp=effectiveSourceFingerprint(p.rules)
        val stage=SourceHealthStage("发现","通过","获取 2 部有效漫画 · 默认可展示 0 部")
        val h=SourceHealth("待检查",fingerprint=fp,checkedAt=now,stages=listOf(stage))
        assertTrue(recommendationEvidence50(p,h,null,now))
        assertFalse(defaultRecommendationEvidence50(p,h,null,now))
        val manual=SourceRecommendationEvidence50(fp,now,2)
        assertTrue(recommendationEvidence50(p,null,manual,now))
        assertFalse(defaultRecommendationEvidence50(p,null,manual,now))
        val edited=p.copy(rules=p.rules+("ruleBookContent" to "img@data-src"))
        assertFalse(recommendationEvidence50(edited,h,manual,now))
        assertFalse(recommendationEvidence50(p,h,manual,now+SOURCE_RECOMMENDATION_MAX_AGE_50+1))
    }

    @Test fun repeatedReadingCannotRefreshSeparateFeedTimestamp(){
        val p=source();val now=SOURCE_RECOMMENDATION_MAX_AGE_50+100L;val fp=effectiveSourceFingerprint(p.rules)
        val feed=SourceHealthStage("发现","通过","获取 2 部有效漫画 · 默认可展示 2 部")
        val read=SourceHealthStage("阅读","通过","图片")
        val old=SourceHealthAttempt(1L,"待检查","",0L,listOf(feed))
        val fresh=SourceHealthAttempt(now,"正常","",0L,listOf(read))
        val h=SourceHealth("正常",fingerprint=fp,checkedAt=now,stages=listOf(feed,read),attempts=listOf(old,fresh))
        assertFalse(recommendationEvidence50(p,h,null,now))
        val evidence=SourceRecommendationEvidence50(fp,now,2,2,1L)
        assertTrue(recommendationEvidence50(p,null,evidence,now))
        assertFalse(defaultRecommendationEvidence50(p,null,evidence,now))
        val restored=validatedRecommendationEvidence50(encodeRecommendationEvidence50(mapOf(p.id to evidence)),now)
        assertEquals(0L,restored.getValue(p.id).defaultCheckedAt)
    }

    @Test fun diagnosticFeedbackNeverIncludesDetailsOrQuery(){
        val h=SourceHealth("待检查",stages=listOf(SourceHealthStage("画页","失败","https://fixture.invalid/secret?q=title")))
        assertEquals("画页：失败",aiDiagnosticSummary50(h))
    }
}
