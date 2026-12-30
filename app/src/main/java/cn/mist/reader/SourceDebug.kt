package cn.mist.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

private class SourceDebugTrace(val record: (String)->Unit): AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<SourceDebugTrace>
}

/** Each stage reports the rule fields involved, not guesses about a website's availability. */
internal enum class DebugOutcome(val label: String) { Pass("通过"), Warning("待确认"), Fail("失败"), Skipped("未执行") }

internal data class SourceDebugStage(
    val label: String,
    val fields: String,
    val outcome: DebugOutcome,
    val detail: String
)

internal class SourceDebugBackend(
    val search: suspend (Provider, String) -> List<Book>,
    val image: suspend (String) -> Unit,
    val catalog: suspend (Provider, Book) -> Pair<Book, List<Chapter>>,
    val pages: suspend (Provider, Book, Chapter) -> List<String>,
    val discover: suspend (Provider, DiscoveryFeedRule) -> List<Book> = { _,_ -> emptyList() }
)

/** The existing restricted Network layer is the only HTTP path. Cancel outstanding calls on dismissal. */
internal suspend fun <T> sourceToolNetwork(operation: () -> T): T {
    val trace=coroutineContext[SourceDebugTrace]?.record
    // Same bounded pool as automatic health checks; cancel network calls and
    // interrupt parsing immediately when the user closes the debugger.
    return boundedSourceHealthIO { SourceNetworkTrace.track(trace,operation) }
}

internal val nativeSourceDebug = SourceDebugBackend(
    search = { p, q -> sourceToolNetwork { SourceRouter.search(p.copy(active=true), q, 1) } },
    image = { path -> sourceToolNetwork { decodeHealthProbeImage(Network.imageBytesForProbe(path));Unit } },
    catalog = { p, b -> sourceToolNetwork { SourceRouter.catalog(p.copy(active=true),b) } },
    pages = { p, b, c -> sourceToolNetwork { SourceRouter.pages(p.copy(active=true),b,c) } },
    discover = { p, feed -> sourceToolNetwork { SourceRouter.discover(p.copy(active=true),feed) } }
)

internal val sourceDebugStageFields = listOf(
    "搜索" to "ruleSearchUrl / ruleSearchList / ruleSearchName / ruleSearchNoteUrl / ruleSearchRequestSteps / ruleSearchPaging",
    "封面" to "ruleSearchCoverUrl",
    "目录" to "ruleChapterUrl / ruleChapterList / ruleChapterName / ruleContentUrl / ruleChapterRequestSteps / ruleChapterPaging",
    "画页" to "ruleBookContent / ruleContentRequestSteps / ruleContentPaging / rulePageRender / ruleImageResolve",
    "推荐" to "ruleRecommendUrl / ruleRecommendList / ruleRecommendName / ruleRecommendNoteUrl"
)

/** A debugger tests one chosen keyword and the first matched book/chapter. A no-match
 * result does not mean the rule is necessarily broken. Cover failure is independent. */
internal suspend fun debugSource(
    provider: Provider,
    keyword: String,
    backend: SourceDebugBackend = nativeSourceDebug,
    emit: (SourceDebugStage) -> Unit
) {
    val traces=mutableMapOf<Int,MutableList<String>>()
    fun report(index:Int,outcome:DebugOutcome,detail:String) {
        val (stage,fields) = sourceDebugStageFields[index]
        val trace=traces[index].orEmpty().take(16).joinToString("；")
        emit(SourceDebugStage(stage, fields, outcome, if(trace.isBlank())detail else "$detail\n$trace"))
    }
    fun skipAfter(index:Int) {
        for(i in index+1..3)
            report(i,DebugOutcome.Skipped,"上一步未获得可继续测试的内容")
    }
    suspend fun <T> attempt(index:Int, operation:suspend ()->T):T? =
        try {
            val trace=traces.getOrPut(index){mutableListOf()}
            withContext(SourceDebugTrace {
                // Keep early HTTP evidence and the most recent steps, including a late failure.
                if(trace.size>=16)trace.removeAt(5)
                trace+=it
            }) { operation() }
        } catch(e:CancellationException) { throw e }
        catch (e:Exception) {
            val status=sourceFailureStatus(e.message)
            report(index,if(status=="失败")DebugOutcome.Fail else DebugOutcome.Warning,sourceDiagnostic(e.message))
            null
        }
    // Recommendation is independently supported and checked even when search fails.
    val caps=withContext(Dispatchers.Default){SourceRouter.capabilities(provider)}
    val feed=withContext(Dispatchers.Default){
        if(SourceCapability.DISCOVER in caps)
            runCatching{discoveryFeeds(provider.copy(active=true)).firstOrNull()}.getOrNull()
        else null
    }
    val searchIssue=withContext(Dispatchers.Default){
        provider.searchUnsupportedReason ?: if(SourceCapability.SEARCH !in caps) "未声明受支持的搜索能力" else null
    }
    suspend fun recommendation():List<Book>? {
        if(feed==null){
            report(4,DebugOutcome.Skipped,"未配置受支持的推荐栏目")
            return null
        }
        val books=attempt(4){backend.discover(provider,feed)} ?: return null
        if(books.isEmpty()) report(4,DebugOutcome.Warning,"栏目暂无内容；请检查推荐规则或稍后重试")
        else report(4,DebugOutcome.Pass,"${feed.title} · 匹配 ${books.size} 部")
        return books
    }
    // Only execute a configured branch. A catalog-only source may use a recommendation sample.
    val books=if(searchIssue==null){
        val result=attempt(0){backend.search(provider,keyword.trim().ifBlank{"漫画"})}
        if(result!=null){
            if(result.isEmpty())report(0,DebugOutcome.Warning,
                if(provider["ruleSearchQueryMode"]=="publicIndex")"当前公开列表中未找到匹配作品（不是全站搜索）"
                else "未找到结果；请尝试该网站确实存在的作品名，或检查本阶段规则")
            else report(0,DebugOutcome.Pass,"匹配 ${result.size} 部 · 样本：${result.first().title.take(80)}")
        }
        result
    }else{
        report(0,if(feed!=null)DebugOutcome.Skipped else DebugOutcome.Fail,searchIssue)
        null
    }
    // Emit the recommendation stage last in ordinary search cases, but before reading if a sample is needed.
    var recommendationDone=false
    val book=books?.firstOrNull() ?: run {
        recommendationDone=true
        recommendation()?.firstOrNull()
    }
    suspend fun finishRecommendation(){if(!recommendationDone)recommendation()}
    if(book==null){skipAfter(0);return}
    if(book.cover.isBlank())
        report(1,DebugOutcome.Warning,"未提取到可访问封面地址（可选）")
    else if(attempt(1){backend.image(book.cover)}!=null)
        report(1,DebugOutcome.Pass,"封面图片实际解码正常")
    if(SourceCapability.CATALOG !in caps){
        report(2,DebugOutcome.Skipped,"未提供受支持的原生目录")
        report(3,DebugOutcome.Skipped,"未提供受支持的原生画页")
        finishRecommendation();return
    }
    val catalog=attempt(2){backend.catalog(provider,book)}
    if(catalog==null){skipAfter(2);finishRecommendation();return}
    val chapter=catalog.second.firstOrNull()
    if(chapter==null){
        report(2,DebugOutcome.Warning,"未提取到章节，检查章节列表和章节链接字段")
        skipAfter(2);finishRecommendation();return
    }
    report(2,DebugOutcome.Pass,"${catalog.second.size} 话 · 样本：${chapter.name.take(80)}")
    if(SourceCapability.PAGES !in caps){
        report(3,DebugOutcome.Skipped,"未提供受支持的原生画页")
        finishRecommendation();return
    }
    val pages=attempt(3){backend.pages(provider,catalog.first,chapter)}
    if(pages!=null){
        if(pages.isEmpty())report(3,DebugOutcome.Fail,"未提取到画页地址")
        else {
            val sample=if(pages.size>1)listOf(pages.first(),pages.last()).distinct() else listOf(pages.first())
            if(attempt(3){sample.forEach{backend.image(it)}}!=null)
                report(3,DebugOutcome.Pass,"${pages.size} 个画页引用 · 已解码 ${sample.size} 张首/末样本（其余未验证）")
        }
    }
    finishRecommendation()
}
