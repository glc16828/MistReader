package cn.mist.reader

import com.google.gson.*

/** Local, deliberately non-executing format detection. Rejected originals are not stored or run. */
data class SourceImportIssue(val index: Int, val name: String, val format: String, val reason: String)
data class SourceImportBatch(
    val accepted: List<Provider>,
    val rejected: List<SourceImportIssue>,
    val duplicateCount: Int,
    val catalogOnly: Int,
    val searchOnly: Int,
    val itemIndices:Map<String,Int> = emptyMap(),
) {
    val total get() = accepted.size + rejected.size + duplicateCount
    val fullNative get() = accepted.size - catalogOnly - searchOnly
    fun mergePlan(existing:List<Provider>):SourceImportMergePlan {
        val identities=existing.mapTo(hashSetOf()){it.remoteIdentity}
        val additions=accepted.filterNot{it.remoteIdentity in identities}
        val all=(existing+additions).distinctBy{it.remoteIdentity}
        val bySite=all.groupingBy{it.name to it.host}.eachCount()
        val variants=mutableListOf<Provider>()
        val suspected=mutableListOf<Provider>()
        val suspectedCounts=all.filter{(bySite[it.name to it.host]?:0)>1}.groupingBy(::suspectedSourceKey).eachCount()
        for(p in additions){
            if((bySite[p.name to p.host]?:0)<=1)continue
            if((suspectedCounts[suspectedSourceKey(p)]?:0)>1)suspected+=p else variants+=p
        }
        return SourceImportMergePlan(additions,accepted.size-additions.size,duplicateCount,
            variants,rejected.size,suspected)

    }
    fun summary(existing: List<Provider>): String = mergePlan(existing).summary(total)

}

data class SourceImportMergePlan(val additions:List<Provider>,val existingDuplicates:Int,
    val fileDuplicates:Int,val variants:List<Provider>,val incompatible:Int,val suspected:List<Provider> = emptyList()) {
    fun summary(total:Int)="读取 $total 条 · 新增 ${additions.size} · 库内重复 $existingDuplicates · 文件内重复 $fileDuplicates · 疑似同站版本 ${suspected.size} · 同站同名变体 ${variants.size} · 不兼容 $incompatible"
}

/** Default new imports are native-read only. A separate explicit UI opt-in
 * retains metadata-capable sources; existing records are not implicitly removed. */
internal fun SourceImportBatch.nativeOnly(allowedMetadataIds:Set<String> = emptySet()):SourceImportBatch {
    if(catalogOnly==0 && searchOnly==0)return this
    val removed=accepted.filter { !it.usable && it.remoteIdentity !in allowedMetadataIds }
    if(removed.isEmpty())return this
    val skipIds=removed.map { it.id }.toSet()
    val kept=accepted.filterNot { it.id in skipIds }
    val extra=removed.map { p->
        SourceImportIssue(itemIndices[p.id] ?: 1,p.name.filterNot(Char::isISOControl).take(100),p["sourceImportFormat"].ifBlank{"雾漫原生"},
            "未提供原生阅读能力：" + (p.readUnsupportedReason ?: "仅资料来源").take(190))
    }
    return copy(accepted=kept,rejected=(rejected+extra).sortedBy { it.index },
        catalogOnly=kept.count { !it.usable && !it.searchUsable },
        searchOnly=kept.count { !it.usable && it.searchUsable })
}

/** Last import report is local and bounded. Never persist raw source payloads,
 * unknown scripts, URLs, or credentials merely for diagnostic history. */
data class SourceImportDiagnostics(val summary:String,val rejectedCount:Int,val issues:List<SourceImportIssue>)

private fun redactedImportText(text:String,max:Int):String =
    auditText(text,max)

internal fun SourceImportBatch.diagnostics(existing:List<Provider>)=SourceImportDiagnostics(
    summary(existing),rejected.size,rejected.take(12_000).map {
        it.copy(name=redactedImportText(it.name,100),reason=redactedImportText(it.reason,220))
    })

internal fun validatedImportDiagnostics(raw:String?):SourceImportDiagnostics? = runCatching {
    if(raw.isNullOrBlank())return null
    val obj=JsonParser.parseString(raw).asJsonObject
    val summary=obj.get("summary").asString.take(300)
    val rejected=obj.get("rejectedCount").asInt.coerceIn(0,12_000)
    val issues=obj.getAsJsonArray("issues").take(12_000).map { n->
        val o=n.asJsonObject
        SourceImportIssue(o.get("index").asInt.coerceIn(1,12_000),o.get("name").asString.take(100),
            o.get("format").asString.take(50),o.get("reason").asString.take(220))
    }
    SourceImportDiagnostics(summary,rejected,issues)
}.getOrNull()

private fun importRank(p:Provider):Int =
    (if(p.usable) 8 else 0) + (if(p.catalogUsable)4 else 0) +
    (if(p.searchUsable&&p.discoveryUsable)2 else 0) +
    (if(p["sourceImportFormat"] in setOf("雾漫/异次元明文","雾漫原生 v2",""))1 else 0)

private fun JsonObject.text(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive }?.asString
private fun JsonObject.obj(key: String): JsonObject? =
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject.nonblank(key: String): String? = text(key)?.takeIf { it.isNotBlank() }
private val comicTypes = setOf("comic","comics","manga","manhua","漫画","image","图片","2")
private val nestedLegadoKeys = setOf("ruleSearch","ruleBookInfo","ruleToc","ruleContent","ruleExplore")
private val removedFlat = setOf("id","active","enable","enabled","enableCookieJar","header","loginUrl","loginUi","loginCheckJs","jsLib")
private val discoveryAddresses = setOf("ruleFindUrl","ruleDiscoverUrl","ruleDiscoveryUrl","ruleExploreUrl","exploreUrl","findUrl","discoverUrl","discoveryUrl","ruleRecommendUrl","ruleRecommendationUrl","recommendUrl","ruleRankUrl","ruleRankingUrl","rankUrl","ruleCategoryUrl","categoryUrl","ruleClassificationUrl","ruleUpdateUrl","ruleLatestUrl","updateUrl")

private fun flatRules(o: JsonObject): MutableMap<String,String> =
    o.entrySet().filter { it.key !in removedFlat && (it.value.isJsonPrimitive ||
            it.key in discoveryAddresses && (it.value.isJsonArray || it.value.isJsonObject) || isPublicFlowJsonField(it.key,it.value)) }
        .associate { it.key to (if(it.value.isJsonPrimitive)it.value.asString else it.value.toString()) }.toMutableMap()

/** Don't misrepresent an unsupported expression as CSS. Keep its field identifiable,
 * and let the existing engine produce a specific incompatibility diagnostic. */
private fun rejectRule(reason:String) = "@js:unsupported-import-$reason"
private fun mapSelector(raw: String): String {
    val normalized=compileNativeAlias(raw)
    if (normalized.contains("{{") || Provider.unsafe.containsMatchIn(normalized))
        return rejectRule("foreign-expression")
    // Native selector replacement syntax (including bounded ##regex##replacement) is validated by Core.
    return normalized
}

/** Canonicalize only supported legacy selector idioms, not source identities, URLs, or plugins.
 * Untranslated expressions retain their field-specific incompatibility for static diagnostics. */
private fun normalizeFlatRules(fields:MutableMap<String,String>):MutableMap<String,String> {
    val selectorAliases=editableSourceAliases.filterKeys{it.startsWith("rule")&&it!="ruleSearchUrl"}.values.flatten().toSet()
    for(key in fields.keys.toList()) {
        if((key.startsWith("rule")||key in selectorAliases) && key !in discoveryAddresses &&
            key !in setOf("ruleSearchUrl","ruleSearchMethod","ruleSearchBody","ruleSearchContentType","ruleBookContentDecoder"))
            fields[key]=compileNativeAlias(fields.getValue(key))
    }
    return fields
}

private fun requestHeaders(options:JsonObject):Map<String,String> {
    val node=options.get("headers") ?: options.get("header") ?: return emptyMap()
    require(!(options.has("headers")&&options.has("header")) && node.isJsonObject) { "请求头声明格式不支持" }
    return node.asJsonObject.entrySet().associate { (key,value)->
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString){"请求头必须是固定字符串"}
        key to value.asString
    }
}

private fun validatedRequestOptions(fields:MutableMap<String,String>,options:JsonObject,url:String) {
    val allowed=setOf("url","method","body","header","headers","charset")
    require(options.keySet().all{it in allowed}) { "请求含不支持的选项" }
    val method=options.text("method")?.uppercase() ?: "GET"
    require(method in setOf("GET","POST")) { "请求方式不支持" }
    val rawHeaders=requestHeaders(options)
    val content=rawHeaders.entries.singleOrNull{it.key.equals("Content-Type",true)}?.value?.lowercase()
    require(rawHeaders.keys.map{it.lowercase()}.distinct().size==rawHeaders.size) { "请求头重复" }
    val headers=rawHeaders.filterKeys{!it.equals("Content-Type",true)}.map { (key,value) ->
        // No arbitrary or credential headers; safeHeader additionally validates contexts.
        safeHeader(key,value,true)
    }.toMap()
    val suffix=if(headers.isNotEmpty())"@Header:"+JsonObject().apply{headers.forEach{(key,value)->addProperty(key,value)}}.toString() else ""
    val charset=options.nonblank("charset")?.uppercase()
    require(charset==null || charset in setOf("UTF-8","GB18030","GBK","GB2312","BIG5","SHIFT_JIS","EUC-KR")) { "请求编码不支持" }
    fields["ruleSearchUrl"]=url+suffix+(charset?.let{"@charset:"+it}.orEmpty())
    fields["ruleSearchMethod"]=method
    if(method=="POST") {
        val body=options.get("body") ?: error("缺少声明式搜索请求体")
        require(body.isJsonObject || body.isJsonPrimitive && body.asJsonPrimitive.isString) { "搜索请求体必须是字符串或平面对象" }
        fields["ruleSearchBody"]=if(body.isJsonObject)body.toString()else body.asString
        fields["ruleSearchContentType"]=content ?: if(body.isJsonObject)"application/json" else "application/x-www-form-urlencoded"
    } else require(!options.has("body") && content==null) { "GET 请求不支持请求体" }
}

private fun convertLegado(o: JsonObject): Provider {
    require(o.text("bookSourceType")?.lowercase() in comicTypes) { "阅读格式未明确声明漫画类型" }
    val fields=flatRules(o)
    fun map(group:String, mapping:Map<String,String>) {
        val obj=o.obj(group) ?: return
        for ((source,target) in mapping) obj.nonblank(source)?.let { fields[target]=mapSelector(it) }
    }
    map("ruleSearch",mapOf("bookList" to "ruleSearchList","name" to "ruleSearchName","bookUrl" to "ruleSearchNoteUrl","coverUrl" to "ruleSearchCoverUrl","author" to "ruleSearchAuthor"))
    map("ruleExplore",mapOf("bookList" to "ruleExploreList","name" to "ruleExploreName","bookUrl" to "ruleExploreNoteUrl","coverUrl" to "ruleExploreCoverUrl","author" to "ruleExploreAuthor"))
    map("ruleBookInfo",mapOf("intro" to "ruleIntroduce","tocUrl" to "ruleChapterUrl"))
    map("ruleToc",mapOf("chapterList" to "ruleChapterList","chapterName" to "ruleChapterName","chapterUrl" to "ruleContentUrl","nextTocUrl" to "ruleChapterNextUrl"))
    map("ruleContent",mapOf("content" to "ruleBookContent","nextContentUrl" to "ruleContentNextUrl"))
    o.nonblank("searchUrl")?.let { fields["ruleSearchUrl"] = it }
    // JSON URL options are deterministic only when all fields belong to the public search request schema.
    o.nonblank("searchUrl")?.let { raw ->
        val marker=Regex(""",\s*\{\s*["']""").find(raw)
        if(marker!=null) {
            try {
                val options=JsonParser.parseString(raw.substring(marker.range.first+1)).asJsonObject
                require(!options.has("url")) { "搜索地址重复" }
                validatedRequestOptions(fields,options,raw.substring(0,marker.range.first).trim())
            } catch(_:Exception){fields["ruleSearchUrl"]=rejectRule("url-options")}
        }
    }
    val content=o.obj("ruleContent")
    if(content?.nonblank("imageDecode")!=null || content?.nonblank("imageDecoder")!=null)
        fields["ruleBookContentDecoder"]="不支持的阅读图片解码器"
    // Do not import a login handler, header credentials, JS library or an embedded browser.
    // These may be needed by the original; never claim equivalence.
    if(o.nonblank("loginCheckJs") != null || o.nonblank("jsLib") != null)
        fields["sourceImportNote"]="已忽略外部脚本；依赖外部脚本的规则不可用"
    fields["sourceImportFormat"]="阅读 JSON"
    return Provider(fields)
}

/** YiDa docs expose URL/body templates, but most actual .yds use a script engine.
 * We only accept explicitly typed JSON that already supplies the native selector field maps.
 * This does not interpret JS, method calls, sniffing, or follow rules URLs. */
private fun convertYida(o: JsonObject): Provider {
    val rawType=o.text("type") ?: o.text("sourceType") ?: o.text("bookSourceType")
    require(rawType?.lowercase() in (comicTypes - "2")) { "益达格式未明确声明漫画类型" }
    require(o.obj("rules") != null || o.obj("rule") != null) { "益达脚本/专用规则需要手动适配" }
    val nested=o.obj("rules") ?: o.obj("rule")!!
    val fields=flatRules(nested)
    val config=o.obj("config")
    val name=o.nonblank("name") ?: o.nonblank("sourceName") ?: config?.nonblank("name")
    val host=o.nonblank("host") ?: config?.nonblank("host")
    name?.let { fields["bookSourceName"]=it }
    host?.let { fields["bookSourceUrl"]=it }
    require(fields.keys.any { it in Provider.keys || it in discoveryAddresses }) { "益达未提供可移植的原生声明式选择器" }
    for(key in fields.keys.toList()) {
        if(key.startsWith("rule") && key !in discoveryAddresses && key !in setOf("ruleSearchUrl","ruleSearchMethod","ruleSearchBody","ruleSearchContentType"))
            fields[key]=mapSelector(fields.getValue(key))
    }
    nested.obj("ruleSearchUrl")?.let { request ->
        validatedRequestOptions(fields,request,request.nonblank("url") ?: error("益达缺少搜索请求地址"))
    }
    fields["ruleSearchUrl"]?.let { fields["ruleSearchUrl"]=it.replace("\$keyWord","{{key}}").replace("\$pageIndex","{{page}}") }
    fields["ruleSearchBody"]?.let { fields["ruleSearchBody"]=it.replace("\$keyWord","{{key}}").replace("\$pageIndex","{{page}}") }
    fields["sourceImportFormat"]="益达 JSON 子集"
    return Provider(fields)
}

private fun convertNativeV2(o:JsonObject):Provider {
    require(o.keySet()==setOf("format","version","rules") && o.get("version")?.toString()=="2") { "雾漫原生规则版本不支持" }
    val rules=o.obj("rules") ?: error("雾漫原生规则必须是 JSON 对象")
    require(rules.size() in 1..256 && rules.entrySet().all{(key,value)->
        key.length in 1..100 && !key.startsWith("mistPlugin",true) &&
            (value.isJsonPrimitive || key in discoveryAddresses && (value.isJsonArray || value.isJsonObject) || isPublicFlowJsonField(key,value))
    }) { "雾漫原生规则字段无效" }
    val type=rules.text("bookSourceType") ?: rules.text("sourceType")
    require(type==null || type.lowercase() in comicTypes) { "非漫画图源类型" }
    val fields=normalizeFlatRules(flatRules(rules))
    fields["sourceImportFormat"]="雾漫原生 v2"
    return Provider(fields)
}

private fun format(o: JsonObject): String = when {
    o.text("format")?.lowercase()=="mist-source" -> "雾漫原生 v2"
    o.text("format")?.lowercase()=="mistplugin" || o.has("mistPluginApiVersion") || o.has("mistPluginId") -> "雾漫插件"
    nestedLegadoKeys.any { o.get(it)?.isJsonObject==true } -> "阅读 JSON"
    o.text("format")?.lowercase() in setOf("yida","yds") || (o.has("config") && (o.has("rules") || o.has("rule"))) -> "益达 JSON"
    o.has("bookSourceName") || o.has("sourceName") -> "雾漫/异次元明文"
    else -> "未知格式"
}

internal fun importSourceBatch(text:String):SourceImportBatch = withImportSyntaxMemo { importSourceBatchUncached(text) }

private fun importSourceBatchUncached(text: String): SourceImportBatch {
    val root=runCatching { boundedSourceJson(text) }.getOrElse {
        if(it is java.util.concurrent.CancellationException)throw it
        return SourceImportBatch(emptyList(), listOf(SourceImportIssue(1,"","未知格式","非 JSON 明文；不支持专用编码或脚本文件")),0,0,0)
    }
    val nodes=if(root.isJsonArray)root.asJsonArray.toList()
        else if(root.isJsonObject && root.asJsonObject.text("format")=="mist-source-pack") {
            val wrapper=root.asJsonObject
            if(wrapper.keySet()!=setOf("format","version","sources") || wrapper.get("version")?.toString()!="2" || wrapper.get("sources")?.isJsonArray!=true)
                return SourceImportBatch(emptyList(),listOf(SourceImportIssue(1,"","雾漫原生 v2","合集版本或结构不支持")),0,0,0)
            wrapper.getAsJsonArray("sources").toList()
        } else listOf(root)
    require(nodes.size <= 12_000) { "图源条目超过限制" }
    val accepted=linkedMapOf<String,Provider>()
    val itemIndices=mutableMapOf<String,Int>()
    val issues=mutableListOf<SourceImportIssue>()
    var duplicates=0
    val declarationSafety=SourceDeclarationSafetyMemo()
    nodes.forEachIndexed { i, node ->
        if(Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException("已取消转换")
        if(!node.isJsonObject) {
            issues+=SourceImportIssue(i+1,"","未知格式","条目必须是 JSON 对象")
            return@forEachIndexed
        }
        val obj=node.asJsonObject
        val fmt=format(obj)
        val displayName=(obj.text("bookSourceName") ?: obj.text("sourceName") ?: obj.text("name") ?:
            obj.obj("rules")?.text("bookSourceName") ?: obj.obj("rules")?.text("sourceName") ?: "")
            .filterNot(Char::isISOControl).take(100)
        try {
            require(fmt!="雾漫插件" && obj.keySet().none{it.startsWith("mistPlugin",true)}) { "插件格式已停用；请使用普通声明式原生图源" }
            val rawProvider= when(fmt) {
                "雾漫原生 v2" -> convertNativeV2(obj)
                "阅读 JSON" -> convertLegado(obj)
                "益达 JSON" -> convertYida(obj)
                "雾漫/异次元明文" -> {
                    // Historical flat comic maps predate content-type metadata; require
                    // native comic image or discovery/search rule markers.
                    val type=obj.text("bookSourceType") ?: obj.text("sourceType") ?: obj.text("type")
                    require(type==null || type.lowercase() in comicTypes) { "非漫画图源类型" }
                    require(obj.text("format")?.lowercase()!="mistplugin") { "插件清单格式无效" }
                    val flat=normalizeFlatRules(flatRules(obj))
                    val provider=Provider(flat)
                    require(Provider.keys.any { provider[it].isNotBlank() } || discoveryAddresses.any { provider[it].isNotBlank() }) { "未找到声明式漫画规则" }
                    if(!flat.containsKey("sourceImportFormat")) flat["sourceImportFormat"]=fmt
                    Provider(flat)
                }
                else -> error("未知格式或专用脚本，需手动适配")
            }
            require(!isRetiredPlugin(rawProvider)){"插件格式已停用；请使用雾漫原生图源"}
            val safe=sanitizeImportedProvider(rawProvider,declarationSafety)
            // Retain a non-sensitive capability note even when legacy login fields
            // were stripped. Public rules can still be verified independently.
            val declaresLogin=listOfNotNull(obj,obj.obj("rules"),obj.obj("config")).any{ candidate->
                listOf("loginUrl","loginUi","loginCheckJs").any { key->
                    candidate.get(key)?.let { value->
                        !value.isJsonNull && value.toString().trim('"').trim().lowercase() !in setOf("","false","0","[]","{}","null")
                    }==true
                }
            }
            val sanitized=if(declaresLogin){
                val note="原规则声明登录配置（未导入）；雾漫仅尝试公开内容，受限章节需正常授权。"
                val previous=safe["bookSourceComment"].take(1000).takeUnless{Provider.unsafe.containsMatchIn(it)}.orEmpty()
                safe.copy(rules=safe.rules+("bookSourceComment" to listOf(previous,note).filter{it.isNotBlank()}.distinct().joinToString("\n")))
            }else safe
            val identity=sanitized.remoteIdentity
            require(sanitized.name.length in 1..256 && !Provider.unsafe.containsMatchIn(sanitized.name) && sanitized.host.length in 1..4096 && sanitized.validStableSourceId(identity)) { "图源身份或长度无效" }
            val p=sanitized.withCurrentRemoteId()
            require(p.canEnable) {
                val searchReason=p.searchUnsupportedReason
                val discoverReason="未提供可用的推荐规则，请检查推荐地址、列表、标题与链接"
                val readReason=p.readUnsupportedReason
                listOfNotNull(searchReason,discoverReason,readReason?.takeUnless { it==searchReason }).distinct().joinToString("；").ifBlank { "未提供可用的目录或搜索规则" }
            }
            val old=accepted[identity]
            if(old!=null) {
                duplicates++
                // Prefer the fully usable, more capable declaration over an incomplete
                // duplicate; among equivalent capabilities prefer native/flat rules.
                if(importRank(p)>importRank(old)){ accepted[p.id]=p;itemIndices[p.id]=i+1 }
            } else { accepted[p.id]=p;itemIndices[p.id]=i+1 }
        }catch(e:java.util.concurrent.CancellationException) { throw e
        }catch(e:Exception) {
            issues+=SourceImportIssue(i+1,displayName,fmt,e.message?.filterNot(Char::isISOControl)?.take(220) ?: "无法转换该图源")
        }
    }
    val retained=accepted.values.toList()
    var catalog=0
    var search=0
    for(p in retained)if(!p.usable) {
        if(p.searchUsable)search++ else catalog++
    }
    return SourceImportBatch(retained, issues,duplicates,catalog,search,itemIndices)
}
