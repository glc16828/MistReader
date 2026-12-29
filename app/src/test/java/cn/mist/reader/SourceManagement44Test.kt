package cn.mist.reader

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class SourceManagement44Test {
    private fun failed()=SourceHealth("待检查","未获取章节",fingerprint="test",
        stages=listOf(SourceHealthStage("目录","失败","已匹配漫画，但未获取章节")))
    private fun checked(status:String="正常",stages:List<SourceHealthStage> = emptyList())=
        SourceHealth(status,"正文样本（完整性未确认）",fingerprint="test",stages=stages)

    @Test fun thirdDeterministicAttemptTurnsRedButNetworkDoesNot(){
        var h:SourceHealth?=null
        for(n in 1..2){
            h=mergeSourceHealth(h,failed(),n.toLong(),n.toLong())
            assertEquals(SourceHealthTone.Yellow,h.tone)
        }
        h=mergeSourceHealth(h,failed(),3,3)
        assertEquals(SourceHealthTone.Red,h.tone)
        val timeout=checked("网络异常",listOf(SourceHealthStage("目录","暂不可达","连接超时")))
        h=mergeSourceHealth(h,timeout,4,4)
        assertEquals(SourceHealthTone.Yellow,h.tone)
        h=mergeSourceHealth(h,failed(),5,5)
        assertEquals(SourceHealthTone.Yellow,h.tone)
    }

    @Test fun priorReadProofAvoidsRepeatedRedAndNewReadCanRecover(){
        val green=mergeSourceHealth(null,checked(),1,1)
        val failed=failed().copy(status="失败")
        val yellow=mergeSourceHealth(green,failed,2,2)
        assertEquals(SourceHealthTone.Yellow,yellow.tone)
        assertEquals(1L,yellow.lastVerifiedAt)
        val recovered=mergeSourceHealth(yellow,checked(stages=listOf(SourceHealthStage("阅读","通过","实际解码"))),3,3)
        assertEquals(SourceHealthTone.Green,recovered.tone)
    }

    @Test fun recommendationProofSurvivesReadingButDefinitiveNewFailureReplacesIt(){
        var h=mergeSourceHealth(null,checked(stages=listOf(SourceHealthStage("发现","通过","获取 2 部有效漫画"))),1,1)
        assertTrue(sourceHasVerifiedRecommendation(h))
        for(n in 2..8)
            h=mergeSourceHealth(h,checked(stages=listOf(SourceHealthStage("阅读","通过","实际解码"))),n.toLong(),n.toLong())
        assertTrue(sourceHasVerifiedRecommendation(h))
        h=mergeSourceHealth(h,checked(stages=listOf(SourceHealthStage("发现","未确认","获取 0 部有效漫画"))),9,9)
        assertEquals(SourceHealthTone.Green,h.tone)
        assertFalse(sourceHasVerifiedRecommendation(h))
        h=mergeSourceHealth(h,checked(stages=listOf(SourceHealthStage("阅读","通过","实际解码"))),10,10)
        assertFalse(sourceHasVerifiedRecommendation(h))
    }

    @Test fun completeAuditNewestRetainsAllAndOldHistoryBounded(){
        val rejected=(1..1200).map { SourceImportIssue(it,"样例$it","测试",
            if(it%2==0)"需要外部脚本" else "专用编码规则暂不支持") }
        val report=SourceImportBatch(emptyList(),rejected,0,0,0)
        val a=importAudit(report,emptyList(),123,"预览")
        assertEquals(1200,a.entries.size)
        assertEquals(600,a.reasonCounts["专用脚本"])
        assertEquals(600,a.reasonCounts["专用编码或解码"])
        val retained=compactImportAudit(listOf(a,a.copy(time=122)))
        assertEquals(1200,retained[0].entries.size)
        assertEquals(500,retained[1].entries.size)
        val loaded=validatedImportAudit(Gson().toJson(retained))
        assertEquals(retained,loaded)
    }

    @Test fun sameSiteGroupedWithoutMergingDifferentHostsOrRules(){
        fun p(name:String,url:String)=Provider(mapOf("bookSourceName" to name,"bookSourceUrl" to url))
        assertEquals(sourceDomainKey(p("A","https://example.invalid")),sourceDomainKey(p("B","https://EXAMPLE.invalid/path")))
        assertNotEquals(sourceDomainKey(p("A","https://example.invalid")),sourceDomainKey(p("A","https://other.invalid")))
        assertNotEquals(sourceDomainKey(p("A","https://example.invalid:8080")),sourceDomainKey(p("A","https://example.invalid")))
    }
}
