package cn.mist.reader

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.net.URLDecoder

/** Identity excludes provenance, not behavior. Conservatively distinct unknown fields
 * must never collapse two chapter/page variants. Length-framed map hashing is deterministic. */
internal fun sourceRuleIdentity(p: Provider): String =
    stableRulesFingerprint(p.rules.filterKeys {
        it !in setOf("sourceImportFormat","sourceImportNote","id","active","enabled","enable")
    })

internal fun isRetiredPlugin(p: Provider): Boolean =
    p.rules.keys.any { it.startsWith("mistPlugin",true) } ||
        p["format"].equals("mistplugin",true)

internal fun boundedSourceJson(raw: String): JsonElement {
    require(raw.length <= 16_000_000) { "图源文件过大" }
    var depth=0; var quoted=false; var escaped=false
    for((index,c) in raw.withIndex()) {
        if(index % 4096==0 && Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("已取消转换")
        if(quoted) {
            if(escaped)escaped=false else if(c=='\\')escaped=true else if(c=='"')quoted=false
        } else when(c) {
            '"'->quoted=true
            '[' ,'{'->require(++depth<=48) { "图源嵌套层级过多" }
            ']' ,'}'->require(--depth>=0) { "图源结构无效" }
        }
    }
    require(depth==0&&!quoted) { "图源结构无效" }
    val reader=JsonReader(StringReader(raw)).apply { strictness=Strictness.STRICT }
    val node=JsonParser.parseReader(reader)
    require(reader.peek()==JsonToken.END_DOCUMENT) { "图源末尾存在其他内容" }
    return node
}

data class NativeConversionEntry(
    val index:Int,val name:String,val format:String,val status:String,
    val search:Boolean=false,val discovery:Boolean=false,val catalog:Boolean=false,val pages:Boolean=false,
    val detail:String=""
)
data class NativeConversionReport(
    val total:Int,val staticComplete:Int,val partial:Int,val rejected:Int,val duplicates:Int,
    val entries:List<NativeConversionEntry>,val candidateJson:String,val candidateCount:Int
)
private val sensitiveField=Regex("(?i)(?:^|[^a-z0-9_])(?:authorization|auth|access[_-]?token|refresh[_-]?token|token|cookie|set-cookie|password|passwd|session(?:id)?|secret|api[_-]?key|signature|sig|credential|jwt)\\s*[\"']?\\s*[:=]|https?://[^/\\s?#]*@|\\b(?:bearer|basic)\\s+[a-z0-9+/=_-]{8,}")
private fun safeDeclaration(value:String):Boolean {
    if(value.length>65_536 || Provider.unsafe.containsMatchIn(value))return false
    var s=value
    repeat(3){
        if(sensitiveField.containsMatchIn(s))return false
        s=runCatching { URLDecoder.decode(s,"UTF-8") }.getOrDefault(s)
    }
    return true
}
private val portableRuleFields=setOf(
    "bookSourceName","bookSourceUrl","sourceName","sourceUrl","bookSourceType","sourceType","type",
    "sourceRemark","sourceGroup","bookSourceGroup","bookSourceComment","httpUserAgent",
    "ruleSearchUrl","ruleSearchMethod","ruleSearchBody","ruleSearchContentType","ruleSearchQueryMode","ruleSearchIndexPages",
    "ruleSearchList","ruleSearchName","ruleSearchNoteUrl","ruleSearchCoverUrl","ruleSearchAuthor",
    "ruleChapterUrl","ruleIntroduce","ruleChapterList","ruleChapterName","ruleContentUrl","ruleBookContent",
    "ruleChapterNextUrl","ruleContentNextUrl","ruleBookContentDecoder","ruleChapterUrlNext","ruleContentUrlNext",
    "searchUrl","searchList","searchName","searchBookUrl","searchCoverUrl","searchAuthor","chapterList","chapterName","chapterLink","bookContent",
    "ruleSearchBookList","ruleSearchBookName","ruleSearchBookUrl","ruleSearchDetailUrl","ruleSearchBookCoverUrl","ruleSearchBookAuthor",
    "ruleCatalogList","ruleCatalogName","ruleChapterLink","ruleChapterContentUrl","rulePageList","ruleImageList",
    "recommendUrl","rankUrl","categoryUrl","updateUrl","exploreUrl","findUrl","discoverUrl","discoveryUrl")
private val portableDiscoveryRule=Regex("rule(?:Recommend|Recommendation|Rank|Ranking|Category|Classification|Update|Latest|Find|Discover|Discovery|Explore)(?:Url|List|BookList|Name|BookName|BookTitle|NoteUrl|BookUrl|DetailUrl|InfoUrl|BookNoteUrl|BookDetailUrl|CoverUrl|Cover|BookCoverUrl|Author|BookAuthor)")
private val sensitiveKeyName=Regex("(?i)(?:login|password|passwd|token|cookie|authorization|credential|secret|signature|session|api[_-]?key|jslib|proxy)")
private fun sensitiveKey(key:String)=sensitiveKeyName.containsMatchIn(key)
private fun rawNeedsManualReview(node:JsonElement):Boolean = when {
    node.isJsonObject -> node.asJsonObject.entrySet().any { (key,v)->
        (sensitiveKey(key) &&
            v.toString().trim('"').lowercase() !in setOf("","false","0","null")) || rawNeedsManualReview(v)
    }
    node.isJsonArray -> node.asJsonArray.any(::rawNeedsManualReview)
    node.isJsonPrimitive -> node.asJsonPrimitive.isString && sensitiveField.containsMatchIn(node.asString)
    else -> false
}
private fun conversionRows(node:JsonElement):List<JsonElement> = when {
    node.isJsonArray -> node.asJsonArray.toList()
    node.isJsonObject && node.asJsonObject.get("format")?.toString()=="\"mist-source-pack\"" &&
        node.asJsonObject.get("sources")?.isJsonArray==true -> node.asJsonObject.getAsJsonArray("sources").toList()
    else -> listOf(node)
}
private fun nativeWrapper(p:Provider, original:JsonElement?):JsonObject? {
    if(!p.usable || isRetiredPlugin(p) || sourceDeclaredPreview(p) ||
        original?.let(::rawNeedsManualReview)==true) return null
    val rules=p.rules.filterKeys{it !in setOf("sourceImportFormat","sourceImportNote")}
    if(rules.size !in 1..256 || rules.any{(key,value)->key.length !in 1..100 ||
        (key !in portableRuleFields && !portableDiscoveryRule.matches(key)) || sensitiveKey(key) || !safeDeclaration(value)})return null
    val wrapper=JsonObject().apply {
        addProperty("format","mist-source");addProperty("version",2)
        add("rules",JsonObject().apply{rules.forEach{(key,value)->addProperty(key,value)}})
    }
    val roundtrip=importSourceBatch(wrapper.toString()).accepted.singleOrNull() ?: return null
    if(roundtrip.remoteIdentity!=p.remoteIdentity || !roundtrip.usable ||
        roundtrip.searchUsable!=p.searchUsable || roundtrip.discoveryUsable!=p.discoveryUsable ||
        roundtrip.catalogUsable!=p.catalogUsable || roundtrip.readUsable!=p.readUsable)return null
    return wrapper
}

/** No network or script execution. Conversion remains an explicit preview/export;
 * actual reading is shown only after separate runtime verification. */
fun analyzeNativeSourceConversion(raw:String):NativeConversionReport {
    val root=runCatching{boundedSourceJson(raw)}.getOrNull()
    val rows=root?.let(::conversionRows).orEmpty()
    val report=importSourceBatch(raw)
    val candidates=JsonArray()
    val entries=mutableListOf<NativeConversionEntry>()
    report.accepted.forEach { p->
        if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("已取消转换")
        val index=report.itemIndices[p.id] ?: 1
        val wrapper=nativeWrapper(p,rows.getOrNull(index-1))
        wrapper?.let(candidates::add)
        val reason=if(wrapper!=null)"通过静态转换；尚未联网校验"
            else if(p.usable)"静态完整，但存在无法安全导出的附加规则；需人工复核"
            else listOfNotNull(p.searchUnsupportedReason,p.catalogUnsupportedReason,p.readUnsupportedReason).distinct().joinToString("；")
        entries+=NativeConversionEntry(index,auditText(p.name,100),auditText(p["sourceImportFormat"],50),
            if(wrapper!=null)"原生候选" else if(p.usable)"待复核" else "部分支持",
            p.searchUsable,p.discoveryUsable,p.catalogUsable,p.readUsable,auditText(reason,220))
    }
    report.rejected.forEach{entries+=NativeConversionEntry(it.index,auditText(it.name,100),auditText(it.format,50),
        "待适配",detail=auditText(it.reason,220))}
    val present=entries.mapTo(hashSetOf()){it.index}
    (1..report.total).filterNot{it in present}.take(report.duplicateCount).forEach{
        entries+=NativeConversionEntry(it,"","","重复",detail="完全相同的规则身份")
    }
    val pack=JsonObject().apply {
        addProperty("format","mist-source-pack");addProperty("version",2);add("sources",candidates)
    }
    return NativeConversionReport(report.total,report.fullNative,report.catalogOnly+report.searchOnly,
        report.rejected.size,report.duplicateCount,entries.sortedBy{it.index},pack.toString(),candidates.size())
}

/** Local prompt only. User selects what to send to an AI; no source inputs are transmitted. */
fun nativeSourceAiPrompt(siteUrl:String="",siteDescription:String=""):String {
    val safeSite=if(safeDeclaration(siteUrl)&&siteUrl.length<=500&&!siteUrl.contains('?'))
        publicSourceWebsite(Provider(mapOf("bookSourceUrl" to siteUrl.trim()))).orEmpty() else ""
    require(siteUrl.isBlank() || safeSite.isNotBlank()) { "网站地址无效或含敏感参数" }
    return buildString {
        appendLine("请为雾漫创建严格 JSON 格式的声明式漫画图源，且仅使用你有权访问和分析的公开网页/响应。")
        if(safeSite.isNotEmpty())appendLine("站点：$safeSite")
        if(siteDescription.isNotBlank())appendLine("说明："+auditText(siteDescription,500))
        appendLine("输出 { \"format\":\"mist-source\", \"version\":2, \"rules\":{...} }。")
        appendLine("要求：bookSourceName, bookSourceUrl, bookSourceType=comic；搜索或推荐入口至少具备一种（如果只有搜索和阅读则无需推荐）；目录 ruleChapterList, ruleContentUrl；画页 ruleBookContent。")
        appendLine("规则结构示例（必须用经过验证的真实字段替换；fixture.invalid 只是测试占位，不是可用图源）：")
        appendLine("""{"format":"mist-source","version":2,"rules":{"bookSourceName":"示例","bookSourceUrl":"https://fixture.invalid/","bookSourceType":"comic","ruleSearchUrl":"/search?q={{key}}","ruleSearchList":"@css:.comic-card","ruleSearchName":"@css:h3@text","ruleSearchNoteUrl":"@css:a@href","ruleChapterList":"@css:.chapter-list a","ruleChapterName":"text","ruleContentUrl":"href","ruleBookContent":"@css:.reader-content img@src"}}""")
        appendLine("可选：ruleSearchCoverUrl, ruleSearchAuthor, ruleIntroduce, ruleChapterUrl, ruleChapterName, ruleChapterNextUrl, ruleContentNextUrl；推荐 ruleRecommendUrl, ruleRecommendList, ruleRecommendName, ruleRecommendNoteUrl。")
        appendLine("使用实际已确认的 CSS、XPath 或 JSONPath，搜索变量 {{key}}、{{page}}；不得猜测接口、嵌入脚本或执行任意代码，不得绕过登录、付费或访问限制。")
        append("仅提供公开结构示例，不要附带账户、Cookie、令牌、签名、作品内容。无法确认的字段请单列说明，不要宣称验证成功。")
    }
}

data class NativeFixtureCheck(val stage:String,val matched:Int,val detail:String)
/** Explicitly authorized inert HTML/JSON fixture re-analysis. Never fetches a URL or
 * executes the document. Caller supplies selectors and samples from an authorized source.
 * Success is a shape match only, not proof of full image/chapter availability. */
fun analyzeNativeSourceFixtures(candidateJson:String,searchFixture:String,catalogFixture:String,pageFixture:String):List<NativeFixtureCheck> {
    val p=importSourceBatch(candidateJson).accepted.singleOrNull()?.takeIf{it.usable&&!isRetiredPlugin(it)}
        ?: return listOf(NativeFixtureCheck("原生声明",0,"候选必须为一条静态完整声明"))
    fun structure(raw:String):Any? = runCatching {
        require(raw.length in 1..250_000){"结构样本大小无效"}
        if(raw.trimStart().startsWith("{")||raw.trimStart().startsWith("["))boundedSourceJson(raw)
        else org.jsoup.Jsoup.parse(raw,p.host).also {
            // Inert parse, not a browser runtime. Do not provide script contents as rule input.
            it.select("script,iframe,object,embed").remove()
        }
    }.getOrNull()
    fun check(stage:String,fixture:String,listKey:String,required:List<String>):NativeFixtureCheck {
        if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("已取消转换")
        val root=structure(fixture) ?: return NativeFixtureCheck(stage,0,"缺少或无法解析结构样本")
        val rows=Rules.values(root,p[listKey],true).take(50)
        val count=rows.count { node -> required.all { key ->
            val rule=if(key=="ruleContentUrl")p.contentUrlRule else p[key]
            Rules.value(node,rule,pageUrl=p.host).isNotBlank()
        } }
        return NativeFixtureCheck(stage,count,if(count>0)"样本结构匹配，未联网确认" else "样本未匹配所需字段")
    }
    val pages=structure(pageFixture)
    val pageCount=pages?.let{Rules.values(it,p["ruleBookContent"]).take(50).count { value ->
        absolute(p.host,value.toString()).isNotBlank()
    }} ?: 0
    return listOf(check("搜索",searchFixture,"ruleSearchList",listOf("ruleSearchName","ruleSearchNoteUrl")),
        check("目录",catalogFixture,"ruleChapterList",listOf("ruleContentUrl")),
        NativeFixtureCheck("画页",pageCount,if(pageCount>0)"样本地址匹配，未下载或确认图片" else "样本未匹配可用地址"))
}

data class NativeSiteRebuildTarget(val index:Int,val name:String,val website:String,val detail:String)
data class NativeSiteFixtureResponse(val finalUrl:String,val body:String)

/** Only suggest exact origin of rows that failed full static import. This is local
 * preview metadata, not a network scan. Explicit user authorization is still needed. */
fun nativeSiteRebuildTargets(raw:String,report:SourceImportBatch=importSourceBatch(raw)):List<NativeSiteRebuildTarget> {
    val root=runCatching{boundedSourceJson(raw)}.getOrNull() ?: return emptyList()
    val rows=conversionRows(root)
    val incomplete=report.rejected.mapTo(hashSetOf()){it.index}
    report.accepted.filterNot{it.usable}.forEach{p->report.itemIndices[p.id]?.let(incomplete::add)}
    return rows.mapIndexedNotNull { i,row ->
        if(i+1 !in incomplete || !row.isJsonObject)return@mapIndexedNotNull null
        val top=row.asJsonObject
        if(top.keySet().any{it.startsWith("mistPlugin",true)} || top.get("format")?.toString()=="\"mistplugin\"" || rawNeedsManualReview(top))
            return@mapIndexedNotNull null
        val rules=top.get("rules")?.takeIf{it.isJsonObject}?.asJsonObject
        val config=top.get("config")?.takeIf{it.isJsonObject}?.asJsonObject
        fun field(o:JsonObject?,vararg keys:String):String?=keys.firstNotNullOfOrNull{key->
            o?.get(key)?.takeIf{it.isJsonPrimitive&&it.asJsonPrimitive.isString}?.asString
        }
        val name=field(top,"bookSourceName","sourceName","name") ?: field(rules,"bookSourceName","sourceName") ?: field(config,"name").orEmpty()
        val url=field(top,"bookSourceUrl","sourceUrl","host") ?: field(rules,"bookSourceUrl","sourceUrl") ?: field(config,"host") ?: return@mapIndexedNotNull null
        val origin=safeFixtureUrl(url) ?: return@mapIndexedNotNull null
        NativeSiteRebuildTarget(i+1,auditText(name,100),origin,"只提供原站地址；须确认公开结构后人工制源")
    }.distinctBy{it.website}.take(100)
}

private fun safeFixtureUrl(raw:String):String? {
    if(raw.length !in 1..2048 || !safeDeclaration(raw))return null
    val sanitized=publicSourceWebsite(Provider(mapOf("bookSourceUrl" to raw))) ?: return null
    val uri=runCatching{java.net.URI(sanitized)}.getOrNull() ?: return null
    // A public HTML document address, not a credential/signature-bearing API.
    if(uri.scheme!="https" || uri.userInfo!=null || uri.fragment!=null || uri.rawQuery!=null)return null
    return sanitized
}
private fun fixtureOrigin(raw:String):String?=runCatching{
    val u=java.net.URI(raw)
    "${u.scheme}://${u.host}:${if(u.port<0)443 else u.port}"
}.getOrNull()

/** Caller must independently authorize each explicit document URL and provide a
 * bounded, safe GET implementation that validates DNS and every redirect before I/O.
 * Only three URLs on the confirmed origin; no discovered-link traversal, headers,
 * authentication, scripts, cookies, signing, or guessed endpoints. */
fun checkAuthorizedSiteFixtures(
    authorized:Boolean,site:String,candidateJson:String,searchUrl:String,catalogUrl:String,pageUrl:String,
    fetch:(String,Int)->NativeSiteFixtureResponse
):List<NativeFixtureCheck> {
    require(authorized){"请先确认允许访问公开结构样本"}
    val origin=safeFixtureUrl(site)?.let(::fixtureOrigin) ?: error("仅支持安全 HTTPS 公开结构样本")
    val candidate=importSourceBatch(candidateJson).accepted.singleOrNull()?.takeIf{it.usable&&!isRetiredPlugin(it)}
        ?: error("需要一条静态完整的原生候选")
    require(safeFixtureUrl(candidate.host)?.let(::fixtureOrigin)==origin){"候选与确认站点不一致"}
    val urls=listOf(searchUrl,catalogUrl,pageUrl).map{ raw->
        val safe=safeFixtureUrl(raw) ?: error("样本地址无效或含敏感参数")
        require(fixtureOrigin(safe)==origin){"样本地址不在确认站点"}
        safe
    }
    val documents=urls.map{url->
        if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("已取消结构分析")
        val response=fetch(url,250_000)
        require(safeFixtureUrl(response.finalUrl)?.let(::fixtureOrigin)==origin && response.body.length<=250_000){"返回样本不在确认站点或超出限制"}
        response.body
    }
    return analyzeNativeSourceFixtures(candidateJson,documents[0],documents[1],documents[2])
}

/** Preserve incompatibility without persisting sensitive or executable foreign text.
 * Hashes keep unsupported variants distinct; no untrusted script is ever evaluated.
 * Keep already-compiled, strict native declaration syntax intact. */
internal fun sanitizeImportedProvider(p:Provider):Provider {
    var omitted=false
    val fields=p.rules.mapValues { (key,value)->
        val sensitiveKey=sensitiveKey(key)
        if(sensitiveKey || !safeDeclaration(value)) {
            omitted=true
            val fallback=if(key.startsWith("rule")&&!sensitiveKey&&!sensitiveField.containsMatchIn(value)&&value.length<=65536)
                compiledSafeImportFallback(value)?.takeIf(::safeDeclaration) else null
            val hash=stableRulesFingerprint(mapOf(key to value))
            when {
                fallback!=null->fallback
                Regex(":_\\w+_").containsMatchIn(value)->":_unsupported_${hash}_"
                sensitiveKey||sensitiveField.containsMatchIn(value)->"@js:unsupported-credential-"+hash
                value.length>65_536->"@js:unsupported-limit-"+hash
                else->"@js:unsupported-import-"+hash
            }
        } else value
    }.toMutableMap()
    if(omitted)fields["sourceImportNote"]="已隔离不支持的脚本、敏感或超长字段；相关能力待适配"
    return p.copy(rules=fields)
}

data class NativeSourcePackExport(val json:String,val exported:Int,val skipped:Int)
/** Export eligible static original declarations only; legacy plugin records and
 * unresolved/sensitive rules are retained in local backup, never in portable pack. */
fun exportNativeSourcePackReport(items:List<Provider>):NativeSourcePackExport {
    require(items.size<=12_000){"图源条目超过限制"}
    val sources=JsonArray()
    items.distinctBy{it.remoteIdentity}.forEach{p->
        if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("已取消转换")
        nativeWrapper(p,null)?.let(sources::add)
    }
    val pack=JsonObject().apply{addProperty("format","mist-source-pack");addProperty("version",2);add("sources",sources)}
    return NativeSourcePackExport(pack.toString(),sources.size(),items.size-sources.size())
}
fun exportNativeSourcePack(items:List<Provider>):String=exportNativeSourcePackReport(items).json

/** An old stored local ID may coincide with a new fingerprint after migration.
 * Never overwrite a different record, even in that exceptional case. */
internal fun allocateSourceLocalId(p:Provider,existing:Map<String,Provider>):String {
    val base=p.remoteIdentity
    for(index in 0..existing.size) {
        val id=if(index==0)base else "$base|variant-$index"
        if(p.validStableSourceId(id) && existing[id]?.remoteIdentity?.let{it==base}!=false)return id
    }
    error("无法分配独立图源身份")
}
