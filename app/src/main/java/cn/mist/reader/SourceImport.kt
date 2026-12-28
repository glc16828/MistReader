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
    fun summary(existing: List<Provider>): String {
        val ids = existing.map { it.id }.toSet()
        val existingDuplicates = accepted.count { it.id in ids }
        return "读取 $total 条 · 新增 ${accepted.size-existingDuplicates} · 重复 ${existingDuplicates+duplicateCount} · 完整 $fullNative · 仅目录 $catalogOnly · 仅搜索 $searchOnly · 跳过 ${rejected.size}"
    }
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
        SourceImportIssue(itemIndices[p.id] ?: 1,p.name.filterNot(Char::isISOControl).take(100),p["sourceImportFormat"].ifBlank{"雾漫插件"},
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
    Regex("(?i)https?://[^\\s；，]+|Bearer[ \\t]+[^\\s；，]+")
        .replace(text.filterNot(Char::isISOControl),"[已隐藏]").take(max)

internal fun SourceImportBatch.diagnostics(existing:List<Provider>)=SourceImportDiagnostics(
    summary(existing),rejected.size,rejected.take(500).map {
        it.copy(name=redactedImportText(it.name,100),reason=redactedImportText(it.reason,220))
    })

internal fun validatedImportDiagnostics(raw:String?):SourceImportDiagnostics? = runCatching {
    if(raw.isNullOrBlank())return null
    val obj=JsonParser.parseString(raw).asJsonObject
    val summary=obj.get("summary").asString.take(300)
    val rejected=obj.get("rejectedCount").asInt.coerceIn(0,12_000)
    val issues=obj.getAsJsonArray("issues").take(500).map { n->
        val o=n.asJsonObject
        SourceImportIssue(o.get("index").asInt.coerceIn(1,12_000),o.get("name").asString.take(100),
            o.get("format").asString.take(50),o.get("reason").asString.take(220))
    }
    SourceImportDiagnostics(summary,rejected,issues)
}.getOrNull()

private fun importRank(p:Provider):Int =
    (if(p.usable) 8 else 0) + (if(p.catalogUsable)4 else 0) +
    (if(p.searchUsable&&p.discoveryUsable)2 else 0) +
    (if(p["sourceImportFormat"] in setOf("雾漫/异次元明文","雾漫插件",""))1 else 0)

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
            it.key in discoveryAddresses && (it.value.isJsonArray || it.value.isJsonObject)) }
        .associate { it.key to (if(it.value.isJsonPrimitive)it.value.asString else it.value.toString()) }.toMutableMap()

/** Don't misrepresent an unsupported expression as CSS. Keep its field identifiable,
 * and let the existing engine produce a specific incompatibility diagnostic. */
private fun rejectRule(reason:String) = "@js:unsupported-import-$reason"
private fun mapSelector(raw: String): String {
    if (raw.contains("##") || raw.contains("{{") || Provider.unsafe.containsMatchIn(raw))
        return rejectRule("foreign-expression")
    // Normal CSS, XPath and supported JSONPath are already native selectors.
    return raw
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
    // A comma followed by a request-options JSON object is not an ordinary URL.
    // We intentionally leave unknown options incompatible instead of dropping controls.
    o.nonblank("searchUrl")?.let { raw ->
        if (Regex(",\\s*\\{\\s*[\"']").containsMatchIn(raw))
            fields["ruleSearchUrl"]=rejectRule("url-options")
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
        val allowed=setOf("url","method","body","headers")
        require(request.keySet().all { it in allowed }) { "益达请求含不支持的选项" }
        val url=request.nonblank("url") ?: error("益达缺少搜索请求地址")
        val method=request.text("method")?.uppercase() ?: "GET"
        require(method in setOf("GET","POST")) { "益达请求方式不支持" }
        fields["ruleSearchUrl"]=url
        fields["ruleSearchMethod"]=method
        val headers=request.obj("headers")
        if(headers!=null) {
            require(headers.keySet().all { it.equals("Content-Type",true) }) { "益达请求头需手动适配" }
        }
        val ct=headers?.entrySet()?.firstOrNull { it.key.equals("Content-Type",true) }?.value
        if(method=="POST") {
            fields["ruleSearchBody"]=request.nonblank("body") ?: error("益达缺少声明式搜索请求体")
            fields["ruleSearchContentType"]=ct?.takeIf { it.isJsonPrimitive }?.asString ?: "application/x-www-form-urlencoded"
        } else require(!request.has("body")) { "GET 请求不支持请求体" }
    }
    fields["ruleSearchUrl"]?.let { fields["ruleSearchUrl"]=it.replace("\$keyWord","{{key}}").replace("\$pageIndex","{{page}}") }
    fields["ruleSearchBody"]?.let { fields["ruleSearchBody"]=it.replace("\$keyWord","{{key}}").replace("\$pageIndex","{{page}}") }
    fields["sourceImportFormat"]="益达 JSON 子集"
    return Provider(fields)
}

private fun format(o: JsonObject): String = when {
    o.text("format")?.lowercase()=="mistplugin" || o.has("mistPluginApiVersion") || o.has("mistPluginId") -> "雾漫插件"
    nestedLegadoKeys.any { o.get(it)?.isJsonObject==true } -> "阅读 JSON"
    o.text("format")?.lowercase() in setOf("yida","yds") || (o.has("config") && (o.has("rules") || o.has("rule"))) -> "益达 JSON"
    o.has("bookSourceName") || o.has("sourceName") -> "雾漫/异次元明文"
    else -> "未知格式"
}

internal fun importSourceBatch(text: String): SourceImportBatch {
    val root=runCatching { JsonParser.parseString(text) }.getOrElse {
        return SourceImportBatch(emptyList(), listOf(SourceImportIssue(1,"","未知格式","非 JSON 明文；不支持专用编码或脚本文件")),0,0,0)
    }
    val nodes=if(root.isJsonArray)root.asJsonArray.toList() else listOf(root)
    require(nodes.size <= 12_000) { "图源条目超过限制" }
    val accepted=linkedMapOf<String,Provider>()
    val itemIndices=mutableMapOf<String,Int>()
    val issues=mutableListOf<SourceImportIssue>()
    var duplicates=0
    nodes.forEachIndexed { i, node ->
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
            val p= MistPluginManifest.parse(obj) ?: when(fmt) {
                "阅读 JSON" -> convertLegado(obj)
                "益达 JSON" -> convertYida(obj)
                "雾漫/异次元明文", "雾漫插件" -> {
                    // Historical flat comic maps predate content-type metadata; require
                    // native comic image or discovery/search rule markers.
                    val type=obj.text("bookSourceType") ?: obj.text("sourceType") ?: obj.text("type")
                    require(type==null || type.lowercase() in comicTypes) { "非漫画图源类型" }
                    require(obj.text("format")?.lowercase()!="mistplugin") { "插件清单格式无效" }
                    val flat=flatRules(obj)
                    val provider=Provider(flat)
                    require(Provider.keys.any { provider[it].isNotBlank() } || discoveryAddresses.any { provider[it].isNotBlank() }) { "未找到声明式漫画规则" }
                    if(!flat.containsKey("sourceImportFormat")) flat["sourceImportFormat"]=fmt
                    MistPluginManifest.validateFlat(Provider(flat))
                }
                else -> error("未知格式或专用脚本，需手动适配")
            }
            require(p.canEnable) {
                val manifest=MistPluginManifest.ofProvider(p)
                val searchReason=p.searchUnsupportedReason?.takeIf { manifest==null || SourceCapability.SEARCH in manifest.capabilities }
                val discoverReason=if(manifest?.capabilities?.contains(SourceCapability.DISCOVER)==true)
                    "未提供可用的推荐规则，请检查推荐地址、列表、标题与链接" else null
                val readReason=p.readUnsupportedReason
                listOfNotNull(searchReason,discoverReason,readReason?.takeUnless { it==searchReason }).distinct().joinToString("；").ifBlank { "未提供可用的目录或搜索规则" }
            }
            val old=accepted[p.id]
            if(old!=null) {
                duplicates++
                // Prefer the fully usable, more capable declaration over an incomplete
                // duplicate; among equivalent capabilities prefer native/flat rules.
                if(importRank(p)>importRank(old)){ accepted[p.id]=p;itemIndices[p.id]=i+1 }
            } else { accepted[p.id]=p;itemIndices[p.id]=i+1 }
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
