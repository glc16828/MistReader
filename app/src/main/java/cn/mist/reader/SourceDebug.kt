package cn.mist.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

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
    val pages: suspend (Provider, Book, Chapter) -> List<String>
)

/** The existing restricted Network layer is the only HTTP path. Cancel outstanding calls on dismissal. */
internal suspend fun <T> sourceToolNetwork(operation: () -> T): T = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine { cont ->
        val lock = Any()
        val calls = mutableListOf<okhttp3.Call>()
        cont.invokeOnCancellation { synchronized(lock) { calls.forEach { it.cancel() } } }
        try {
            val result = Network.trackCalls({ call ->
                synchronized(lock) { if(cont.isActive) calls += call else call.cancel() }
            }, operation)
            if(cont.isActive) cont.resumeWith(Result.success(result))
        } catch(t: Throwable) {
            if(cont.isActive) cont.resumeWith(Result.failure(t))
        }
    }
}

internal val nativeSourceDebug = SourceDebugBackend(
    search = { p, q -> sourceToolNetwork { Network.search(p, q, 1) } },
    image = { path -> sourceToolNetwork { Network.testImage(path) } },
    catalog = { p, b -> sourceToolNetwork { Network.catalog(p,b) } },
    pages = { p, b, c -> sourceToolNetwork { Network.pages(p,b,c) } }
)

internal val sourceDebugStageFields = listOf(
    "搜索" to "ruleSearchUrl / ruleSearchList / ruleSearchName / ruleSearchNoteUrl",
    "封面" to "ruleSearchCoverUrl",
    "目录" to "ruleChapterUrl / ruleChapterList / ruleChapterName / ruleContentUrl",
    "画页" to "ruleBookContent"
)

/** A debugger tests one chosen keyword and the first matched book/chapter. A no-match
 * result does not mean the rule is necessarily broken. Cover failure is independent. */
internal suspend fun debugSource(
    provider: Provider,
    keyword: String,
    backend: SourceDebugBackend = nativeSourceDebug,
    emit: (SourceDebugStage) -> Unit
) {
    fun report(index:Int,outcome:DebugOutcome,detail:String) {
        val (stage,fields) = sourceDebugStageFields[index]
        emit(SourceDebugStage(stage, fields, outcome, detail))
    }
    fun skipAfter(index:Int) {
        for(i in index+1..sourceDebugStageFields.lastIndex)
            report(i,DebugOutcome.Skipped,"上一步未获得可继续测试的内容")
    }
    suspend fun <T> attempt(index:Int, operation:suspend ()->T):T? =
        try { operation() } catch(e:CancellationException) { throw e }
        catch (e:Exception) {
            val status=sourceFailureStatus(e.message)
            report(index,if(status=="失败")DebugOutcome.Fail else DebugOutcome.Warning,sourceDiagnostic(e.message))
            null
        }
    val searchIssue=withContext(Dispatchers.Default){provider.searchUnsupportedReason}
    if(searchIssue!=null) {
        report(0,DebugOutcome.Fail,searchIssue);skipAfter(0);return
    }
    val books=attempt(0){backend.search(provider,keyword.trim().ifBlank{"漫画"})}
    if(books==null){skipAfter(0);return}
    val book=books.firstOrNull()
    if(book==null){
        report(0,DebugOutcome.Warning,"未找到结果；请尝试该网站确实存在的作品名，或检查本阶段规则")
        skipAfter(0);return
    }
    report(0,DebugOutcome.Pass,"匹配 ${books.size} 部 · 样本：${book.title.take(80)}")
    if(book.cover.isBlank())
        report(1,DebugOutcome.Warning,if(provider["ruleSearchCoverUrl"].isBlank())"未配置可选封面规则" else "未提取到可访问封面地址")
    else if(attempt(1){backend.image(book.cover)}!=null)
        report(1,DebugOutcome.Pass,"封面图片响应正常")
    val readIssue=withContext(Dispatchers.Default){provider.readUnsupportedReason}
    if(readIssue!=null){
        // Structural failures identify the exact unsupported key in their diagnostic.
        val atPage=readIssue.contains("ruleBookContent")||readIssue.contains("图片需要专用解码器")
        if(atPage)report(2,DebugOutcome.Skipped,"需先修正画页规则，当前原生阅读器无法完整测试")
        report(if(atPage)3 else 2,DebugOutcome.Fail,readIssue)
        if(!atPage)skipAfter(2)
        return
    }
    val catalog=attempt(2){backend.catalog(provider,book)}
    if(catalog==null){skipAfter(2);return}
    val chapter=catalog.second.firstOrNull()
    if(chapter==null){
        report(2,DebugOutcome.Fail,"未提取到章节，检查章节列表和章节链接字段")
        skipAfter(2);return
    }
    report(2,DebugOutcome.Pass,"${catalog.second.size} 话 · 样本：${chapter.name.take(80)}")
    val pages=attempt(3){backend.pages(provider,catalog.first,chapter)} ?: return
    if(pages.isEmpty()){report(3,DebugOutcome.Fail,"未提取到画页地址");return}
    if(attempt(3){backend.image(pages.first())}!=null)
        report(3,DebugOutcome.Pass,"${pages.size} 页 · 首图图片响应正常")
}
