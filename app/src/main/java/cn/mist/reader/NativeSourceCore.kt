package cn.mist.reader

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.net.URLDecoder

internal val localSourcePresentationKeys=setOf("bookSourceDisplayName","sourceDisplayGroup","sourceDisplayRemark","sourceDisplayPinned")
/** Keep this legacy evidence hash stable for installed health records. Equivalent imports
 * do not replace bytes, so provenance/alias-only changes need no evidence migration. */
internal fun effectiveSourceFingerprint(rules:Map<String,String>):String =
    stableRulesFingerprint(rules.filterKeys{it !in localSourcePresentationKeys})
internal fun retainLocalSourcePresentation(incoming:Provider,old:Provider?):Provider =
    if(old==null)incoming else incoming.copy(rules=incoming.rules+old.rules.filterKeys{it in localSourcePresentationKeys})

private val sourceIdentityExcludedKeys=setOf("sourceImportFormat","sourceImportNote","id","active","enabled","enable")+localSourcePresentationKeys
// Only exact aliases used by Provider.get. Never infer equivalence of URL spelling,
// selector expressions, source comments, access notes, request/paging or discovery rules.
internal val editableSourceAliases=mapOf(
    "bookSourceName" to listOf("sourceName"), "bookSourceUrl" to listOf("sourceUrl"),
    "ruleSearchUrl" to listOf("searchUrl"), "ruleSearchList" to listOf("ruleSearchBookList","searchList"),
    "ruleSearchName" to listOf("ruleSearchBookName","searchName"),
    "ruleSearchNoteUrl" to listOf("ruleSearchBookUrl","ruleSearchDetailUrl","searchBookUrl"),
    "ruleSearchCoverUrl" to listOf("ruleSearchBookCoverUrl","searchCoverUrl"),
    "ruleSearchAuthor" to listOf("ruleSearchBookAuthor","searchAuthor"),
    "ruleChapterList" to listOf("ruleCatalogList","chapterList"), "ruleChapterName" to listOf("ruleCatalogName","chapterName"),
    "ruleContentUrl" to listOf("ruleChapterLink","ruleChapterContentUrl","chapterLink"),
    "ruleBookContent" to listOf("rulePageList","ruleImageList","bookContent"),
    "ruleChapterNextUrl" to listOf("ruleChapterUrlNext"), "ruleContentNextUrl" to listOf("ruleContentUrlNext"))
internal fun canonicalSourceRules(rules:Map<String,String>):Map<String,String> {
    val p=Provider(rules)
    val result=rules.filter{(key,value)->key !in sourceIdentityExcludedKeys &&
        !(value.isBlank()&&key.startsWith("rule")&&(key in portableRuleFields||portableDiscoveryRule.matches(key)))}.toMutableMap()
    for((key,aliases) in editableSourceAliases){
        val value=p[key]
        if(value.isNotBlank())result[key]=value else result.remove(key)
        // Keep conflicting or unsupported shadowed values; the conservative
        // alternative is a separate variant rather than silently losing rules.
        for(alias in aliases)if(result[alias].isNullOrBlank()||result[alias]==value)result.remove(alias)
    }
    return result
}
internal fun sourceRuleIdentity(p:Provider):String=stableRulesFingerprint(canonicalSourceRules(p.rules))
internal fun sameEffectiveSourceRules(first:Map<String,String>?,second:Map<String,String>):Boolean =
    first==second || (first!=null && canonicalSourceRules(first)==canonicalSourceRules(second))

/** Actual edits only; clearing removes aliases as well, preventing hidden fallback. */
internal fun editedSourceRules(p:Provider,drafts:Map<String,String>):Provider {
    val changed=drafts.filter{(key,value)->value!=p[key]}
    if(changed.isEmpty())return p
    val rules=p.rules.toMutableMap()
    changed.forEach{(key,value)->
        rules.remove(key)
        editableSourceAliases[key].orEmpty().forEach(rules::remove)
        if(value.isNotBlank())rules[key]=value
    }
    return p.copy(rules=rules,stableId=p.id)
}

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

private val sensitiveField=Regex("(?i)(?:^|[^a-z0-9_])(?:authorization|auth|access[_-]?token|refresh[_-]?token|token|cookie|set-cookie|password|passwd|session(?:id)?|secret|api[_-]?key|signature|sig|credential|jwt)\\s*[\"']?\\s*[:=]|https?://[^/\\s?#]*@|\\b(?:bearer|basic)\\s+[a-z0-9+/=_-]{8,}")
internal fun safeDeclaration(value:String):Boolean {
    if(value.length>65_536 || Provider.unsafe.containsMatchIn(value))return false
    var s=value
    repeat(3){
        if(sensitiveField.containsMatchIn(s))return false
        // Re-scanning identical text cannot reveal another encoding layer. Most
        // ordinary selectors and descriptions never need URLDecoder.
        if('%' !in s && '+' !in s)return true
        val decoded=runCatching { URLDecoder.decode(s,"UTF-8") }.getOrDefault(s)
        if(decoded==s)return true
        s=decoded
    }
    return true
}

/** Memo for this one import only. Safe checks are deterministic; don't retain
 * rejected declarations or let large/bulk input create an unbounded cache. */
internal class SourceDeclarationSafetyMemo {
    private val valid=HashSet<String>()
    fun isSafe(value:String):Boolean {
        if(value in valid)return true
        val safe=safeDeclaration(value)
        if(safe&&value.length<=4096&&valid.size<512)valid.add(value)
        return safe
    }
}
// Fixed, non-executable metadata emitted by legacy source importers. Preserve
// safe scalar values (including test keyword) so the existing full identity
// remains unchanged; unknown declarations still fail closed.
internal val portableLegacyMetadata502=setOf("checkKeyWord","checkKeyword","sourceTestKeyword",
    "ruleTestKeyword","testKeyword","customOrder","bookSourceOrder","weight","lastUpdateTime",
    "respondTime","bookSourceEnabled","enabledExplore","enableExplore","serialNumber","version")
internal val portableRuleFields=portableLegacyMetadata502+setOf(
    "bookSourceDisplayName","sourceDisplayGroup","sourceDisplayRemark","sourceDisplayPinned","bookSourceName","bookSourceUrl","sourceName","sourceUrl","bookSourceType","sourceType","type",
    "sourceRemark","sourceGroup","bookSourceGroup","bookSourceComment","httpUserAgent",
    "ruleSearchRequestSteps","ruleChapterRequestSteps","ruleContentRequestSteps","ruleSearchPaging","ruleChapterPaging","ruleContentPaging","ruleImageResolve","ruleSearchNextUrl","rulePageRender","ruleHydrationScript","ruleHydrationBinding","ruleHydrationArray","ruleSearchUrl","ruleSearchMethod","ruleSearchBody","ruleSearchContentType","ruleSearchQueryMode","ruleSearchIndexPages",
    "ruleSearchList","ruleSearchName","ruleSearchNoteUrl","ruleSearchCoverUrl","ruleSearchAuthor",
    "ruleChapterUrl","ruleIntroduce","ruleChapterList","ruleChapterName","ruleContentUrl","ruleBookContent",
    "ruleChapterNextUrl","ruleContentNextUrl","ruleBookContentDecoder","ruleChapterUrlNext","ruleContentUrlNext",
    "searchUrl","searchList","searchName","searchBookUrl","searchCoverUrl","searchAuthor","chapterList","chapterName","chapterLink","bookContent",
    "ruleSearchBookList","ruleSearchBookName","ruleSearchBookUrl","ruleSearchDetailUrl","ruleSearchBookCoverUrl","ruleSearchBookAuthor",
    "ruleCatalogList","ruleCatalogName","ruleChapterLink","ruleChapterContentUrl","rulePageList","ruleImageList",
    "recommendUrl","rankUrl","categoryUrl","updateUrl","exploreUrl","findUrl","discoverUrl","discoveryUrl")
internal val portableDiscoveryRule=Regex("rule(?:Recommend|Recommendation|Rank|Ranking|Category|Classification|Update|Latest|Find|Discover|Discovery|Explore)(?:Url|NextUrl|Paging|RequestSteps|List|BookList|Name|BookName|BookTitle|NoteUrl|BookUrl|DetailUrl|InfoUrl|BookNoteUrl|BookDetailUrl|CoverUrl|Cover|BookCoverUrl|Author|BookAuthor)")
/** Similarity is for explanation only, never identity or automatic merging.
 * Unknown declarations and access hints remain in the exact fingerprint. */
internal fun suspectedSourceKey(p:Provider):String = stableRulesFingerprint(
    canonicalSourceRules(p.rules).filter { (key,value)->
        value.isNotBlank() && (key=="bookSourceName"||key=="bookSourceUrl"||key=="httpUserAgent"||
            key.startsWith("rule")&&(key in portableRuleFields||portableDiscoveryRule.matches(key))||
            key in setOf("recommendUrl","rankUrl","categoryUrl","updateUrl","exploreUrl","findUrl","discoverUrl","discoveryUrl"))
    })
private val sensitiveKeyName=Regex("(?i)(?:login|password|passwd|token|cookie|authorization|credential|secret|signature|session|api[_-]?key|jslib|proxy)")
private fun sensitiveKey(key:String)=sensitiveKeyName.containsMatchIn(key)
private data class NativeWrapperResult502(val wrapper:JsonObject?,val reason:String="")
private fun nativeWrapper(p:Provider):NativeWrapperResult502 {
    fun blocked(reason:String)=NativeWrapperResult502(null,reason)
    if(isRetiredPlugin(p))return blocked("旧插件格式")
    if(!p.usable)return blocked("没有完整可用原生声明")
    val rules=p.rules.filterKeys{it !in setOf("sourceImportFormat","sourceImportNote")}
    if(rules.size !in 1..256 || rules.keys.any{it.length !in 1..100})return blocked("字段数量或名称超限")
    if(rules.any{(key,value)->sensitiveKey(key)||!safeDeclaration(value)||
        (key in portableLegacyMetadata502&&(value.length>256||!portableText(value)))})
        return blocked("敏感、外部脚本或超长声明")
    if(rules.keys.any{it !in portableRuleFields && !portableDiscoveryRule.matches(it)})
        return blocked("含未定义可移植性的声明字段")
    val wrapper=JsonObject().apply {
        addProperty("format","mist-source");addProperty("version",2)
        add("rules",JsonObject().apply{rules.forEach{(key,value)->addProperty(key,value)}})
    }
    val roundtrip=importSourceBatch(wrapper.toString()).accepted.singleOrNull()
        ?:return blocked("原生往返导入校验失败")
    if(roundtrip.remoteIdentity!=p.remoteIdentity || !roundtrip.usable ||
        roundtrip.searchUsable!=p.searchUsable || roundtrip.discoveryUsable!=p.discoveryUsable ||
        roundtrip.catalogUsable!=p.catalogUsable || roundtrip.readUsable!=p.readUsable)
        return blocked("往返导入后身份或能力改变")
    return NativeWrapperResult502(wrapper)
}

/** Local prompt only. User selects what to send to an AI; no source inputs are transmitted. */
fun nativeSourceAiPrompt(siteUrl:String="",siteDescription:String="",originalRules:String="",
    profile:AiSourceProfile50=AiSourceProfile50.Advanced,referenceLink:String="",diagnosticFeedback:String=""):String {
    val safeSite=if(safeDeclaration(siteUrl)&&siteUrl.length<=500&&!siteUrl.contains('?'))
        publicSourceWebsite(Provider(mapOf("bookSourceUrl" to siteUrl.trim()))).orEmpty() else ""
    require(siteUrl.isBlank() || safeSite.isNotBlank()) { "网站地址无效或含敏感参数" }
    val safeReference=referenceLink.takeIf{it.length<=500&&safeDeclaration(it)}?.let(::safeSubscriptionAddress).orEmpty()
    require(referenceLink.isBlank()||safeReference.isNotBlank()){"参考源链接无效或含敏感参数"}
    return buildString {
        appendLine("请为雾漫创建严格 JSON 格式的声明式漫画图源，且仅使用你有权访问和分析的公开网页/响应。")
        if(safeSite.isNotEmpty())appendLine("站点：$safeSite")
        if(safeReference.isNotEmpty())appendLine("第三方公开规则参考链接：$safeReference（仅分析可授权公开结构，不执行脚本或私有解码器；需要取得实际公开数据样本才可制源）")
        if(siteDescription.isNotBlank())appendLine("说明："+auditText(siteDescription,500))
        if(originalRules.isNotBlank()) {
            require(originalRules.length<=250_000){"待转换规则过长"}
            val root=boundedSourceJson(originalRules)
            val packed=root.takeIf{it.isJsonObject}?.asJsonObject?.get("sources")
            val rows=when{root.isJsonArray->root.asJsonArray.toList()
                packed?.isJsonArray==true->packed.asJsonArray.toList()
                else->listOf(root)}
            require(rows.size in 1..20){"一次最多复制20条参考规则"}
            val summaries=rows.mapNotNull { row ->
                if(!row.isJsonObject) return@mapNotNull null
                val fields=row.asJsonObject
                val rules=fields.get("rules")?.takeIf{it.isJsonObject}?.asJsonObject ?: fields
                JsonObject().apply {
                    for((key,value) in rules.entrySet()) {
                        if(key.length>100 || sensitiveKey(key))continue
                        if(key in portableRuleFields || portableDiscoveryRule.matches(key)) {
                            val v=if(value.isJsonPrimitive&&value.asJsonPrimitive.isString)value.asString
                                else if(key.endsWith("Paging")||key.endsWith("RequestSteps"))value.toString()
                                else continue
                            if(safeDeclaration(v))addProperty(key,v.take(4096))
                            else if(key.startsWith("rule"))addProperty(key,"[需重新分析原站公开结构：含外部脚本/超限/敏感数据]")
                        }
                    }
                }
            }
            appendLine("参考源声明（已隔离外部脚本和敏感字段，不能视为可执行）：")
            require(summaries.any{it.entrySet().isNotEmpty()}){"未识别可安全参考的字段"}
            val limit=if(profile==AiSourceProfile50.Short)12_000 else 50_000
            val selected=mutableListOf<JsonObject>()
            for(row in summaries){
                if(com.google.gson.Gson().toJson(selected+row).length>limit)break
                selected+=row
            }
            require(selected.isNotEmpty()){"参考规则过长，请分批粘贴"}
            appendLine(com.google.gson.Gson().toJson(selected))
            if(selected.size<summaries.size)appendLine("仅附前 ${selected.size} 条完整参考声明；其余需要另行分批处理。")
        }
        appendLine("输出 { \"format\":\"mist-source\", \"version\":2, \"rules\":{...} }。")
        appendLine("要求：bookSourceName, bookSourceUrl, bookSourceType=comic；搜索或推荐入口至少具备一种（如果只有搜索和阅读则无需推荐）；目录 ruleChapterList, ruleContentUrl；画页 ruleBookContent。")
        appendLine("规则结构示例（必须用经过验证的真实字段替换；fixture.invalid 只是测试占位，不是可用图源）：")
        appendLine("""{"format":"mist-source","version":2,"rules":{"bookSourceName":"示例","bookSourceUrl":"https://fixture.invalid/","bookSourceType":"comic","ruleSearchUrl":"/search?q={{key}}","ruleSearchList":"@css:.comic-card","ruleSearchName":"@css:h3@text","ruleSearchNoteUrl":"@css:a@href","ruleChapterList":"@css:.chapter-list a","ruleChapterName":"text","ruleContentUrl":"href","ruleBookContent":"@css:.reader-content img@src"}}""")
        appendLine("可选：ruleSearchCoverUrl, ruleSearchAuthor, ruleIntroduce, ruleChapterUrl, ruleChapterName, ruleChapterNextUrl, ruleContentNextUrl；推荐 ruleRecommendUrl, ruleRecommendList, ruleRecommendName, ruleRecommendNoteUrl。")
        appendLine("制作按阶进行：1 搜索/发现，2 详情与目录，3 画页地址，4 实际合法可访问图片抽样解码及完整性核对。先分析公开响应，再给对应规则，逐阶段写明可复现证据、失败原因和未验证项。")
        appendLine("仅当实际读取过对应响应才可写已验证；站点地址、格式通过、找到封面、解析出URL分别不是已成功阅读。不能实际联网测试时必须标记未验证，不猜字段。")
        if(diagnosticFeedback.isNotBlank()&&safeDeclaration(diagnosticFeedback))
            appendLine("设备端脱敏阶段反馈："+auditText(diagnosticFeedback,1200))
        if(profile==AiSourceProfile50.Short){
            appendLine("常用语法：@css:.item::text / ::attr(href)，@xpath:./a/@href，$.items[*]，固定值过滤；|| 为备用规则（访问受限不得绕过），&& 为合并；@pipe:{\"select\":\"selector\",\"steps\":[{\"op\":\"select\",\"rule\":\"$.items[*]\",\"mode\":\"nodes\"}]}。")
            appendLine("5.0 管线：entries 将明确 JSON 对象映射转成 key/value；children(rule,fields,parentFields?) 展开嵌套目录，父子字段不重名、合计≤16；jsonImageCandidate(fields) 按公开图像字段顺序选取（srcset 后缀解析实际最大候选，无效非空字段失败）；页码模式 pageSizeRule 与 itemTotalRule 配对验证条目数。JSONPath 支持固定字段与数组位置，如 $.items[?(@['access.state'].flags[0] == true)].title。")
            appendLine("分页优先实际显式下一页 ruleSearchNextUrl、ruleChapterNextUrl、ruleContentNextUrl 或栏目 NextUrl；没有确认真实地址则不猜测。复杂 JSON/HTML 数据使用原生管线，必要时请求完整规则说明（5.0）。")
            appendLine("禁止外部脚本、任意代码、私有接口猜测、签名、账号凭据、付费/验证绕过；不能验证就给出具体失败步骤。输出可导入的完整严格JSON和单独诊断，不要把说明混入JSON。")
            return@buildString
        }
        appendLine("4.9 继承并增强 4.5 数据管线：@pipe:{\"select\":\"selector\",\"mode\":\"nodes\",\"steps\":[...]}; 最多18步、4000节点。select 可为固定 CSS/XPath/JSONPath、@root 或 @raw，mode=nodes/values。")
        appendLine("""示例（虚构数据）：@pipe:{"select":"@css:script#data","steps":[{"op":"scriptData"},{"op":"decodeJson","mode":"assignment","name":"window.__PUBLIC_DATA__"},{"op":"select","rule":"$.items[*]","mode":"nodes"}]}。仅解析公开严格字面量，不执行脚本。""")
        appendLine("步骤：select(rule,mode)，scriptData，decodeJson(mode=json/assignment/jsonp,后两种需显式name)，base64Utf8，gzipBase64Utf8，object(fields:字段到选择器或纯数据表达式)，filter(rule,match=nonEmpty/empty/equals/notEquals/contains,value)，distinct(rule)，sort(rule,type=text/number,descending)，reverse，take/drop(count)，join(delimiter)，urlEncode，transform(rule:原生op对象)。禁止动态代码及敏感字段。")
        appendLine("4.6 扩展：object.fields 可用 {rule,capture,group} 抽取公开明文字段，{literal} 固定常量，{variable} 获取已绑定变量，{when:{rule,match,value},then,else} 纯数据条件；sequence(countRule,start或startRule) 从明确数量生成最多1000个带index的对象，template(pattern,fields) 使用 {name} 或 {index:pad3} 固定替换；只适配实际公开数据数量和已知地址模板，严禁猜测、签名或授权绕过。")
        appendLine("4.9 多阶段公开HTTPS GET：ruleSearchRequestSteps、ruleChapterRequestSteps、ruleContentRequestSteps、ruleFindRequestSteps/对应栏目系列，值为最多5步JSON数组（可直接写数组，或作为JSON字符串），每步 {select,bind?}；bind是同响应中公开选择器到少量变量，select必须返回唯一同源公开链接或已确认的公开模板。可仅声明 bind 提取当前响应中的变量，不发送请求，计入5步总限制。不可注入账号、Cookie、令牌、签名、脚本、非GET请求、任意端点。")
        appendLine("4.9 结构化分页：ruleSearchPaging、ruleChapterPaging、ruleContentPaging、ruleFindPaging/对应栏目系列，值为JSON对象（可直接写对象，或作为JSON字符串）。页码示例 {mode:page,parameter:page,currentRule:$.pageInfo.page,totalRule:$.pageInfo.totalPages}（实际为严格JSON字符串）；游标示例 {mode:cursor,parameter:cursor,nextRule:$.nextCursor,hasMoreRule:$.hasMore}。仅在真实同源HTTPS初始URL及明确响应字段基础上替换已声明参数；新支持 offset 模式（parameter=offset 或 start，currentRule/totalRule/pageSizeRule 必须同时读取当前响应；totalRule 是总条数）。与NextUrl互斥。")
        appendLine("分页：ruleSearchNextUrl、ruleFindNextUrl / ruleRecommendNextUrl 等显式公开同源下一页链接；ruleImageResolve 适用于中间公开页面后提取图片地址。仅提供已验证的真实链接和结构。通用动态网页渲染 dom 仍不支持。仅对已核实的同源无参数 HTTPS 普通章节、全部图片字面量由精确可识别的 createElement('img')、固定 src 等属性及 appendChild 语句生成且无外部、样式、事件、表单及权限依赖，才可声明 rulePageRender=literalDom；不执行脚本，不组合中间画页或后续画页请求，输出必须覆盖全部生成图且顺序一致。")
        appendLine("4.9 扩展：JSONPath 可在固定字段谓词中使用 &&、|| 与括号组合（最多8项），数组切片 [start:end:stride]，步长非零且有限；CSS 支持终端 ::attr(data-src)、::text；XPath 支持 string(节点路径)、normalize-space(节点路径) 等固定标量。")
        appendLine("4.9 数据管线新增 parseHtml（对公开响应里的 HTML 字符串做惰性片段解析，再用 CSS/XPath）、decodeEntities、percentDecode、base64UrlUtf8、flatten(depth=1–4)、resolveUrl（实际公开 HTTPS URL）和 imageCandidate(attributes=[\"data-src\",\"src\",...])。imageCandidate 对显式选中的 img/source 节点按属性优先顺序取 URL，srcset 只解析无歧义的普通宽度或密度列表；不猜地址、不跳过缺失图片。")
        appendLine("4.9 hydrationDom：仅限明确声明自由/公开状态的章节，普通同源无参数 HTTPS 页面含严格字面 JSON。rulePageRender=hydrationDom；ruleHydrationScript=固定 script id（若明确 ruleHydrationBinding=window.固定名称且恰有唯一完整赋值脚本，可省略 id）；ruleHydrationArray=直接 JSON 数组路径；ruleBookContent=数组每项固定 JSONPath（字符串数组为 $，对象为 $.url）。不可执行页面脚本，不使用隐蔽/受限数据。完整声明和所有图像 URL 需核对。")
        appendLine("5.0 公开结构扩展：children(rule,fields,parentFields?) 展开嵌套目录、映射父子字段，字段不重名且总数≤16；entries 将明确 JSON 对象映射为 key/value；jsonImageCandidate(fields) 按声明字段顺序取公开图片 URL，字段名以 srcset 结尾时取实际最大候选，首个非空无效候选失败。结构化页码可用 pageSizeRule 与 itemTotalRule 配对验证实际数目。JSONPath 固定谓词可用引号内字段与明确数组位置：$.items[?(@['access.state'].flags[0] == true)].title。复杂字段以实际5.0规则文档为准，无法确认语法先索取规则说明，不猜测。")
        appendLine("""合成嵌套目录管线示例：@pipe:{"select":"$.volumes[*]","steps":[{"op":"children","rule":"$.chapters[*]","fields":{"name":"$.title","url":"$.url"},"parentFields":{"volume":"$.name"}}]}""")
        appendLine("使用实际已确认的 CSS、XPath 或 JSONPath，搜索变量 {{key}}、{{page}}；不得猜测接口、嵌入脚本或执行任意代码，不得绕过登录、付费或访问限制。")
        append("仅提供公开结构示例，不要附带账户、Cookie、令牌、签名、作品内容。用 bookSourceComment 说明是否需要登录、授权或付费、哪些能力已验证、哪些未验证；无法确认的字段请单列说明，不要宣称验证成功。")
    }
}

/** Preserve incompatibility without persisting sensitive or executable foreign text.
 * Hashes keep unsupported variants distinct; no untrusted script is ever evaluated.
 * Keep already-compiled, strict native declaration syntax intact. */
internal fun sanitizeImportedProvider(p:Provider,memo:SourceDeclarationSafetyMemo?=null):Provider {
    var omitted=false
    val fields=p.rules.mapValues { (key,value)->
        val sensitiveKey=sensitiveKey(key)
        if(sensitiveKey || !(memo?.isSafe(value) ?: safeDeclaration(value))) {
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

data class NativeExportIssue502(val index:Int,val name:String,val reason:String,val duplicate:Boolean=false)
data class NativeSourcePackExport(val json:String,val exported:Int,val skipped:Int,
    val duplicates:Int=0,val incompatible:Int=0,val issues:List<NativeExportIssue502> = emptyList())
/** Export eligible static original declarations only; unsupported old records and
 * unresolved/sensitive rules are retained in local backup, never in portable pack. */
fun exportNativeSourcePackReport(items:List<Provider>):NativeSourcePackExport {
    require(items.size<=12_000){"图源条目超过限制"}
    val sources=JsonArray()
    val seen=hashSetOf<String>()
    val issues=mutableListOf<NativeExportIssue502>()
    items.forEachIndexed{index,p->
        if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("已取消转换")
        val name=auditText(p.name,100).takeIf(::portableText).orEmpty()
        if(!seen.add(p.remoteIdentity)){
            issues+=NativeExportIssue502(index+1,name,"相同完整规则身份",duplicate=true)
        }else{
            val result=nativeWrapper(p)
            val wrapper=result.wrapper
            if(wrapper==null)issues+=NativeExportIssue502(index+1,name,result.reason)
            else sources.add(wrapper)
        }
    }
    val pack=JsonObject().apply{addProperty("format","mist-source-pack");addProperty("version",2);add("sources",sources)}
    return NativeSourcePackExport(pack.toString(),sources.size(),issues.size,issues.count{it.duplicate},
        issues.count{!it.duplicate},issues)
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
