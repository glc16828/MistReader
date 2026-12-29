package cn.mist.reader

import com.google.gson.Gson
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SourceHealthProbe41Test {
    private val full=Provider(mapOf(
        "bookSourceName" to "样例","bookSourceUrl" to "https://fixture.invalid",
        "ruleSearchUrl" to "/q?q={{key}}","ruleSearchList" to "$.books",
        "ruleSearchName" to "$.title","ruleSearchNoteUrl" to "$.url",
        "ruleChapterList" to "$.chapters","ruleChapterName" to "$.name",
        "ruleContentUrl" to "$.url","ruleBookContent" to "$.pages[*]",
        "ruleRecommendUrl" to "/featured","ruleRecommendList" to "$.books",
        "ruleRecommendName" to "$.title","ruleRecommendNoteUrl" to "$.url",
        "sourceTestKeyword" to "样例词",
    ))
    private class Backend:SourceHealthBackend {
        val calls=mutableListOf<String>()
        var searchRows=true
        var discoverRows=true
        var failSearchOnce=false
        var decoded: (Int)->Unit = {}
        var pageError:Exception?=null
        var decodedCount=0
        override suspend fun search(source:Provider,query:String):List<Book> {
            calls+="search:$query"
            if(failSearchOnce){failSearchOnce=false;throw IOException("timeout")}
            return if(searchRows)listOf(book(source)) else emptyList()
        }
        override suspend fun discover(source:Provider,feed:DiscoveryFeedRule):List<Book> {
            calls+="discover"
            return if(discoverRows)listOf(book(source)) else emptyList()
        }
        override suspend fun catalog(source:Provider,book:Book):Pair<Book,List<Chapter>> {
            calls+="catalog"
            return book to listOf(Chapter("一","/a"),Chapter("二","/b"))
        }
        override suspend fun pages(source:Provider,book:Book,chapter:Chapter):List<String> {
            calls+="pages"
            pageError?.let { throw it }
            return listOf("/img?url=https://fixture.invalid/1.png","/img?url=https://fixture.invalid/2.png")
        }
        override suspend fun decode(path:String) { calls+="decode";decodedCount++;decoded(decodedCount) }
        private fun book(source:Provider)=Book("fixture","本地合成漫画",sid=source.id,url="https://fixture.invalid/book")
    }
    @Test fun declaredKeywordAndRealDecodeControlGreen()=runBlocking {
        val backend=Backend()
        val result=probeSourceHealth(full,"",backend,{})
        assertEquals(SourceHealthTone.Green,result.tone)
        assertEquals(listOf("search:样例词","discover","catalog","pages","decode","decode"),backend.calls)
        val manual=Backend()
        probeSourceHealth(full,"自选",manual,{})
        assertEquals("search:自选",manual.calls.first())
    }
    @Test fun discoveryOnlyCanActuallyRead()=runBlocking {
        val source=full.copy(rules=full.rules-Provider.searchKeys.toSet())
        val backend=Backend()
        assertFalse(source.searchUsable)
        assertTrue(source.discoveryUsable)
        assertEquals(SourceHealthTone.Green,probeSourceHealth(source,"",backend,{}).tone)
        assertEquals("discover",backend.calls.first())
        assertTrue("decode" in backend.calls)
    }
    @Test fun retriesTransientOnceAndNoMatchIsYellow()=runBlocking {
        val backend=Backend().apply{failSearchOnce=true}
        var pauses=0
        assertEquals(SourceHealthTone.Green,probeSourceHealth(full,"",backend,{pauses++}).tone)
        assertEquals(1,pauses)
        assertEquals(2,backend.calls.count { it.startsWith("search:") })
        val empty=Backend().apply{searchRows=false;discoverRows=false}
        assertEquals(SourceHealthTone.Yellow,probeSourceHealth(full,"",empty,{}).tone)
        assertFalse("decode" in empty.calls)
    }
    @Test fun partialAndLockedSourcesAreYellowRepeatedDecodeFailuresRed()=runBlocking {
        val partial=full.copy(rules=full.rules+("ruleBookContentDecoder" to "专用"))
        assertEquals(SourceHealthTone.Yellow,probeSourceHealth(partial,"",Backend(),{}).tone)
        val locked=Backend().apply{pageError=SourceAccessException(SourcePageResult.Locked)}
        assertEquals(SourceHealthTone.Yellow,probeSourceHealth(full,"",locked,{}).tone)
        val broken=Backend().apply{decoded={throw IllegalArgumentException("响应不是图片")}}
        assertEquals(SourceHealthTone.Red,probeSourceHealth(full,"",broken,{}).tone)
        val mixed=Backend().apply{decoded={if(it==1)throw IOException("HTTP 429") else throw IllegalArgumentException("响应不是图片")}}
        assertEquals(SourceHealthTone.Yellow,probeSourceHealth(full,"",mixed,{}).tone)
        val invalid=full.copy(rules=full.rules+("bookSourceUrl" to "http://127.0.0.1"))
        assertEquals(SourceHealthTone.Red,probeSourceHealth(invalid,"",Backend(),{}).tone)
    }
    @Test fun exactFingerprintSurvivesTogglesNotRuleChanges() {
        val health=SourceHealth("正常","本地合成",123,stableRulesFingerprint(full.rules),500)
        val raw=Gson().toJson(mapOf(full.id to health))
        assertEquals(health,validatedSourceHealth(raw,listOf(full.copy(active=true)))[full.id])
        val changed=full.copy(rules=full.rules+("ruleBookContent" to "$.different"))
        assertTrue(validatedSourceHealth(raw,listOf(changed)).isEmpty())
        assertTrue(matchingSourceHealth(mapOf(full.id to health),listOf(changed)).isEmpty())
    }
    @Test fun mixedImportKeepsDistinctRuleVariantsAndNativeFilterDoesNotLoseDiagnostics() {
        val partial=full.rules+("ruleBookContentDecoder" to "专用")
        val report=importSourceBatch(Gson().toJson(listOf(partial,full.rules,
            full.rules+("bookSourceUrl" to "http://127.0.0.1"))))
        assertEquals(2,report.accepted.size)
        assertEquals(0,report.duplicateCount)
        assertEquals(1,report.fullNative)
        assertEquals(1,report.rejected.size)
        assertEquals(1,report.nativeOnly().accepted.size)
        val diagnostic=report.diagnostics(emptyList())
        assertEquals(diagnostic,validatedImportDiagnostics(Gson().toJson(diagnostic)))
    }
    @Test fun newImportDefaultsToNativeOnlyButExistingPartialCanRefresh() {
        val partial=full.rules + mapOf("bookSourceName" to "部分","ruleBookContentDecoder" to "专用")
        val report=importSourceBatch(Gson().toJson(listOf(partial,full.rules)))
        assertEquals(2,report.accepted.size)
        val nativeOnly=report.nativeOnly()
        assertEquals(1,nativeOnly.accepted.size)
        assertEquals(1,nativeOnly.rejected.single().index)
        assertTrue(nativeOnly.rejected.single().reason.contains("原生阅读"))
        val allowed=report.accepted.filterNot { it.usable }.map { it.remoteIdentity }.toSet()
        assertEquals(2,report.nativeOnly(allowed).accepted.size)
    }
    @Test fun timedOutSourceRetainsCompletedStages()=runBlocking {
        val backend=object:SourceHealthBackend by Backend(){
            override suspend fun catalog(source:Provider,book:Book):Pair<Book,List<Chapter>> {
                kotlinx.coroutines.delay(1000)
                return book to emptyList()
            }
        }
        val result=probeSourceHealth(full,"",backend,{},timeoutMs=80)
        assertEquals(SourceHealthTone.Yellow,result.tone)
        assertTrue(result.detail.contains("超时"))
        assertTrue(result.stages.any{it.label=="搜索"&&it.outcome=="通过"})
        assertEquals("目录",result.stages.last().label)
    }

    @Test fun cacheEvidenceNeverOverridesRecentLiveFailure() {
        val verified=SourceHealth("正常","有效",fingerprint="fp",checkedAt=100,lastVerifiedAt=100)
        val timeout=SourceHealth("待检查","连接超时",fingerprint="fp",stages=listOf(SourceHealthStage("图片","未确认","连接超时")))
        val merged=mergeSourceHealth(verified,timeout,200,150)
        assertEquals(SourceHealthTone.Yellow,merged.tone)
        assertEquals(100L,merged.lastVerifiedAt)
        val cached=mergeCachedSourceHealth(merged,"fp",250)
        assertEquals(merged.detail,cached.detail)
        assertEquals(250L,cached.lastCachedAt)
        assertEquals(100L,cached.lastVerifiedAt)
        assertEquals(200L,cached.checkedAt)
        val raw=Gson().toJson(mapOf(full.id to cached.copy(fingerprint=stableRulesFingerprint(full.rules))))
        assertEquals(cached.copy(fingerprint=stableRulesFingerprint(full.rules)),validatedSourceHealth(raw,listOf(full))[full.id])
    }

    @Test fun priorSampleAndImportAuditKeepEvidenceWithoutUrls()=runBlocking {
        val backend=Backend()
        val preferred=Book("known","曾阅读",sid=full.id,url="https://fixture.invalid/known")
        val result=probeSourceHealth(full,"",backend,{},preferredBook=preferred)
        assertEquals(SourceHealthTone.Green,result.tone)
        assertEquals(listOf("search:样例词","discover","catalog","pages","decode","decode"),backend.calls)
        assertTrue(result.stages.any{it.label=="样本"})
        val invalid=full.rules+mapOf("bookSourceName" to "https://secret.invalid","bookSourceUrl" to "http://127.0.0.1")
        val report=importSourceBatch(Gson().toJson(listOf(full.rules,invalid))).nativeOnly()
        val audit=importAudit(report,emptyList(),100,"预览")
        assertEquals(2,audit.entries.size)
        assertEquals(1,audit.entries.count{it.result=="待适配"})
        val raw=Gson().toJson(listOf(audit))
        assertFalse(raw.contains("secret.invalid"))
        assertEquals(listOf(audit),validatedImportAudit(raw))
    }
    @Test fun explicitAuthorizationAndPreviewNeverBecomeGreen()=runBlocking {
        val locked=Backend().apply{pageError=SourceAccessException(SourcePageResult.Locked)}
        val denied=probeSourceHealth(full,"",locked,{})
        assertEquals("需要授权",denied.status)
        assertTrue(denied.stages.any{it.label=="画页"&&it.outcome=="需要授权"})
        assertEquals(0,locked.decodedCount)
        val preview=full.copy(rules=full.rules+("sourceRemark" to "仅为网页预览，不代表完整版"))
        val result=probeSourceHealth(preview,"",Backend(),{})
        assertEquals("仅预览",result.status)
        assertTrue(result.stages.any{it.label=="画页"&&it.outcome=="预览"})
    }

    @Test fun singleLongStripCanPassButShortNoticeIsUnconfirmed()=runBlocking {
        fun oneImage(width:Int,height:Int)=object:SourceHealthBackend by Backend(){
            override suspend fun pages(source:Provider,book:Book,chapter:Chapter)=listOf("synthetic")
            override suspend fun decodeEvidence(path:String)=HealthImageEvidence(width,height)
        }
        val strip=probeSourceHealth(full,"",oneImage(700,3200),{})
        assertEquals("正常",strip.status)
        assertTrue(strip.detail.contains("完整性未确认"))
        val prompt=probeSourceHealth(full,"",oneImage(720,260),{})
        assertEquals("部分可用",prompt.status)
        assertEquals(SourceHealthTone.Yellow,prompt.tone)
        assertTrue(prompt.stages.any{it.outcome=="部分"})
    }

    @Test fun explicitPageNoticeIgnoresGenericLoginAndHiddenAd() {
        assertEquals(SourcePageResult.Locked,detectSourcePageRestriction(Rules.root("<main><p>本章节为付费章节</p></main>")))
        assertEquals(SourcePageResult.AccountRequired,detectSourcePageRestriction(Rules.root("""{"message":"本话需要登录后阅读"}""")))
        assertNull(detectSourcePageRestriction(Rules.root("<nav><p>本章节为付费章节</p></nav><main><div hidden>本章节为付费章节</div><p>登录</p><p>本章节无需付费</p></main>")))
        assertNull(detectSourcePageRestriction(Rules.root("""{"title":"本章节为付费章节","pages":["/a"]}""")))
    }

    @Test fun removedHealthRetainsBoundedSanitizedHistoryWithoutLiveAssociation() {
        val h=SourceHealth("部分可用","https://secret.invalid/a token=do-not-keep",fingerprint=stableRulesFingerprint(full.rules),checkedAt=77,
            stages=listOf(SourceHealthStage("图片","部分","Cookie:secret-value")),attempts=listOf(SourceHealthAttempt(1,"部分可用","Bearer hidden",15,emptyList())))
        val archived=archiveObsoleteSourceHealth(listOf(full),emptyList(),mapOf(full.id to h),emptyList(),100)
        assertEquals("已删除",archived.single().reason)
        assertEquals("",archived.single().health.fingerprint)
        val raw=Gson().toJson(archived)
        assertFalse(raw.contains("secret.invalid"))
        assertFalse(raw.contains("secret-value"))
        assertFalse(raw.contains("do-not-keep"))
        assertEquals(archived,validatedHealthArchive(raw))
        assertTrue(matchingSourceHealth(mapOf(full.id to h),emptyList()).isEmpty())
        assertTrue(archiveObsoleteSourceHealth(listOf(full),listOf(full.copy(active=!full.active)),mapOf(full.id to h),emptyList(),100).isEmpty())
    }

    @Test fun transportFailureUsesTemporaryStatusAndDiscoveryIsIndependent()=runBlocking {
        val backend=object:SourceHealthBackend by Backend(){
            override suspend fun search(source:Provider,query:String):List<Book> = throw IOException("certificate verify failed")
            override suspend fun discover(source:Provider,feed:DiscoveryFeedRule):List<Book> = throw IOException("certificate verify failed")
        }
        val result=probeSourceHealth(full,"",backend,{})
        assertEquals("网络异常",result.status)
        assertTrue(result.stages.any{it.label=="搜索"&&it.outcome=="暂不可达"})
        assertTrue(result.stages.any{it.label=="发现"&&it.outcome=="暂不可达"})
    }

}
