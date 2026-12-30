package cn.mist.reader

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.Normalizer
import java.util.Locale
import javax.net.ssl.SSLException
import com.google.gson.JsonElement
import org.jsoup.nodes.Element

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
    fun pipeline(step:Int,operation:String,input:Int,output:Int) {
        // The parser only accepts a closed vocabulary; never emit rule text or data.
        sink.get()?.invoke("原生流程 第 $step 步 $operation · " +
            if(output<0) "失败（输入 $input）" else "$input → $output")
    }
    fun publicFlow(step:Int,bound:Int,requested:Boolean) {
        sink.get()?.invoke("公开请求 第 $step 步 · 绑定 $bound 项 · " + if(requested) "读取响应" else "仅绑定")
    }
    fun selection(matched:Int,valid:Int,returned:Int) {
        sink.get()?.invoke("选择器匹配 $matched 项 · 有效 $valid 项 · 返回 $returned 项")
    }
}

/** Inspect only explicit, chapter-scoped notices. Generic VIP ads, navigation,
 * login buttons, entire text of a work, and hidden elements are not access evidence.
 * Reading rules must never use these signals to seek another hidden endpoint. */
private val chapterLockedNotice=Regex("(?i)^(?:(?:本|当前|此)(?:章节|话|章|集)|该章节|this (?:chapter|episode))[^。！!；;]{0,30}(?:付费|需购买|需要购买|购买后|待解锁|需解锁|锁定|付費|購買|解鎖|requires (?:payment|purchase)|paid chapter)|^(?:购买本(?:章节|话)|购买当前(?:章节|话)|解锁本(?:章节|话)|付费后(?:可|继续)?阅读|purchase this (?:chapter|episode)|unlock this (?:chapter|episode))")
private val chapterLoginNotice=Regex("(?i)^(?:(?:本|当前|此)(?:章节|话|章|集)|该章节|this (?:chapter|episode))[^。！!；;]{0,25}(?:需登录|需要登录|登录后|需登入|requires sign.in|requires login)|^(?:请登录后(?:阅读|观看)本(?:章节|话)|登录后(?:阅读|观看)本(?:章节|话)|sign in to read this (?:chapter|episode))")

internal fun detectSourcePageRestriction(node:Any):SourcePageResult? {
    fun classify(raw:String):SourcePageResult? {
        val text=raw.trim().replace(Regex("\\s+")," ")
        if(text.isBlank() || text.length>96)return null
        // Explicit negations are not restrictions.
        if(listOf("不需要","无需","免费阅读","不收费","not required","no payment").any{it in text.lowercase(Locale.ROOT)})return null
        return when {
            chapterLoginNotice.containsMatchIn(text)->SourcePageResult.AccountRequired
            chapterLockedNotice.containsMatchIn(text)->SourcePageResult.Locked
            else->null
        }
    }
    if(node is Element) {
        // Bound inspection and prefer leaf notices, including visible button text.
        // No script execution, OCR, image metadata guesses or raw response retention.
        for(el in node.select("body p, body div, body span, body h1, body h2, body h3, body button, body [role=alert], body img[alt]").asSequence().take(4000)){
            if(el.childrenSize()>0 && el.ownText().isBlank())continue
            if(el.parents().any{parent->parent.tagName() in setOf("script","style","nav","header","footer","template","noscript","aside") ||
                    parent.hasAttr("hidden") || parent.attr("aria-hidden")=="true" ||
                    parent.attr("style").lowercase(Locale.ROOT).replace(" ","").contains("display:none")})continue
            if(el.hasAttr("hidden") || el.attr("aria-hidden")=="true" ||
                el.attr("style").lowercase(Locale.ROOT).replace(" ","").contains("display:none"))continue
            classify(if(el.tagName()=="img")el.attr("alt") else el.ownText())?.let{return it}
        }
    }
    if(node is JsonElement && node.isJsonObject) {
        // A designated top-level access state or error message, not arbitrary
        // synopsis/descriptions, is suitable evidence.
        val obj=node.asJsonObject
        // Only explicit response-scoped requirements; a VIP badge or paid
        // field is not itself evidence of denial. A paid item might be entitled.
        fun required(key:String)=obj.get(key)?.let{it.isJsonPrimitive&&it.asJsonPrimitive.isBoolean&&it.asBoolean}==true
        if(listOf("requiresLogin","loginRequired","mustLogin","requiresSignIn").any(::required))return SourcePageResult.AccountRequired
        if(listOf("requiresPurchase","purchaseRequired","requiresPayment","isLocked","isPaywalled").any(::required))return SourcePageResult.Locked
        for(key in listOf("message","msg","errorMessage","error","notice","chapterNotice")){
            val v=obj.get(key) ?: continue
            if(v.isJsonPrimitive && v.asJsonPrimitive.isString)classify(v.asString)?.let{return it}
        }
    }
    return null
}

/** Source-provided metadata expressly says the adapter only exposes a preview. */
internal fun sourceDeclaredPreview(p:Provider):Boolean {
    val label=(p.name+" "+p["sourceRemark"]+" "+p["bookSourceComment"]).take(2000)
    return listOf("网页预览","公开预览","仅提供预览","仅支持预览","仅为预览","不代表完整版","试读版").any{it in label}
}

/** User-visible import audit stores bounded summaries only, never source rule payloads or addresses. */
data class SourceImportAuditEntry(val index:Int,val name:String,val format:String,val result:String,val detail:String)
data class SourceImportAudit(val time:Long,val phase:String,val summary:String,val total:Int,
    val entries:List<SourceImportAuditEntry>,val reasonCounts:Map<String,Int> = emptyMap())

private val auditRedaction=Regex("(?i)https?://[^\\s；，]+|Bearer[ \\t]+[^\\s；，]+|(?:cookie|authorization|access[_-]?token|token|password|passwd|secret|api[_-]?key)\\s*[:=]\\s*[^\\s；，]+")
internal fun auditText(raw:String,limit:Int):String =
    auditRedaction.replace(raw.filterNot(Char::isISOControl),"[已隐藏]").take(limit)

private const val IMPORT_AUDIT_LATEST_LIMIT=12_000
private const val IMPORT_AUDIT_HISTORICAL_LIMIT=500

/** Categorize reasons without storing original scripts, addresses or credentials. */
internal fun sourceImportReasonCategory(reason:String):String {
    val text=reason.lowercase(Locale.ROOT)
    return when {
        listOf("登录","授权","凭据","访问限制","权限").any{it in text}->"授权或访问限制"
        listOf("专用解码","解码器","加密","专用编码").any{it in text}->"专用编码或解码"
        listOf("脚本","专用桥接","js:","javascript").any{it in text}->"专用脚本"
        listOf("网络","超时","域名","证书","无法连接").any{it in text}->"网络或站点"
        listOf("缺少","未提供","未找到","无可用").any{it in text}->"缺少必要规则"
        listOf("格式","不是","版本","类型","结构").any{it in text}->"格式或版本"
        else->"其他规则不兼容"
    }
}

internal fun compactImportAudit(records:List<SourceImportAudit>):List<SourceImportAudit> =
    records.take(5).mapIndexed{index,audit->audit.copy(entries=audit.entries.take(
        if(index==0)IMPORT_AUDIT_LATEST_LIMIT else IMPORT_AUDIT_HISTORICAL_LIMIT))}

internal fun importAudit(report:SourceImportBatch,existing:List<Provider>,time:Long,phase:String,summary:String=report.summary(existing)):SourceImportAudit {
    val existingIdentities=existing.mapTo(hashSetOf()){it.remoteIdentity}
    val accepted=report.accepted.map { p ->
        val format=p["sourceImportFormat"].ifBlank{if(isRetiredPlugin(p))"不支持的旧格式" else "原生规则"}
        SourceImportAuditEntry(report.itemIndices[p.id] ?: 0,auditText(p.name,100),auditText(format,50),
            if(phase!="订阅刷新"&&p.remoteIdentity in existingIdentities)"库内重复" else if(p.usable)"可导入" else "仅资料",
            ("搜索 ${if(p.searchUsable)"支持" else "无"} · 发现 ${if(p.discoveryUsable)"支持" else "无"} · 目录 ${if(p.catalogUsable)"支持" else "无"} · 画页 ${if(p.readUsable)"支持" else "无"}"+p["sourceImportNote"].takeIf{it.isNotBlank()}?.let{" · "+auditText(it,140)}.orEmpty()).take(220))
    }
    val rejected=report.rejected.map { i -> SourceImportAuditEntry(i.index,auditText(i.name,100),auditText(i.format,50),
        "待适配",auditText(i.reason,220)) }
    return SourceImportAudit(time,phase,auditText(summary,300),report.total,
        (accepted+rejected).sortedBy{it.index}.take(IMPORT_AUDIT_LATEST_LIMIT),
        report.rejected.groupingBy{sourceImportReasonCategory(it.reason)}.eachCount())
}

internal fun validatedImportAudit(raw:String?):List<SourceImportAudit> = runCatching {
    val root=com.google.gson.JsonParser.parseString(raw ?: "[]")
    if(!root.isJsonArray)return@runCatching emptyList()
    root.asJsonArray.take(5).mapIndexedNotNull { index,node ->
        runCatching {
            val o=node.asJsonObject
            val phase=o.get("phase").asString
            if(phase !in setOf("预览","已保存","已取消","失败","订阅刷新"))return@mapIndexedNotNull null
            val entries=o.getAsJsonArray("entries").take(if(index==0)IMPORT_AUDIT_LATEST_LIMIT else IMPORT_AUDIT_HISTORICAL_LIMIT).mapNotNull { item -> runCatching {
                val a=item.asJsonObject
                val result=a.get("result").asString
                if(result !in setOf("可导入","仅资料","待适配","库内重复"))null
                else SourceImportAuditEntry(a.get("index").asInt.coerceIn(0,12000),auditText(a.get("name").asString,100),
                    auditText(a.get("format").asString,50),result,auditText(a.get("detail").asString,220))
            }.getOrNull() }
            val known=setOf("授权或访问限制","专用编码或解码","专用脚本","网络或站点","缺少必要规则","格式或版本","其他规则不兼容")
            val reasonCounts=o.get("reasonCounts")?.takeIf{it.isJsonObject}?.asJsonObject?.entrySet()
                ?.filter{it.key in known}?.mapNotNull{entry->runCatching{entry.key to entry.value.asInt.coerceIn(0,IMPORT_AUDIT_LATEST_LIMIT)}.getOrNull()}?.toMap()
                ?: entries.filter{it.result=="待适配"}.groupingBy{sourceImportReasonCategory(it.detail)}.eachCount()
            SourceImportAudit(o.get("time").asLong.coerceAtLeast(0),phase,auditText(o.get("summary").asString,300),
                o.get("total").asInt.coerceIn(0,12000),entries,reasonCounts)
        }.getOrNull()
    }
}.getOrDefault(emptyList())

/** Durable deletion keeps sanitized historical evidence, never a live health row
 * for some other source or rule revision. Store bounded recent records only. */
data class SourceHealthArchive(val name:String,val archivedAt:Long,val reason:String,val health:SourceHealth)

private const val SOURCE_HEALTH_ARCHIVE_LIMIT=40
internal fun sanitizedHealthArchive(name:String,health:SourceHealth,now:Long,reason:String):SourceHealthArchive {
    fun stages(rows:List<SourceHealthStage>)=rows.takeLast(16).map{it.copy(detail=auditText(it.detail,150))}
    return SourceHealthArchive(auditText(name,100),now.coerceAtLeast(0),reason,
        health.copy(detail=auditText(health.detail,300),fingerprint="",stages=stages(health.stages),
            attempts=health.attempts.takeLast(2).map{it.copy(detail=auditText(it.detail,300),stages=stages(it.stages))}))
}
internal fun archiveObsoleteSourceHealth(old:List<Provider>,next:List<Provider>,health:Map<String,SourceHealth>,
    previous:List<SourceHealthArchive>,now:Long):List<SourceHealthArchive> {
    val byId=next.associateBy{it.id}
    val added=old.mapNotNull{p->
        val h=health[p.id]?.takeIf{it.fingerprint==effectiveSourceFingerprint(p.rules)} ?: return@mapNotNull null
        val updated=byId[p.id]
        if(updated!=null&&sameEffectiveSourceRules(updated.rules,p.rules))return@mapNotNull null
        sanitizedHealthArchive(p.name,h,now,if(updated==null)"已删除" else "规则已更新")
    }
    if(added.isEmpty())return previous
    return (added+previous).take(SOURCE_HEALTH_ARCHIVE_LIMIT)
}

internal fun validatedHealthArchive(raw:String?):List<SourceHealthArchive> = runCatching {
    val root=com.google.gson.JsonParser.parseString(raw ?: "[]")
    if(!root.isJsonArray)return@runCatching emptyList()
    root.asJsonArray.take(SOURCE_HEALTH_ARCHIVE_LIMIT).mapNotNull{row->runCatching {
        val obj=row.asJsonObject
        val reason=obj.get("reason").asString
        if(reason !in setOf("已删除","规则已更新"))return@mapNotNull null
        val h=validatedHealthNode(obj.getAsJsonObject("health"),"") ?: return@mapNotNull null
        sanitizedHealthArchive(obj.get("name").asString,h,obj.get("archivedAt").asLong,reason)
    }.getOrNull()}
}.getOrDefault(emptyList())
