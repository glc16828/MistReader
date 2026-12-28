package cn.mist.reader

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.Normalizer
import java.util.Locale
import javax.net.ssl.SSLException

internal fun normalizeIndexText(text:String):String =
    Normalizer.normalize(text.take(1024), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).filterNot { it.isWhitespace() }

/** Diagnostic events exist only for an active debugger. Never record URLs, body snippets,
 * request headers, query keywords, hostnames, credentials or raw exception messages. */
internal object SourceNetworkTrace {
    private val sink=ThreadLocal<((String)->Unit)?>()
    fun <T> track(observer:((String)->Unit)?,operation:()->T):T {
        val previous=sink.get()
        if(observer==null)sink.remove()else sink.set(observer)
        return try{operation()}finally{
            if(previous==null)sink.remove()else sink.set(previous)
        }
    }

    fun http(code:Int,declaredType:String?,redirected:Boolean) {
        val type=declaredType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        val kind=when {
            type=="text/html" || type=="application/xhtml+xml" -> "HTML"
            type=="application/json" || type.endsWith("+json") -> "JSON"
            type.startsWith("image/") -> "图片"
            type.startsWith("text/") -> "文本"
            else -> "其他"
        }
        sink.get()?.invoke("HTTP $code · $kind"+ (if(redirected) " · 已重定向" else ""))
    }
    fun failure(e:IOException) {
        val category=when(e){
            is UnknownHostException->"DNS 或公网地址校验失败"
            is SSLException->"TLS/证书失败"
            is SocketTimeoutException->"超时"
            is ConnectException->"连接失败"
            else->"网络传输失败"
        }
        sink.get()?.invoke(category)
    }
    fun body(bytes:Int,json:Boolean){sink.get()?.invoke("响应 ${bytes} B · 解析为 "+ (if(json) "JSON" else "HTML"))}
    fun selection(matched:Int,valid:Int,returned:Int) {
        sink.get()?.invoke("选择器匹配 $matched 项 · 有效 $valid 项 · 返回 $returned 项")
    }
}

/** User-visible import audit stores bounded summaries only, never source rule payloads or addresses. */
data class SourceImportAuditEntry(val index:Int,val name:String,val format:String,val result:String,val detail:String)
data class SourceImportAudit(val time:Long,val phase:String,val summary:String,val total:Int,
    val entries:List<SourceImportAuditEntry>)

internal fun auditText(raw:String,limit:Int):String =
    Regex("(?i)https?://[^\\s；，]+|Bearer[ \\t]+[^\\s；，]+")
        .replace(raw.filterNot(Char::isISOControl),"[已隐藏]").take(limit)

internal fun importAudit(report:SourceImportBatch,existing:List<Provider>,time:Long,phase:String):SourceImportAudit {
    val accepted=report.accepted.map { p ->
        val format=p["sourceImportFormat"].ifBlank{if(p["mistPluginId"].isNotBlank())"雾漫插件" else "原生规则"}
        SourceImportAuditEntry(report.itemIndices[p.id] ?: 0,auditText(p.name,100),auditText(format,50),
            if(p.usable)"可导入" else "仅资料",
            "搜索 ${if(p.searchUsable)"支持" else "无"} · 发现 ${if(p.discoveryUsable)"支持" else "无"} · 目录 ${if(p.catalogUsable)"支持" else "无"} · 画页 ${if(p.readUsable)"支持" else "无"}")
    }
    val rejected=report.rejected.map { i -> SourceImportAuditEntry(i.index,auditText(i.name,100),auditText(i.format,50),
        "待适配",auditText(i.reason,220)) }
    return SourceImportAudit(time,phase,auditText(report.summary(existing),300),report.total,
        (accepted+rejected).sortedBy{it.index}.take(1000))
}

internal fun validatedImportAudit(raw:String?):List<SourceImportAudit> = runCatching {
    val root=com.google.gson.JsonParser.parseString(raw ?: "[]")
    if(!root.isJsonArray)return@runCatching emptyList()
    root.asJsonArray.take(5).mapNotNull { node ->
        runCatching {
            val o=node.asJsonObject
            val phase=o.get("phase").asString
            if(phase !in setOf("预览","已保存","已取消","失败","订阅刷新"))return@mapNotNull null
            val entries=o.getAsJsonArray("entries").take(1000).mapNotNull { item -> runCatching {
                val a=item.asJsonObject
                val result=a.get("result").asString
                if(result !in setOf("可导入","仅资料","待适配"))null
                else SourceImportAuditEntry(a.get("index").asInt.coerceIn(0,12000),auditText(a.get("name").asString,100),
                    auditText(a.get("format").asString,50),result,auditText(a.get("detail").asString,220))
            }.getOrNull() }
            SourceImportAudit(o.get("time").asLong.coerceAtLeast(0),phase,auditText(o.get("summary").asString,300),
                o.get("total").asInt.coerceIn(0,12000),entries)
        }.getOrNull()
    }
}.getOrDefault(emptyList())
