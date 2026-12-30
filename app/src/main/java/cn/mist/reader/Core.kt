package cn.mist.reader

import com.google.gson.*
import java.io.*
import java.net.*
import java.util.zip.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.*

data class Book(
    val id: String,
    val title: String,
    val source: String = "",
    val cover: String = "",
    val pages: List<String>? = null,
    val sid: String = "",
    val url: String = "",
    val intro: String = "",
    val author: String = "",
    val comicId: String = "",
    val local: Boolean = false,
    val requestHeaders: Map<String, String>? = null,
    val variables: Map<String, String>? = null,
)

data class Chapter(
    val name: String,
    val url: String = "",
    val requestHeaders: Map<String, String>? = null,
    val variables: Map<String, String>? = null,
    // Generated ordinal labels are not evidence of cross-source chapter identity.
    val syntheticName: Boolean = false,
)

data class Spot(
    val book: Book,
    val chapter: Chapter,
    val page: Int,
    val total: Int,
    val time: Long = System.currentTimeMillis(),
)

data class Saved(
    val book: Book,
    val chapter: Chapter,
    val folder: String,
    val count: Int,
    val bytes: Long,
    val order: Int,
    // Null for old records: never guess that current URL order matches them.
    val pageAddressFingerprint: String? = null,
)

/** Import-only aliases are explicit declarative field names, not guessed script adapters. */
private val providerFieldAliases=mapOf(
    "bookSourceName" to listOf("sourceName"), "bookSourceUrl" to listOf("sourceUrl"),
    "ruleSearchUrl" to listOf("searchUrl"), "ruleSearchList" to listOf("ruleSearchBookList","searchList"),
    "ruleSearchName" to listOf("ruleSearchBookName","searchName"),
    "ruleSearchNoteUrl" to listOf("ruleSearchBookUrl","ruleSearchDetailUrl","searchBookUrl"),
    "ruleSearchCoverUrl" to listOf("ruleSearchBookCoverUrl","searchCoverUrl"),
    "ruleSearchAuthor" to listOf("ruleSearchBookAuthor","searchAuthor"),
    "ruleChapterList" to listOf("ruleCatalogList","chapterList"),
    "ruleChapterName" to listOf("ruleCatalogName","chapterName"),
    "ruleContentUrl" to listOf("ruleChapterLink","ruleChapterContentUrl","chapterLink"),
    "ruleBookContent" to listOf("rulePageList","ruleImageList","bookContent"),
)
/** Old optional paging aliases are accepted only when declarative. An unsupported
 * legacy script remains ignored, so previously readable sources are not disabled. */
private fun legacyPagingRule(key:String,rules:Map<String,String>):String? {
    val alias=when(key) {
        "ruleChapterNextUrl"->"ruleChapterUrlNext"
        "ruleContentNextUrl"->"ruleContentUrlNext"
        else->return null
    }
    return rules[alias]?.takeIf { it.isNotBlank() && !Provider.unsafe.containsMatchIn(it) }?.takeIf {
        runCatching { val expr=parseRule(it).expression;require(expr.isNotBlank());validateSelection(expr) }.isSuccess
    }
}
private val explicitCurrentPageMarkers=setOf("-","\"\"","''")
private val missingRuleMarkers=setOf("","\"\"","''","#","-")

data class Provider(val rules: Map<String, String>, val active: Boolean = false, val stableId: String? = null) {
    operator fun get(k: String):String = rules[k]?.takeIf { it.isNotBlank() }
        ?: providerFieldAliases[k].orEmpty().firstNotNullOfOrNull { rules[it]?.takeIf(String::isNotBlank) }
        ?: legacyPagingRule(k,rules).orEmpty()

    val name get() = this["bookSourceName"]
    val host get() = this["bookSourceUrl"]
    val legacyRemoteIdentity get() = listOf(name, host, this["ruleSearchUrl"]).joinToString("|")
    @Transient @Volatile private var cachedRemoteIdentity:String?=null
    val remoteIdentity:String get() {
        cachedRemoteIdentity?.let{return it}
        return "$name|$host|rules-v2:${sourceRuleIdentity(this)}".also{cachedRemoteIdentity=it}
    }
    internal fun withCurrentRemoteId():Provider {
        val identity=remoteIdentity
        return copy(stableId=identity).also { it.cachedRemoteIdentity=identity }
    }
    // Subscription updates may replace a search rule. Retain the local identity only
    // within the exact same named website; never accept arbitrary remote IDs.
    val id get() = stableId?.takeIf { validStableSourceId(it) } ?: legacyRemoteIdentity
    fun validStableSourceId(value: String): Boolean =
        value.length in 1..16384 && value.startsWith("$name|$host|") && !value.removePrefix("$name|$host|").startsWith("mistplugin:")

    /** An explicit single-page marker is a native current-catalog URL, not an invented chapter. */
    val contentUrlRule:String get() = this["ruleContentUrl"].let { raw ->
        if(raw.trim() in explicitCurrentPageMarkers) "@pageUrl" else raw
    }

    private fun identityIssue():String? {
        identityCheck?.let{return it.issue}
        val issue=when {
            isRetiredPlugin(this) -> "旧插件格式不支持，请使用雾漫原生图源"
            name.isBlank() -> "缺少图源名称"
            publicSourceWebsite(this)==null -> "仅支持不含凭据的公网 HTTP(S)"
            else -> null
        }
        identityCheck=CapabilityCheck(issue)
        return issue
    }

    private fun ruleIssue(selected:List<String>):String? {
        for(key in selected) {
            val raw=if(key=="ruleContentUrl")contentUrlRule else this[key]
            if(raw.trim() in missingRuleMarkers) return "缺少必要规则：$key"
            if(raw.startsWith("@js:unsupported-credential-"))return "$key：包含不支持的凭据或授权字段"
            if(raw.startsWith("@js:unsupported-limit-"))return "$key：原规则长度超过限制"
            try {
                val spec=parseRule(if(key=="ruleSearchUrl")legacySearchForm(raw)?.urlRule ?: raw else raw)
                require(key=="ruleContentUrl" || !spec.expression.contains("@pageUrl",true)) { "当前页规则仅用于章节地址" }
                if(key=="ruleSearchUrl") {
                    val url=searchTemplate(spec.expression,"test",1,spec.queryCharset)
                    require(absolute(host,url).isNotEmpty()) { "搜索地址无效或不安全" }
                    require(!hasStaticCredential(url)) { "搜索模板含静态凭据" }
                    searchRequest(this,"test",1)
                    require(this["ruleSearchQueryMode"] in setOf("", "publicIndex")) { "搜索模式不受支持" }
                    if(this["ruleSearchNextUrl"].isNotBlank()) {
                        require(this["ruleSearchQueryMode"]!="publicIndex" && legacySearchForm(raw)==null &&
                            this["ruleSearchMethod"].trim().uppercase() in setOf("","GET")){"游标搜索必须为同源公开 HTTPS GET"}
                        require(samePublicPipelineUrl(host,query("test",1))!=null){"游标搜索必须为同源公开 HTTPS"}
                    }
                    if(this["ruleSearchQueryMode"]=="publicIndex") {
                        require(legacySearchForm(raw)==null && this["ruleSearchMethod"].trim().uppercase() in setOf("","GET")) { "公开列表筛选只支持 GET" }
                        val count=publicIndexPageCount(this)
                        val origin=host.toHttpUrlOrNull() ?:error("公开列表地址无效")
                        val urls=(1..count).map{page->
                            val first=query("a",page)
                            val second=query("b",page)
                            require(first.isNotBlank() && first==second) { "公开列表不能按关键词变更请求地址" }
                            val u=first.toHttpUrlOrNull() ?:error("公开列表地址无效")
                            require(u.isHttps && origin.isHttps && u.host==origin.host && u.port==origin.port && !hasStaticCredential(first)) { "公开列表需同源 HTTPS 无凭据地址" }
                            first
                        }
                        require(if(count==1)query("a",2)==urls.single() else urls.distinct().size==count) { "公开列表分页声明无效" }
                    }
                } else {
                    if(key in listOf("ruleSearchList","ruleChapterList")) require(!hasNativeValueBranch(spec.expression)) { "原生值转换不支持结构化列表" }
                    validateSelection(spec.expression)
                }
            }catch(e:Exception) { return "$key：${e.message ?: "不支持的规则"}" }
        }
        return null
    }

    private fun publicFlowIssue(prefix:String,nextKey:String):String? {
        val stepKey=prefix+"RequestSteps"; val pageKey=prefix+"Paging"
        val steps=this[stepKey]; val paging=this[pageKey]
        if(steps.isBlank()&&paging.isBlank())return null
        fun invalid(key:String,block:()->Unit):String?=try{block();null}catch(e:Exception){ "$key："+(e.message ?: "公开流程声明无效") }
        if(steps.isNotBlank()){
            invalid(stepKey){
                require(guardedFlowAddress(host,host)!=null){"公开请求只支持 HTTPS"}
                parsePublicReadSteps(steps)
                if(prefix=="ruleChapter")require(this["ruleChapterUrl"].isBlank()){"与旧目录跳转规则不能同时使用"}
            }?.let{return it}
        }
        if(paging.isNotBlank()){
            invalid(pageKey){
                require(guardedFlowAddress(host,host)!=null){"结构化分页只支持 HTTPS"}
                require(this[nextKey].isBlank()){"结构化分页与下一页链接不能同时使用"}
                parsePublicPaging(paging)
            }?.let{return it}
        }
        if(prefix=="ruleSearch")return invalid(if(steps.isNotBlank())stepKey else pageKey){
            require(legacySearchForm(this["ruleSearchUrl"])==null && this["ruleSearchMethod"].trim().uppercase() in setOf("","GET") &&
                this["ruleSearchQueryMode"].isBlank()){"公开流程搜索必须为同源 HTTPS GET"}
            require(guardedFlowAddress(host,query("test",1))!=null){"公开流程搜索必须为同源 HTTPS GET"}
        }
        return null
    }

    /** Static rule checks are pure for the immutable provider rules. Cache the result on
     * this record, not on a name/host or global mutable list; copy(rules=...) starts fresh.
     * Transient fields never enter exported/backup JSON. This avoids reparsing hundreds
     * of identical selectors each time import preview counts capabilities. */
    private data class CapabilityCheck(val issue:String?)
    @Transient @Volatile private var identityCheck:CapabilityCheck?=null
    @Transient @Volatile private var searchCheck:CapabilityCheck?=null
    @Transient @Volatile private var readCheck:CapabilityCheck?=null
    @Transient @Volatile private var catalogCheck:CapabilityCheck?=null
    @Transient @Volatile private var discoverCheck:Boolean?=null

    val searchUnsupportedReason:String? get() {
        searchCheck?.let { return it.issue }
        val issue=try { identityIssue() ?: publicFlowIssue("ruleSearch","ruleSearchNextUrl") ?: ruleIssue(searchKeys+listOf("ruleSearchNextUrl").filter{this[it].isNotBlank()}) }
            catch(_:Exception) { "规则格式无效" }
        searchCheck=CapabilityCheck(issue)
        return issue
    }
    val readUnsupportedReason:String? get() {
        readCheck?.let { return it.issue }
        val issue=try {
            identityIssue() ?: literalDomRuleIssue(this) ?: publicFlowIssue("ruleChapter","ruleChapterNextUrl") ?: publicFlowIssue("ruleContent","ruleContentNextUrl") ?: if(this["ruleImageResolve"].isNotBlank() &&
                host.toHttpUrlOrNull()?.isHttps!=true) "中间画页需要 HTTPS 图源"
            else if(this["ruleBookContentDecoder"].trim() !in missingRuleMarkers)
                "图片需要专用解码器" else ruleIssue(readKeys+listOf("ruleChapterUrl","ruleChapterNextUrl","ruleContentNextUrl","ruleImageResolve").filter{this[it].trim() !in missingRuleMarkers})
        }catch(_:Exception){"规则格式无效"}
        readCheck=CapabilityCheck(issue)
        return issue
    }
    val searchUsable:Boolean get()=searchUnsupportedReason==null
    val catalogUnsupportedReason:String? get() {
        catalogCheck?.let { return it.issue }
        // Full read validation includes every required/optional catalog rule.
        readCheck?.let { if(it.issue==null) { catalogCheck=CapabilityCheck(null);return null } }
        val issue=try {
            identityIssue() ?: publicFlowIssue("ruleChapter","ruleChapterNextUrl") ?: ruleIssue(listOf("ruleChapterList","ruleContentUrl")+listOf("ruleChapterUrl","ruleChapterNextUrl").filter{this[it].trim() !in missingRuleMarkers})
        }catch(_:Exception){"目录规则格式无效"}
        catalogCheck=CapabilityCheck(issue)
        return issue
    }
    val catalogUsable:Boolean get()=catalogUnsupportedReason==null
    val readUsable:Boolean get()=readUnsupportedReason==null
    val discoveryUsable:Boolean get() {
        discoverCheck?.let { return it }
        val enabled=runCatching {
            rules.keys.any { it in discoveryUrlKeys } && identityIssue()==null &&
                discoveryFeeds(if(active)this else copy(active=true)).isNotEmpty()
        }.getOrDefault(false)
        discoverCheck=enabled
        return enabled
    }
    /** Independent entry capabilities: a source can be useful without native pages. */
    val canEnable:Boolean get()=!isRetiredPlugin(this) && (searchUsable || discoveryUsable)
    val enableUnsupportedReason:String? get()=if(canEnable)null else searchUnsupportedReason ?: "未提供可用搜索或推荐规则"
    /** Null means native reading and at least one entry capability are supported. */
    val unsupportedReason:String? get()=if(canEnable)readUnsupportedReason else enableUnsupportedReason
    val usable:Boolean get()=canEnable && readUsable

    /** Safe omissions/aliases: warnings do not claim the omitted branch will work. */
    val compatibilityWarnings: List<String>
        get() = (keys + listOf("ruleChapterUrl","ruleSearchCoverUrl","ruleSearchAuthor","ruleIntroduce","ruleChapterName"))
            .mapNotNull { key ->
                val raw = if(key=="ruleContentUrl") contentUrlRule else this[key]
                if (raw.isBlank()) null else try {
                    val spec = parseRule(raw)
                    if(key!="ruleSearchUrl") validateSelection(spec.expression)
                    val notices=spec.warnings.toMutableList()
                    if(key=="ruleSearchUrl" && legacySearchForm(raw)!=null)notices+="旧式搜索表单已映射至受限 HTTPS POST"
                    if(key=="ruleContentUrl" && this[key].trim() in explicitCurrentPageMarkers) notices += "当前页面作为章节地址"
                    if(rules[key].isNullOrBlank() && raw.isNotBlank()) notices += "使用声明式别名字段"
                    notices.takeIf { it.isNotEmpty() }?.joinToString("、")?.let { "$key：$it" }
                } catch (_: Exception) {
                    if (key in keys) null else "$key：附加规则不支持，已忽略"
                }
            }.take(8)

    fun query(word: String, page: Int): String = try {
        val spec=parseRule(legacySearchForm(this["ruleSearchUrl"])?.urlRule ?: this["ruleSearchUrl"])
        val raw=searchTemplate(spec.expression,word,page,spec.queryCharset)
        if(hasStaticCredential(raw)) "" else absolute(host,raw)
    } catch(_:Exception) { "" }

    companion object {
        val searchKeys="ruleSearchUrl ruleSearchList ruleSearchName ruleSearchNoteUrl".split(" ")
        val readKeys="ruleChapterList ruleContentUrl ruleBookContent".split(" ")
        val keys=searchKeys+readKeys
        // Only declarative syntax is allowed. XPath predicates such as [@class="a"] are not code.
        val unsafe = Regex(
            "(?:@?js:|</?js\\b|javascript:|:_\\w+_|@http\\b|@web\\b|\\bjava\\.|\\bpackages\\.|@\\{|\\beval\\s*\\()",
            RegexOption.IGNORE_CASE,
        )
    }
}

fun parseSources(text: String): List<Provider> {
    val data = JsonParser.parseString(text)
    return (if (data.isJsonArray) data.asJsonArray.toList() else listOf(data))
        .filter { it.isJsonObject }
        .mapNotNull { obj ->
            val fields =
                obj.asJsonObject
                    .entrySet()
                    .filter {
                        it.key !in setOf("id", "active", "enable") && (it.value.isJsonPrimitive ||
                            (it.key in discoveryUrlKeys && (it.value.isJsonArray || it.value.isJsonObject)) || isPublicFlowJsonField(it.key,it.value))
                    }
                    .associate { it.key to if (it.value.isJsonPrimitive) it.value.asString else it.value.toString().take(65536) }
            Provider(fields).takeIf { it.name.isNotBlank() }
        }
        .distinctBy { it.id }
        .also { require(it.isNotEmpty()) { "未识别到图源" } }
}

fun merge(old: List<Provider>, incoming: List<Provider>): List<Provider> {
    val byId = old.associateBy { it.id }.toMutableMap()
    incoming.forEach { byId[it.id] = it.copy(active = byId[it.id]?.active == true && it.canEnable) }
    return byId.values.toList()
}

fun readLimit(input: InputStream, max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16384)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        require(out.size() + n <= max) { "内容超过大小限制" }
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

fun unpack(bytes: ByteArray): String {
    val raw = bytes.toString(Charsets.UTF_8).trim().removePrefix("\uFEFF")
    if (raw.startsWith("[") || raw.startsWith("{")) return raw
    val data =
        if (bytes.firstOrNull()?.toInt() in listOf(31, 120)) bytes
        else java.util.Base64.getMimeDecoder().decode(raw)
    val stream = data.inputStream()
    val decoded =
        when (data.firstOrNull()?.toInt()) {
            31 -> GZIPInputStream(stream)
            120 -> InflaterInputStream(stream)
            else -> stream
        }
    return decoded.use { readLimit(it, 24000000) }.toString(Charsets.UTF_8)
}

fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

// Android mobile networks may expose a public IPv4 endpoint as a DNS64 IPv6 address.
// Check the embedded IPv4 target, never trust a translation prefix blindly.
private val wellKnownNat64 = byteArrayOf(0, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
@Volatile private var nat64PrefixReader: () -> ByteArray? = { null }

fun configureNat64Prefix(reader: () -> ByteArray?) {
    nat64PrefixReader = reader
}

private fun activeNat64Prefix(): ByteArray? =
    runCatching { nat64PrefixReader()?.takeIf { it.size == 12 } }.getOrNull()

internal fun publicAddress(a: InetAddress, nat64Prefix: ByteArray? = null): Boolean {
    if (a.isAnyLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
        a.isSiteLocalAddress || a.isMulticastAddress
    ) return false
    val raw = a.address
    val bytes = raw.map { it.toInt() and 0xff }
    if (bytes.size == 4) {
        val (x, y, z, _) = bytes
        return x in 1..223 && x != 127 &&
            !(x == 100 && y in 64..127) &&
            !(x == 192 && y == 0 && z in 0..2) &&
            !(x == 198 && y in 18..19) &&
            !(x == 198 && y == 51 && z == 100) &&
            !(x == 203 && y == 0 && z == 113)
    }
    if (raw.size != 16) return false
    val prefix = raw.copyOfRange(0, 12)
    // Android LinkProperties reports a /96 Pref64 if the active network uses NAT64.
    // Allow the well-known prefix or an OS-advertised translation prefix in globally
    // routed space / the RFC 8215 local translation block. Reject arbitrary ULA,
    // link-local, and other reserved prefixes as before.
    val globalUnicast = bytes[0] in 0x20..0x3f &&
        !(bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0x0d && bytes[3] == 0xb8) &&
        !(bytes[0] == 0x20 && bytes[1] == 0x02)
    val platformTranslation = nat64Prefix?.size == 12 && prefix.contentEquals(nat64Prefix) &&
        (globalUnicast || bytes.take(6) == listOf(0, 0x64, 0xff, 0x9b, 0, 1))
    if (prefix.contentEquals(wellKnownNat64) || platformTranslation) {
        return publicAddress(InetAddress.getByAddress(raw.copyOfRange(12, 16)))
    }
    // IPv6 global unicast only; refuse local, mapped, unrecognized translation, and documentation ranges.
    return globalUnicast // 6to4 can encode private addresses
}

/** A mixed DNS response must not suppress a reachable public address.
 * Return only approved addresses; OkHttp will never receive the rejected ones.
 */
internal fun approvedDnsAddresses(found: List<InetAddress>, nat64Prefix: ByteArray? = null): List<InetAddress> =
    found.filter { publicAddress(it, nat64Prefix) }.distinct()

private fun publicHost(host: String): Boolean {
    val h = host.trimEnd('.').lowercase()
    if (h.isEmpty() || h == "localhost" || h.endsWith(".localhost") ||
        h.endsWith(".local") || h.endsWith(".internal") || h.endsWith(".lan") ||
        h.endsWith(".home") || h.endsWith(".onion")
    ) return false
    if (h.contains(':') || h.matches(Regex("[0-9.]+"))) {
        return try { publicAddress(InetAddress.getByName(h), activeNat64Prefix()) } catch (_: Exception) { false }
    }
    return h.contains('.')
}

/** Do not turn an unfilled site-template placeholder into a navigable comic. */
private fun unresolvedRuleTemplate(text:String):Boolean =
    text.contains("{{") && text.contains("}}") ||
        text.contains("%7B%7B",true) && text.contains("%7D%7D",true)

fun absolute(base: String, path: String): String {
    if (path.isBlank() || path.startsWith("#") || path.any { it.code < 32 } ||
        path.contains("{{") || path.contains("}}") || unresolvedRuleTemplate(path)) return ""
    val u = path.toHttpUrlOrNull() ?: base.toHttpUrlOrNull()?.resolve(path) ?: return ""
    return if (u.username.isEmpty() && u.password.isEmpty() && publicHost(u.host)) u.toString() else ""
}

private fun hasStaticCredential(raw: String): Boolean {
    // Fixed credentials may not be embedded in imported search configurations.
    val query=raw.substringAfter('?', "").substringBefore('#')
    return query.split('&').any { p ->
        val key=runCatching { URLDecoder.decode(p.substringBefore('='), "UTF-8") }.getOrDefault("").lowercase()
        key in setOf("cookie","authorization","password","passwd","access_token","session","sessionid","secret","api_key","token") &&
            p.substringAfter('=', "").isNotBlank()
    }
}

/** Validate only the configured public website for an explicit browser tap; no DNS or HTTP
 * request is made here. Reject unsafe literals, user info and static query credentials. */
fun publicSourceWebsite(provider: Provider): String? {
    val raw=provider.host.trim()
    if(raw.length !in 1..4096 || !raw.startsWith("http://",true) && !raw.startsWith("https://",true) ||
        raw.any { it.code < 32 || it.code==127 } || Provider.unsafe.containsMatchIn(raw) || hasStaticCredential(raw)) return null
    return absolute("",raw).takeIf { it.isNotBlank() }
}

private val metadata = Regex("(?i)@(header|charset|put):")
private val explicitMethod = Regex("(?i)@[a-z0-9_-]+=")
private val interpolation = Regex("""\{(\$[^{}]+)\}""")
private val getVariable = Regex("""@get:\{([A-Za-z_][A-Za-z0-9_]{0,31})\}""", RegexOption.IGNORE_CASE)
private val template = Regex("""\{\{\s*([^{}]{1,80}?)\s*\}\}|searchKey|searchPage""")
private val staticHeaderNames = mapOf(
    "referer" to "Referer",
    "user-agent" to "User-Agent",
    "accept" to "Accept",
    "accept-language" to "Accept-Language",
    "accept-encoding" to "Accept-Encoding",
    "x-requested-with" to "X-Requested-With",
    "sec-ch-ua" to "Sec-CH-UA",
    "sec-ch-ua-mobile" to "Sec-CH-UA-Mobile",
    "sec-ch-ua-platform" to "Sec-CH-UA-Platform",
    "platform" to "platform",
    "version" to "version",
)
private const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/128.0 Mobile Safari/537.36"
private const val MAX_NODES = 4000

/** Extract only the explicitly safe leading fallback already recognized by the parser.
 * No raw external expression is returned or executed. */
internal fun compiledSafeImportFallback(raw:String):String? = runCatching {
    val parsed=parseRule(raw)
    parsed.expression.takeIf { parsed.warnings.any{it.contains("仅保留前置声明式备选")} &&
        it.isNotBlank() && !Provider.unsafe.containsMatchIn(it) }
}.getOrNull()

private data class RuleSpec(
    val expression: String,
    val headers: Map<String, String> = emptyMap(),
    val charset: String? = null,
    val put: Map<String, String> = emptyMap(),
    val warnings: List<String> = emptyList(),
    val queryCharset:String? = null,
)

/** Split only outside quoted strings and selector bracket/parenthesis groups. */
private fun splitOuter(text: String, separators: List<String>): List<String> {
    val result = mutableListOf<String>()
    var quote: Char? = null
    var depth = 0
    var start = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch == '\\') { i += 2; continue }
        if (quote != null) {
            if (ch == quote) quote = null
        } else if (ch == '\'' || ch == '"') {
            quote = ch
        } else if (ch in "([{") {
            depth++
        } else if (ch in ")]}") {
            if (depth > 0) depth--
        } else if (depth == 0) {
            val sep = separators.firstOrNull { text.startsWith(it, i) }
            if (sep != null) {
                result += text.substring(start, i)
                i += sep.length
                start = i
                continue
            }
        }
        i++
    }
    result += text.substring(start)
    return result
}

private fun unquote(value: String): String {
    val t = value.trim()
    if (t.startsWith('"') && t.endsWith('"') && t.length >= 2) {
        val e = JsonParser.parseString(t)
        require(e.isJsonPrimitive && e.asJsonPrimitive.isString) { "仅支持字符串元数据" }
        return e.asString
    }
    if (t.startsWith('\'') && t.endsWith('\'') && t.length >= 2)
        return t.substring(1, t.lastIndex)
    return t
}

private fun objectMetadata(text: String): Map<String, String> {
    val t = text.trim()
    require(t.startsWith("{") && t.endsWith("}") && t.length <= 4096) { "元数据必须是短对象" }
    val body = t.substring(1, t.lastIndex)
    if (body.isBlank()) return emptyMap()
    val out = linkedMapOf<String, String>()
    for (entry in splitOuter(body, listOf(","))) {
        val pair = splitOuter(entry, listOf(":"))
        require(pair.size >= 2) { "元数据格式错误" }
        val key = unquote(pair.first())
        require(key.length in 1..64 && key !in out) { "元数据字段重复或无效" }
        out[key] = unquote(pair.drop(1).joinToString(":"))
    }
    require(out.size <= 8) { "元数据字段太多" }
    return out
}

internal fun safeHeader(name: String, value: String, allowContext: Boolean = false): Pair<String,String> {
    val canonical = staticHeaderNames[name.lowercase()]
        ?: error("不支持凭据、Cookie 或自定义请求头")
    require(value.length in 1..1024 && value.all { it.code in 32..126 }) { "请求头无效" }
    require(!value.contains("{{") && !Provider.unsafe.containsMatchIn(value)) { "动态请求头不支持脚本" }
    when (canonical) {
        "Referer" -> require((allowContext && value.lowercase() in listOf("host", "thispage")) ||
            (absolute("", value).isNotEmpty() && !hasStaticCredential(value))) {
            "Referer 必须是不含凭据的公开 HTTP(S) 或 host/thisPage"
        }
        "Accept-Encoding" -> require(value.equals("gzip",true) || value.equals("identity",true)) { "不支持该压缩请求头" }
        "X-Requested-With" -> require(value=="XMLHttpRequest") { "不支持该请求头值" }
        "platform", "version" -> require(value.matches(Regex("[0-9A-Za-z._-]{1,32}"))) { "版本请求头无效" }
    }
    return canonical to value
}

private val allowedCharsets=setOf("UTF-8","GB18030","GBK","GB2312","BIG5","SHIFT_JIS","EUC-KR")
private val legacyCharsetSuffix=Regex("(?i)\\|char(?:set)?=([A-Za-z0-9_-]{1,24})\\s*$")
private val fixedPageAlias=Regex("(?i)^@js:\\s*(?:baseUrl|thisPage)\\s*;?$")
private val valueOrPageAlias=Regex("(?is)^(.{1,4096}?)@js:\\s*result\\s*\\?\\s*result\\s*:\\s*(?:baseUrl|thisPage)\\s*;?$")
// Only the exact append-static-header form. Not a JS interpreter: no variables, calls,
// escaped expression or second instruction can reach this rewrite.
private val staticHeaderAlias=Regex("(?is)^(.{1,4096}?)<js>\\s*result\\s*\\+\\s*'(@header:\\{[^'\\r\\n]{1,4096}\\})'\\s*;?\\s*</js>$")

/** Pure parsing and selector syntax results are reused only inside one import's
 * worker thread. No cross-import/global source or credential cache. A failed
 * validation is never memoized, and URL/method/host checks stay per Provider. */
private class ImportSyntaxMemo {
    val rules=HashMap<String,RuleSpec>()
    val selectors=HashSet<String>()
}
private val importSyntaxMemo=ThreadLocal<ImportSyntaxMemo?>()
internal fun <T> withImportSyntaxMemo(block:()->T):T {
    val previous=importSyntaxMemo.get()
    if(previous!=null)return block()
    importSyntaxMemo.set(ImportSyntaxMemo())
    return try{block()}finally{importSyntaxMemo.remove()}
}
private fun parseRule(input:String):RuleSpec {
    val memo=importSyntaxMemo.get() ?: return parseRuleUncached(input)
    memo.rules[input]?.let{return it}
    val result=parseRuleUncached(input)
    if(input.length<=4096&&memo.rules.size<512)memo.rules[input]=result
    return result
}

private fun parseRuleUncached(input: String): RuleSpec {
    require(input.length <= 65536) { "规则过长" }
    var raw=compileNativeAlias(input).trim()
    val warnings=mutableListOf<String>()
    if(raw!=input.trim())warnings+="旧规则已转换为受限原生声明式规则"
    var queryCharset:String?=null
    legacyCharsetSuffix.find(raw)?.let { m ->
        val cs=m.groupValues[1].uppercase()
        if(cs in allowedCharsets) { queryCharset=cs;warnings+="兼容旧式字符编码后缀";raw=raw.substring(0,m.range.first).trimEnd() }
        else error("不支持的旧式字符编码")
    }
    staticHeaderAlias.matchEntire(raw)?.let { m->
        if(!Provider.unsafe.containsMatchIn(m.groupValues[1])) {
            raw=m.groupValues[1]+m.groupValues[2]
            warnings+="固定请求头表达式改用声明式请求头"
        }
    }
    val markers=metadata.findAll(raw).toList()
    var expression=raw.substring(0,markers.firstOrNull()?.range?.first ?: raw.length).trim()
    if(fixedPageAlias.matches(expression)) {
        expression="@pageUrl";warnings+="固定页面地址表达式改用原生当前页"
    } else valueOrPageAlias.matchEntire(expression)?.let { m->
        if(!Provider.unsafe.containsMatchIn(m.groupValues[1])) {
            expression=m.groupValues[1]+"||@pageUrl";warnings+="固定空值回退改用原生当前页"
        }
    }
    if(Provider.unsafe.containsMatchIn(expression)) {
        // Preserve only explicit declarative alternatives BEFORE the unsupported branch.
        // Never attempt to interpret a suffix of JavaScript as a selector. Metadata after
        // the rejected branch might belong to its code, so discard it entirely.
        val branches=splitOuter(expression,listOf("||"))
        val prefix=branches.takeWhile { it.isNotBlank() && !Provider.unsafe.containsMatchIn(it) }
        if(branches.size>1 && prefix.isNotEmpty() && prefix.none {
                it.trim().startsWith("http",true) || it.trim().startsWith('/') && !it.trim().startsWith("//")
            }) {
            expression=prefix.joinToString("||")
            require(expression.length<=4096) { "选择器或 URL 模板过长" }
            warnings+="仅保留前置声明式备选，未执行后续专用规则"
            return RuleSpec(expression,warnings=warnings,queryCharset=queryCharset)
        }
        if(Regex(":_\\w+_").containsMatchIn(expression)) error("专用编码规则暂不支持")
        error("需要外部脚本或专用桥接，暂不支持")
    }
    require(expression.length <= 4096) { "选择器或 URL 模板过长" }
    val headers = linkedMapOf<String,String>()
    val put = linkedMapOf<String,String>()
    var cs: String? = null
    for ((i, m) in markers.withIndex()) {
        val data = raw.substring(m.range.last + 1, markers.getOrNull(i + 1)?.range?.first ?: raw.length).trim()
        when (m.groupValues[1].lowercase()) {
            "header" -> {
                val pairs = try { objectMetadata(data) } catch (_: Exception) {
                    warnings += "无法解析请求头，已忽略"
                    emptyMap()
                }
                for ((k,v) in pairs) {
                    try {
                        val (name, value) = safeHeader(k, v, true)
                        if (name !in headers) headers[name] = value
                        else warnings += "重复请求头已忽略"
                    } catch (_: Exception) {
                        warnings += if (k.equals("Cookie",true) || k.equals("Authorization",true))
                            "已忽略凭据请求头" else "已忽略不支持的请求头"
                    }
                }
            }
            "charset" -> {
                val normalized = try { unquote(data).uppercase() } catch (_: Exception) { "" }
                if(normalized in allowedCharsets) cs = normalized
                else warnings += "不支持该字符编码，使用默认"
            }
            "put" -> {
                val values = try { objectMetadata(data) } catch (_:Exception) {
                    warnings += "无法解析选择器变量，已忽略"
                    emptyMap()
                }
                for ((name, selector) in values) {
                    try {
                        require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,31}")) && name !in put)
                        val simple = Regex("""\{\{\s*result\.([A-Za-z_][A-Za-z0-9_.]{0,127})\s*\}\}""")
                        val sel = simple.matchEntire(selector)?.let { "$." + it.groupValues[1] } ?: selector
                        require(!sel.contains("{{") && !Provider.unsafe.containsMatchIn(sel))
                        validateSelection(sel)
                        put[name] = sel
                    } catch (_: Exception) { warnings += "不支持的变量声明，已忽略" }
                }
            }
        }
    }
    require(headers.size <= 8 && put.size <= 8) { "元数据字段太多" }
    return RuleSpec(expression, headers, cs, put, warnings.distinct(), queryCharset)
}

private fun searchTemplate(raw: String, word: String, page: Int, queryCharset:String?=null, escapeWord: ((String)->String)?=null): String {
    require(raw.isNotBlank() && !explicitMethod.containsMatchIn(raw)) { "仅支持 GET 搜索" }
    require(page in 1..10000) { "页码越界" }
    val result = template.replace(raw) {
        val token = it.groupValues[1].ifEmpty { it.value }.filterNot(Char::isWhitespace)
        when (token) {
            "searchKey", "key" -> escapeWord?.invoke(word) ?: if(queryCharset==null)encode(word)
                else URLEncoder.encode(word,queryCharset).replace("+","%20")
            "searchPage", "page" -> page.toString()
            else -> {
                val normalized=token.replace(Regex("""\bpage\b"""),"searchPage")
                if(normalized=="searchPage-1")return@replace (page-1).toString()
                val n = Regex("""\(searchPage-1\)\*(\d{1,4})""").matchEntire(normalized)?.groupValues?.get(1)
                    ?: Regex("""(\d{1,4})\*\(searchPage-1\)""").matchEntire(normalized)?.groupValues?.get(1)
                val limit = n?.toIntOrNull() ?: error("搜索模板需要专用脚本")
                require(limit in 1..1000) { "分页参数过大" }
                ((page - 1) * limit).toString()
            }
        }
    }
    require(!result.contains("{{") && !result.contains("}}")) { "未知的动态模板" }
    return result
}

/** POST is available only to public search endpoints with a narrow read-only payload.
 * Arbitrary HTTP methods, operation names, credential fields, and redirects are rejected. */
private class ApprovedSearchPost
private class SameOriginPaging
private class PublicPipelineRequest(val origin:String,val literalDom:Boolean=false)
private val searchParameterNames = setOf("q","k","query","keyword","keywords","key","search","searchkey","searchword","word","text","name","title","comicname","page","p","pageno","pagenum","pageindex","pagesize","pagecount","limit","offset","start","count","size","type","searchtype","category","sort","order","lang","language")
private fun postSearchAddress(url:String, source:String): Boolean {
    val u=url.toHttpUrlOrNull() ?: return false
    val origin=source.toHttpUrlOrNull() ?: return false
    if(!u.isHttps || u.host!=origin.host || u.port!=origin.port || !origin.isHttps || hasStaticCredential(url))return false
    if(u.queryParameterNames.any { it.lowercase() !in searchParameterNames })return false
    val segments=u.pathSegments.map { it.lowercase() }.filter(String::isNotEmpty)
    val searchEndpoints=setOf("search","query","searchcomic","comicsearch","searchbook","searchcomics","search.php","search.json")
    val routePrefixes=setOf("api","rest","public","comic","comics","book","books","manga","catalog","mobile","web","app","open","front","index")
    return segments.lastOrNull() in searchEndpoints && segments.dropLast(1).all { it in routePrefixes || it.matches(Regex("v[0-9]{1,3}")) }
}
internal fun publicIndexPageCount(s:Provider):Int {
    val value=s["ruleSearchIndexPages"]
    if(value.isBlank())return 1
    require(value.matches(Regex("[1-4]"))) { "公开列表分页最多四页" }
    return value.toInt()
}
internal fun searchRequest(s:Provider,word:String,page:Int,headers:Map<String,String> = emptyMap()):Request {
    val url=s.query(word,page)
    require(url.isNotBlank() && word.length<=1024) { "搜索地址或关键词无效" }
    val legacy=legacySearchForm(s["ruleSearchUrl"])
    require(legacy==null || listOf("ruleSearchMethod","ruleSearchBody","ruleSearchContentType").all{s[it].isBlank()}) { "搜索请求声明冲突" }
    val method=if(legacy!=null)"POST" else s["ruleSearchMethod"].trim().uppercase().ifBlank{"GET"}
    val raw=legacy?.body ?: s["ruleSearchBody"].trim()
    val type=if(legacy!=null)"application/x-www-form-urlencoded" else s["ruleSearchContentType"].trim().lowercase()
    val builder=Request.Builder().url(url)
    if(runCatching { safeHeader("Referer",s.host) }.isSuccess)builder.header("Referer",s.host)
    headers.forEach { (k,v)-> val (name,value)=safeHeader(k,v);if(name!="Accept-Encoding")builder.header(name,value) }
    if(method=="GET") {
        require(raw.isEmpty() && type.isEmpty()) { "GET 搜索不得包含请求体" }
        return builder.build()
    }
    require(method=="POST" && postSearchAddress(url,s.host)) { "仅支持同源 HTTPS 的公开只读搜索 POST" }
    require(raw.length in 1..4096 && !Provider.unsafe.containsMatchIn(raw)) { "POST 模板不安全或过长" }
    fun checkKey(key:String) { require(key.lowercase() in searchParameterNames) { "POST 请求字段不支持" } }
    val body=when(type) {
        "application/json" -> {
            val json=JsonParser.parseString(raw)
            require(json.isJsonObject && json.asJsonObject.size() in 1..16) { "POST JSON 必须是短平面对象" }
            val result=JsonObject()
            for((key,value) in json.asJsonObject.entrySet()) {
                checkKey(key)
                require(value.isJsonPrimitive) { "POST JSON 仅支持标量" }
                val v=value.asJsonPrimitive
                result.add(key,if(v.isString)JsonPrimitive(v.asString.let { if(it.isEmpty())it else searchTemplate(it,word,page,escapeWord={it}) })else v)
            }
            result.toString()
        }
        "", "application/x-www-form-urlencoded" -> {
            val entries=raw.split('&')
            require(entries.size in 1..16) { "POST 表单字段过多" }
            val seen=mutableSetOf<String>()
            entries.joinToString("&") { entry->
                require('=' in entry) { "POST 表单格式无效" }
                val key=entry.substringBefore('=');checkKey(key)
                require(seen.add(key.lowercase())) { "POST 表单字段重复" }
                val value=entry.substringAfter('=')
                key+"="+encode(URLDecoder.decode(value,"UTF-8").let { if(it.isEmpty())it else searchTemplate(it,word,page,escapeWord={it}) })
            }
        }
        else -> error("POST 请求类型不支持")
    }
    require(body.toByteArray(Charsets.UTF_8).size<=8192) { "POST 请求体过大" }
    val delegate=body.toRequestBody(type.ifBlank{"application/x-www-form-urlencoded"}.toMediaType())
    val oneShot=object:RequestBody(){
        override fun contentType()=delegate.contentType()
        override fun contentLength()=delegate.contentLength()
        override fun isOneShot()=true
        override fun writeTo(sink:okio.BufferedSink)=delegate.writeTo(sink)
    }
    return builder.post(oneShot).tag(ApprovedSearchPost::class.java,ApprovedSearchPost()).build()
}

internal data class SearchPageResult(val books:List<Book>, val hasNext:Boolean, val limitReached:Boolean=false)

internal fun searchTemplateHasNext(s:Provider,q:String,page:Int):Boolean {
    if(page !in 1 until 50 || s["ruleSearchQueryMode"]=="publicIndex")return false
    val current=searchRequest(s,q,page)
    val next=searchRequest(s,q,page+1)
    fun body(r:Request)=r.body?.let{okio.Buffer().also(it::writeTo).readByteString()}
    return current.url!=next.url || body(current)!=body(next)
}

internal fun explicitSearchNext(origin:String,current:Pair<Any,String>,rule:String,vars:Map<String,String>):Boolean {
    val (node,address)=current
    val values=Rules.values(node,rule,false,vars,address).map{it.toString()}.distinct()
    if(values.size!=1)return false
    val next=samePublicPipelineUrl(origin,absolute(address,values.single())) ?: return false
    return next!=samePublicPipelineUrl(origin,address)
}

/** Follow only explicit same-origin links; cycles, unsafe next URLs and excess pages stop
 * traversal rather than allowing a remote rule to generate unbounded requests. */
internal fun <T> boundedRulePages(first:Pair<Any,String>,nextRule:String,limit:Int,vars:Map<String,String>,
    fetchNext:(String,String)->Pair<Any,String>, parse:(Any,String)->List<T>):List<T> =
    boundedRulePages(first,nextRule,limit,vars,false,fetchNext,parse)

internal fun <T> boundedRulePages(first:Pair<Any,String>,nextRule:String,limit:Int,vars:Map<String,String>,strict:Boolean,
    fetchNext:(String,String)->Pair<Any,String>, parse:(Any,String)->List<T>):List<T> {
    require(limit in 1..24)
    if(nextRule.isBlank())return parse(first.first,first.second)
    var current=first
    val visited=mutableSetOf<String>()
    val result=mutableListOf<T>()
    val origin=first.second.toHttpUrlOrNull() ?: return emptyList()
    val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(55)
    fun stop(message:String):List<T> { if(strict)throw IOException(message);return result }
    fun sameOrigin(url:String):Boolean {
        val u=url.toHttpUrlOrNull() ?: return false
        return u.scheme==origin.scheme && u.host==origin.host && u.port==origin.port && !hasStaticCredential(url)
    }
    repeat(limit) {
        if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("分页已取消")
        if(System.nanoTime()>deadline)return stop("分页超时，结果尚未完整")
        val (node,address)=current
        val key=address.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString() ?: return stop("分页地址无效")
        if((it>0 && !sameOrigin(address)) || !visited.add(key))return stop("分页地址跨域或循环")
        if(strict)detectSourcePageRestriction(node)?.let{throw SourceAccessException(it)}
        val parsed=parse(node,address)
        if(strict && result.size+parsed.size>MAX_NODES)return stop("分页结果数量超出限制")
        result+=parsed.take(MAX_NODES-result.size)
        val links=Rules.values(node,nextRule,false,vars,address).map{it.toString()}.filter{it.isNotBlank()}.distinct()
        if(links.isEmpty())return result
        if(strict && links.size!=1)return stop("下一页规则返回多个不同地址")
        val next=absolute(address,links.first())
        val nextKey=next.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString()
        if(nextKey==null || !sameOrigin(next) || nextKey in visited)return stop("下一页地址无效、跨域或循环")
        if(it==limit-1 || result.size>=MAX_NODES)return stop("分页超过上限，结果尚未完整")
        current=fetchNext(next,address)
    }
    return result
}

/** The new multi-request flow never follows credentials, fragments, downgrade,
 * external origins or generated access tokens. Public DNS guards still apply. */
internal fun samePublicPipelineUrl(origin:String,raw:String):String? {
    val own=origin.toHttpUrlOrNull() ?: return null
    val candidate=absolute(origin,raw).toHttpUrlOrNull() ?: return null
    if(!own.isHttps||!candidate.isHttps||candidate.host!=own.host||candidate.port!=own.port||
        candidate.fragment!=null||hasStaticCredential(candidate.toString()))return null
    val restricted=setOf("signature","sig","auth","jwt","refresh_token","auth_token","accesskey","access_key")
    if(candidate.queryParameterNames.any{it.lowercase() in restricted})return null
    return candidate.toString()
}

internal fun cursorResponse(first:Pair<Any,String>,nextRule:String,page:Int,
    variables:Map<String,String> = emptyMap(),fetch:(String,String)->Pair<Any,String>):Pair<Any,String>? {
    require(page in 1..10 && nextRule.isNotBlank()){"游标分页超出限制"}
    val origin=first.second
    var current=first
    val seen=hashSetOf<String>()
    val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(45)
    repeat(page) { i->
        if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("游标分页已取消")
        if(System.nanoTime()>deadline)throw IOException("游标分页超时")
        val (node,address)=current
        val safe=samePublicPipelineUrl(origin,address) ?: return null
        if(!seen.add(safe))return null
        detectSourcePageRestriction(node)?.let{throw SourceAccessException(it)}
        if(i==page-1)return current
        val links=Rules.values(node,nextRule,false,variables,address).map{it.toString()}.distinct()
        if(links.size!=1)return null
        val next=samePublicPipelineUrl(origin,absolute(address,links.single())) ?: return null
        if(next in seen)return null
        current=fetch(next,address)
    }
    return null
}

/** Two-stage page resolution: each declared intermediate URL is a normal public
 * same-origin document, never a hidden endpoint or credential-bearing URL. Every
 * intermediate result is required; failure does not present a partial chapter as complete. */
internal fun resolveIntermediatePages(first:List<Pair<String,String>>,origin:String,
    select:(Any,String)->List<String>,fetch:(String,String)->Pair<Any,String>):List<String> {
    require(first.size in 1..96){"中间画页数量超出限制"}
    val result=mutableListOf<String>()
    val seen=hashSetOf<String>()
    val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(55)
    for((raw,ref) in first) {
        if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("画页解析已取消")
        if(System.nanoTime()>deadline)throw IOException("中间画页解析超时")
        val next=samePublicPipelineUrl(origin,absolute(ref,raw)) ?: throw IOException("中间画页必须为同源公开 HTTPS")
        if(!seen.add(next))continue
        val (node,final)=fetch(next,ref)
        require(samePublicPipelineUrl(origin,final)!=null){"中间画页返回其他站点"}
        detectSourcePageRestriction(node)?.let{throw SourceAccessException(it)}
        val urls=select(node,final)
        require(urls.isNotEmpty()){"中间画页未解析到图片"}
        require(result.size+urls.size<=MAX_NODES){"画页数量超出限制"}
        result+=urls
    }
    return result
}

/** Discovery sections reflect names and order supplied by a source, never inferred popularity. */
enum class DiscoveryKind { Recommendation, Category, Ranking, Updates, Other }

data class DiscoverySection(
    val id: String,
    val providerId: String,
    val providerName: String,
    val title: String,
    val kind: DiscoveryKind,
    val books: List<Book> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val updatedAt: Long = 0L,
    val searchFallback: Boolean = false,
    val page: Int = 1,
    val canLoadMore: Boolean = false,
    val cached: Boolean = false,
)

internal data class DiscoveryFeedRule(
    val id: String,
    val title: String,
    val kind: DiscoveryKind,
    val address: String,
    val addressRule: String,
    val list: String,
    val titleRule: String,
    val detail: String,
    val cover: String,
    val author: String,
    val nextRule: String = "",
    val pagingRule: String = "",
    val requestSteps: String = "",
)

private data class DiscoveryFamily(
    val keys: List<String>, val prefixes: List<String>, val kind: DiscoveryKind, val title: String,
)
private val discoveryFamilies = listOf(
    DiscoveryFamily(listOf("ruleRecommendUrl","ruleRecommendationUrl","recommendUrl"),
        listOf("ruleRecommend","ruleRecommendation","ruleFind","ruleDiscover","ruleExplore"), DiscoveryKind.Recommendation,"推荐"),
    DiscoveryFamily(listOf("ruleRankUrl","ruleRankingUrl","rankUrl"),
        listOf("ruleRank","ruleRanking","ruleFind","ruleDiscover","ruleExplore"), DiscoveryKind.Ranking,"排行"),
    DiscoveryFamily(listOf("ruleCategoryUrl","categoryUrl","ruleClassificationUrl"),
        listOf("ruleCategory","ruleClassification","ruleFind","ruleDiscover","ruleExplore"), DiscoveryKind.Category,"分类"),
    DiscoveryFamily(listOf("ruleUpdateUrl","ruleLatestUrl","updateUrl"),
        listOf("ruleUpdate","ruleLatest","ruleFind","ruleDiscover","ruleExplore"), DiscoveryKind.Updates,"更新"),
    DiscoveryFamily(listOf("ruleFindUrl","ruleDiscoverUrl","ruleDiscoveryUrl","ruleExploreUrl","exploreUrl","findUrl","discoverUrl","discoveryUrl"),
        listOf("ruleFind","ruleDiscover","ruleDiscovery","ruleExplore"), DiscoveryKind.Other,"发现"),
)
private val discoveryUrlKeys = discoveryFamilies.flatMap { it.keys }.toSet()
// Android uses ICU regex: both literal closing braces must be escaped, even
// though the desktop Java Pattern tolerates bare ones. Compile once outside
// the per-feed runCatching so a malformed pattern cannot silently discard every feed.
private val discoverySearchPlaceholder = Regex("""(?i)searchKey|\{\{\s*key\s*\}\}""")
private data class NamedDiscovery(val title: String, val rule: String, val kind: DiscoveryKind? = null)

private fun discoveryLabel(raw: String): String = raw.trim().takeIf { label ->
    label.length in 1..64 && label.none { it.code < 32 } && !label.contains("://") && !label.startsWith('/') &&
        !label.contains("{{") && !Provider.unsafe.containsMatchIn(label)
}.orEmpty()

private fun explicitDiscoveryKind(raw: String): DiscoveryKind? = when(raw.trim().lowercase()) {
    "recommend", "recommendation", "recommended", "featured", "推荐", "精选" -> DiscoveryKind.Recommendation
    "rank", "ranking", "排行榜", "排行", "榜单" -> DiscoveryKind.Ranking
    "category", "categories", "genre", "分类", "题材" -> DiscoveryKind.Category
    "update", "updates", "latest", "更新", "最新" -> DiscoveryKind.Updates
    "other", "discover", "explore", "发现" -> DiscoveryKind.Other
    else -> null
}

private fun discoveryKind(label: String, family: DiscoveryFamily, explicit: DiscoveryKind?): DiscoveryKind {
    explicit?.let { return it }
    if (family.kind != DiscoveryKind.Other) return family.kind
    val title=label.lowercase()
    return when {
        title.endsWith("榜") || title=="rank" || title.matches(Regex("top\\d+")) ||
            listOf("排行","榜单","热榜","排名","ranking","rank ","top ").any { it in title } -> DiscoveryKind.Ranking
        listOf("推荐","精选","recommend","featured").any { it in title } -> DiscoveryKind.Recommendation
        listOf("更新","最新","latest","update").any { it in title } -> DiscoveryKind.Updates
        title in listOf("发现","explore","discover","首页","全部","all") || title.isBlank() -> DiscoveryKind.Other
        // A named source browse entry can be shown as a category, not a fabricated rank.
        else -> DiscoveryKind.Category
    }
}

private fun namedDiscoveryRules(raw: String): List<NamedDiscovery> {
    val text=raw.trim()
    if(text.isEmpty() || text.length>65536) return emptyList()
    if(text.startsWith('{') || text.startsWith('[')) {
        val json=runCatching { JsonParser.parseString(text) }.getOrNull() ?: return emptyList()
        val nodes=if(json.isJsonArray) json.asJsonArray.take(32) else listOf(json)
        return nodes.flatMap { node ->
            if(!node.isJsonObject) emptyList() else {
                val obj=node.asJsonObject
                fun string(key:String):String? = obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                val url=string("url") ?: string("address")
                val title=string("title") ?: string("name") ?: string("label") ?: ""
                val kind=(string("kind") ?: string("type"))?.let(::explicitDiscoveryKind)
                if(url!=null) listOf(NamedDiscovery(discoveryLabel(title),url,kind))
                else obj.entrySet().take(32).mapNotNull { (name,value)->
                    val label=discoveryLabel(name)
                    if(label.isNotBlank() && value.isJsonPrimitive && value.asJsonPrimitive.isString)
                        NamedDiscovery(label,value.asString) else null
                }
            }
        }.take(32)
    }
    // Common declarative discovery lists use newline or name::URL && name::URL.
    // Single ampersands and all ordinary query parameters remain intact.
    val rows=text.split(Regex("\\r?\\n|&&(?=\\s*[^/:?&=]{1,64}::)"),limit=32)
    return rows.mapNotNull { line ->
        val entry=line.trim(); if(entry.isBlank()) return@mapNotNull null
        val pos=entry.indexOf("::")
        val title=if(pos>0) discoveryLabel(entry.substring(0,pos)) else ""
        if(title.isNotBlank()) NamedDiscovery(title,entry.substring(pos+2).trim())
        else NamedDiscovery("",entry)
    }.take(32)
}

private fun hasNativeValueBranch(raw:String):Boolean =
    splitOuter(raw.removePrefix("-"),listOf("||","|","&&","&")).any { it.trim().startsWith(NATIVE_VALUE_PREFIX,true) }

private fun selectionForDiscovery(raw:String,list:Boolean=false):Boolean = runCatching {
    val spec=parseRule(raw)
    require(spec.expression.isNotBlank())
    require(!list || !hasNativeValueBranch(spec.expression))
    validateSelection(spec.expression)
}.isSuccess

/** No discovery is synthesized from a search template. Every endpoint is explicit and
 * separately validated; unsupported optional discovery rules cannot disable ordinary search. */
internal fun discoveryFeeds(s: Provider): List<DiscoveryFeedRule> {
    if(!s.active || isRetiredPlugin(s)) return emptyList()
    val result=mutableListOf<DiscoveryFeedRule>()
    for(family in discoveryFamilies) {
        val keys=family.keys.filter { s[it].isNotBlank() }
        for(key in keys) {
            val prefixes=(listOf(key.removeSuffix("Url"))+family.prefixes).distinct()
            fun field(suffixes:List<String>, fallback:String="",list:Boolean=false):String {
                val candidates=prefixes.flatMap { prefix->suffixes.map { s[prefix+it] } }.filter { it.isNotBlank() }
                // An explicitly configured invalid selector is not silently substituted for a required rule.
                if(candidates.isNotEmpty()) return candidates.first().takeIf{selectionForDiscovery(it,list)}.orEmpty()
                if(fallback.isNotBlank() && selectionForDiscovery(fallback,list)) return fallback
                return ""
            }
            val list=field(listOf("List","BookList"),s["ruleSearchList"],true)
            val titleRule=field(listOf("Name","BookName","BookTitle"),s["ruleSearchName"])
            val detail=field(listOf("NoteUrl","BookUrl","DetailUrl","InfoUrl","BookNoteUrl","BookDetailUrl"),s["ruleSearchNoteUrl"])
            if(list.isBlank() || titleRule.isBlank() || detail.isBlank()) continue
            val cover=field(listOf("CoverUrl","Cover","BookCoverUrl"),s["ruleSearchCoverUrl"])
            val author=field(listOf("Author","BookAuthor"),s["ruleSearchAuthor"])
            val nextRule=field(listOf("NextUrl"))
            fun rawField(suffix:String)=prefixes.firstNotNullOfOrNull{prefix->s[prefix+suffix].takeIf{it.isNotBlank()}}.orEmpty()
            val pagingRule=rawField("Paging")
            val requestSteps=rawField("RequestSteps")
            if(pagingRule.isNotBlank()||requestSteps.isNotBlank()){
                val valid=runCatching {
                    require(guardedFlowAddress(s.host,s.host)!=null)
                    if(pagingRule.isNotBlank()){require(rawField("NextUrl").isBlank());parsePublicPaging(pagingRule)}
                    if(requestSteps.isNotBlank())parsePublicReadSteps(requestSteps)
                }.isSuccess
                if(!valid)continue
            }
            for(entry in namedDiscoveryRules(s[key])) {
                if(result.size>=32) return result
                val address=runCatching {
                    val spec=parseRule(entry.rule)
                    require(!discoverySearchPlaceholder.containsMatchIn(spec.expression))
                    val resolved=searchTemplate(spec.expression,"",1)
                    require(!hasStaticCredential(resolved))
                    absolute(s.host,resolved).also { require(it.isNotBlank()) }
                }.getOrNull() ?: continue
                if((pagingRule.isNotBlank()||requestSteps.isNotBlank())&&guardedFlowAddress(s.host,address)==null)continue
                val title=entry.title.ifBlank { family.title }
                val kind=discoveryKind(title,family,entry.kind)
                val identity=stableRulesFingerprint(mapOf("provider" to s.id,"key" to key,"title" to title,"address" to address))
                if(result.none { it.address==address && it.title==title })
                    result+=DiscoveryFeedRule(identity,title,kind,address,entry.rule,list,titleRule,detail,cover,author,nextRule.takeIf{samePublicPipelineUrl(s.host,address)!=null}.orEmpty(),pagingRule,requestSteps)
            }
        }
    }
    return result
}

/** Pagination is only supported if the declared feed template generates distinct
 * safe URLs. Never infer a next page from a URL or execute a script. */
internal fun discoveryPageAddress(s:Provider,feed:DiscoveryFeedRule,page:Int):String? = runCatching {
    require(page in 1..10)
    if(page==1)return@runCatching feed.address
    val spec=parseRule(feed.addressRule)
    require(!discoverySearchPlaceholder.containsMatchIn(spec.expression))
    val resolved=searchTemplate(spec.expression,"",page)
    require(!hasStaticCredential(resolved))
    val next=absolute(s.host,resolved).toHttpUrlOrNull()?:error("栏目分页地址无效")
    val first=feed.address.toHttpUrlOrNull()?:error("栏目地址无效")
    require(next.scheme==first.scheme && next.host==first.host && next.port==first.port)
    require(next.newBuilder().fragment(null).build()!=first.newBuilder().fragment(null).build())
    next.toString()
}.getOrNull()

internal fun discoveryCanRequestPage(s:Provider,feed:DiscoveryFeedRule,page:Int):Boolean =
    page in 1..10 && (discoveryPageAddress(s,feed,page)!=null || feed.nextRule.isNotBlank() || feed.pagingRule.isNotBlank())

/** Canonical and length-framed to prevent collisions when values contain separators. */
internal fun stableRulesFingerprint(rules: Map<String,String>):String {
    val digest=java.security.MessageDigest.getInstance("SHA-256")
    fun field(text:String) {
        val bytes=text.toByteArray(Charsets.UTF_8)
        // Same big-endian, length-framed digest without allocating a ByteBuffer per field.
        val size=bytes.size
        digest.update((size ushr 24).toByte());digest.update((size ushr 16).toByte())
        digest.update((size ushr 8).toByte());digest.update(size.toByte());digest.update(bytes)
    }
    for((key,value) in rules.toSortedMap()) { field(key);field(value) }
    val hex="0123456789abcdef"
    return buildString(64) { for(byte in digest.digest()) { val v=byte.toInt() and 255;append(hex[v ushr 4]);append(hex[v and 15]) } }
}

private data class Replacement(val selector: String, val from: String? = null, val to: String = "", val regex: Boolean = false)

private fun replacement(rule: String): Replacement {
    val css = rule.startsWith("@css:", true)
    val at = rule.lastIndexOf('@')
    val offset = maxOf(1, at + 1)
    // CSS id, quoted XPath predicates and quoted JSONPath property names
    // may contain #. Only a delimiter outside bracket/quote syntax is a replacement.
    var depth=0;var quote:Char?=null;var escaped=false;var hash=-1
    for(i in rule.indices){
        val c=rule[i]
        if(escaped){escaped=false;continue}
        if(c=='\\'){escaped=true;continue}
        if(quote!=null){if(c==quote)quote=null;continue}
        when(c){
            '\'', '"'->quote=c
            '(','[','{'->depth++
            ')',']','}'->if(depth>0)depth--
            '#'->if(depth==0&&i>=offset){hash=i;break}
        }
    }
    if (hash < 0 || (css && at == 0) || rule.startsWith("http", true)) return Replacement(rule)
    val head = rule.substring(0, hash)
    if (head.isBlank()) return Replacement(rule)
    val double = rule.startsWith("##", hash)
    val tail = rule.substring(hash + if (double) 2 else 1)
    val sep = if (double) "##" else "#"
    val pair = tail.split(sep, limit = 2)
    val from = pair[0]
    if (from.isBlank()) return Replacement(rule)
    val regex = double || (pair.size > 1 && from.any { it in "\\^$[]()*+?{}|" })
    if (!double && pair.size == 1 && head.none { it == '@' } && !head.startsWith("$"))
        return Replacement(rule)
    require(from.length <= 160 && pair.getOrElse(1){""}.length <= 1024) { "替换表达式过长" }
    if (regex) safeRegex(from)
    return Replacement(head, from, pair.getOrElse(1) { "" }, regex)
}

/** Keep regex replacements deliberately bounded: no lookaround, backreferences, or repeated groups. */
internal fun safeRegex(pattern: String): com.google.re2j.Pattern {
    require(pattern.length in 1..160 && !pattern.contains("(?") &&
        !Regex("""\\[1-9]""").containsMatchIn(pattern) &&
        !Regex("""\)\s*[*+?\{]""").containsMatchIn(pattern) &&
        !Regex("""\{\d{4,}""").containsMatchIn(pattern) &&
        pattern.count { it in "*+?" } <= 6
    ) { "复杂正则替换暂不支持" }
    return try { com.google.re2j.Pattern.compile(pattern) }
    catch (_: Exception) { error("正则替换语法不支持") }
}

/** Bounded declarative JSONPath filter subset. No expression language or script execution. */
private fun interface JsonPredicate { fun matches(node:JsonElement):Boolean }
private data class FilterPathPart(val key:String?=null,val index:Int?=null)
private data class SafeJsonFilter(
    val keys:List<FilterPathPart>,val op:String,val expected:JsonElement?=null,val regex:com.google.re2j.Pattern?=null,
) : JsonPredicate {
    override fun matches(node:JsonElement):Boolean {
        var actual=node
        for(part in keys){
            if(part.index!=null){
                if(!actual.isJsonArray)return false
                val array=actual.asJsonArray
                val position=if(part.index<0)array.size()+part.index else part.index
                if(position !in 0 until array.size())return false
                actual=array[position]
            }else {
                if(!actual.isJsonObject)return false
                actual=actual.asJsonObject.get(part.key) ?: return false
            }
        }
        return when(op) {
            "exists" -> !actual.isJsonNull
            "==" -> actual==expected
            "!=" -> actual!=expected
            ">",">=","<","<=" -> {
                val left=actual.takeIf{it.isJsonPrimitive && it.asJsonPrimitive.isNumber}?.asString?.toBigDecimalOrNull()
                val right=expected?.takeIf{it.isJsonPrimitive && it.asJsonPrimitive.isNumber}?.asString?.toBigDecimalOrNull()
                if(left==null || right==null)false else when(op){">"->left>right;">="->left>=right;"<"->left<right;else->left<=right}
            }
            "=~" -> actual.isJsonPrimitive && actual.asString.length<=8192 && regex?.matcher(actual.asString)?.matches()==true
            else -> false
        }
    }
}

private fun jsonBracketEnd(raw:String,start:Int):Int {
    var depth=0;var quote:Char?=null;var i=start
    while(i<raw.length) {
        val ch=raw[i]
        if(ch=='\\'){i+=2;continue}
        if(quote!=null) { if(ch==quote)quote=null }
        else when(ch) {
            '\'', '"' -> quote=ch
            '[' -> depth++
            ']' -> { depth--;if(depth==0)return i }
        }
        i++
    }
    error("JSONPath 括号不匹配")
}

private fun parseAtomicJsonFilter(expression:String):SafeJsonFilter {
    // Fixed paths support ordinary named fields, quoted properties containing
    // dots/spaces, and explicit array indexes. They are never computed.
    val text=expression.trim()
    require(text.startsWith('@')){"JSONPath 仅支持固定字段过滤"}
    val keys=mutableListOf<FilterPathPart>()
    val fieldName=Regex("""[\p{L}\p{N}_-]{1,64}""")
    var pos=1
    while(pos<text.length){
        when(text[pos]){
            '.' -> {
                val match=fieldName.find(text,pos+1)?.takeIf{it.range.first==pos+1}
                    ?:error("JSONPath 固定字段无效")
                keys+=FilterPathPart(key=match.value)
                pos=match.range.last+1
            }
            '[' -> {
                val end=jsonBracketEnd(text,pos)
                val part=text.substring(pos+1,end).trim()
                if(part.matches(Regex("-?\\d{1,6}")))keys+=FilterPathPart(index=part.toInt())
                else {
                    require(part.length in 2..130&&part.first() in listOf('\'', '"')&&part.last()==part.first()){"JSONPath 固定索引无效"}
                    val key=unquote(part)
                    require(key.length in 1..128&&!key.any(Char::isISOControl)){"JSONPath 固定字段无效"}
                    keys+=FilterPathPart(key=key)
                }
                pos=end+1
            }
            else -> break
        }
        require(keys.size<=8){"JSONPath 固定字段路径过深"}
    }
    require(keys.isNotEmpty()){"JSONPath 固定字段缺失"}
    val tail=text.substring(pos).trim()
    if(tail.isEmpty())return SafeJsonFilter(keys,"exists")
    if(tail.startsWith("=~")) {
        val pattern=tail.drop(2).trim()
        require(pattern.length in 3..162 && pattern.startsWith('/') && pattern.endsWith('/')) { "仅支持受限的 JSONPath 正则匹配" }
        return SafeJsonFilter(keys,"=~",regex=safeRegex(pattern.substring(1,pattern.lastIndex)))
    }
    val op=listOf("==","!=",">=","<=",">","<").firstOrNull{tail.startsWith(it)} ?: error("JSONPath 过滤运算符不支持")
    val literal=tail.drop(op.length).trim()
    require(literal.length in 1..160) { "JSONPath 固定值无效" }
    val expected=when {
        literal.startsWith('"')&&literal.endsWith('"')->JsonParser.parseString(literal).also {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "仅支持固定字符串" }
        }
        literal.startsWith('\'')&&literal.endsWith('\'')->JsonPrimitive(literal.substring(1,literal.lastIndex))
        literal in listOf("true","false","null") || literal.matches(Regex("""-?\d{1,30}(?:\.\d{1,16})?"""))->JsonParser.parseString(literal)
        else->error("JSONPath 仅支持固定字符串、数字、布尔或空值")
    }
    require(op in listOf("==","!=") || expected.isJsonPrimitive && expected.asJsonPrimitive.isNumber) { "范围比较仅支持固定数字" }
    return SafeJsonFilter(keys,op,expected)
}

/** Parse only boolean composition of fixed scalar predicates, never an expression evaluator.
 * Quotes and RE2 /literal/ bodies are scanned as opaque syntax; and binds tighter than or.
 * The clause/depth budget avoids evaluating arbitrary recursive expressions. */
private fun parseJsonFilter(raw:String):JsonPredicate {
    require(raw.length in 4..512 && raw.startsWith("?(") && raw.endsWith(')')){"JSONPath 过滤表达式无效"}
    fun split(rawExpression:String,separator:String):List<String> {
        val parts=mutableListOf<String>()
        var quote:Char?=null;var depth=0;var start=0;var i=0
        while(i<rawExpression.length) {
            val c=rawExpression[i]
            if(c=='\\'&&quote!=null){i+=2;continue}
            if(quote!=null){if(c==quote)quote=null}
            else when(c) {
                '\'', '"','/'->quote=c
                '('->depth++
                ')'->{require(--depth>=0){"JSONPath 条件括号无效"}}
                else -> if(depth==0&&rawExpression.startsWith(separator,i)){
                    parts+=rawExpression.substring(start,i).trim()
                    i+=separator.length;start=i;continue
                }
            }
            i++
        }
        require(quote==null&&depth==0){"JSONPath 条件括号或引号无效"}
        parts+=rawExpression.substring(start).trim()
        require(parts.none{it.isEmpty()}){"JSONPath 条件缺少字段"}
        return parts
    }
    var clauses=0
    fun parse(expression:String,depth:Int):JsonPredicate {
        require(depth<=5){"JSONPath 条件嵌套超出限制"}
        val e=expression.trim()
        val or=split(e,"||")
        if(or.size>1){val nodes=or.map{parse(it,depth+1)};return JsonPredicate{n->nodes.any{it.matches(n)}}}
        val and=split(e,"&&")
        if(and.size>1){val nodes=and.map{parse(it,depth+1)};return JsonPredicate{n->nodes.all{it.matches(n)}}}
        if(e.startsWith('(')&&e.endsWith(')'))return parse(e.substring(1,e.lastIndex),depth+1)
        require(++clauses<=8){"JSONPath 条件数量超出限制"}
        return parseAtomicJsonFilter(e)
    }
    return parse(raw.substring(2,raw.lastIndex),0)
}

private val literalAttributeMatch=Regex("""\[\s*[A-Za-z0-9_:-]{1,64}\s*~=\s*(?:[A-Za-z0-9_-]{1,64}|'[A-Za-z0-9_-]{1,64}'|"[A-Za-z0-9_-]{1,64}")\s*\]""")

private val selectionFilterMarker=Regex("""\[\?\(""")
private val forbiddenSelectorRegex=Regex("""(?i):matches(?:Own|WholeText|WholeOwnText)?\s*\(|\[.*?~=""")

private val cssTerminalAttribute=Regex("""::attr\(([A-Za-z_][A-Za-z0-9_:-]{0,63})\)$""")
private fun normalizeCssTerminal(path:String):String {
    val suffix=cssTerminalAttribute.find(path)
    if(suffix!=null)return path.removeSuffix(suffix.value)+"@"+suffix.groupValues[1]
    if(path.endsWith("::text"))return path.removeSuffix("::text")+"@text"
    return path
}

/** Validate explicit CSS components at import, using the same selector syntax
 * as the runtime. Do not treat a legacy unprefixed attribute as a CSS selector. */
private fun validateExplicitCss(raw:String) {
    val path=normalizeCssTerminal(raw.substringAfter(':').trim())
    val parts=splitOuter(path,listOf("@")).map(String::trim).filter(String::isNotEmpty)
    require(parts.isNotEmpty()){"CSS 选择器为空"}
    for((i,part) in parts.withIndex()){
        // A value rule can end in any valid ordinary attribute name. Every
        // preceding selector is parsed; a plain trailing name is also a valid tag.
        if(i==parts.lastIndex&&parts.size>1&&part.matches(Regex("[A-Za-z_][A-Za-z0-9_:-]{0,63}")))continue
        val q=part.replace(Regex("""([.!])(-?\d{1,6})$"""),"")
        val css=when {
            q.startsWith("class.") -> "."+q.drop(6).trim().replace(Regex("\\s+"),".")
            q.startsWith("id.") -> "#"+q.drop(3)
            q.startsWith("text.") -> ":containsOwn("+q.drop(5)+")"
            else -> q.removePrefix("tag.")
        }
        org.jsoup.select.QueryParser.parse(css)
    }
}

internal fun validateSelection(raw:String) {
    val memo=importSyntaxMemo.get()
    if(memo!=null && raw in memo.selectors)return
    validateSelectionUncached(raw)
    if(raw.length<=4096&&memo!=null&&memo.selectors.size<512)memo.selectors.add(raw)
}

private fun validateSelectionUncached(raw: String) {
    if (raw.isBlank() || raw.trim() in listOf("\"\"", "''")) return
    // Structured declarations may appear in explicit top-level alternatives.
    // Split only at the same outer expression boundaries as ordinary Rules.values.
    val structuredParts=if(raw.contains("@data:",true)||raw.contains("@nodes:",true)||
        raw.contains(NATIVE_VALUE_PREFIX,true)||raw.contains(PIPELINE_PREFIX,true))
        splitOuter(raw.removePrefix("-"),listOf("||","|","&&","&")) else emptyList()
    if(structuredParts.any { structuredRulePrefix(it.trim()) || it.trim().startsWith(NATIVE_VALUE_PREFIX,true) || it.trim().startsWith(PIPELINE_PREFIX,true) }) {
        require(raw.length<=4096 && structuredParts.size<=32) { "声明式分支过长" }
        if(structuredParts.size>1) {
            structuredParts.forEach { validateSelection(it.trim()) }
        } else {
            val part=structuredParts.single().trim()
            if(part.startsWith(NATIVE_VALUE_PREFIX,true)) {
                val rule=parseNativeValueRule(part)
                if(rule.select!="@raw")validateSelection(rule.select)
            }else if(part.startsWith(PIPELINE_PREFIX,true)) parseNativePipeline(part)
            else parseStructuredSelection(part)
        }
        return
    }
    require(raw.length <= 4096 && !Provider.unsafe.containsMatchIn(raw)) { "不支持专用规则" }
    require(!raw.contains("{{") && !raw.contains("}}")) { "动态选择器需脚本" }
    require(!raw.startsWith("http", true) || !explicitMethod.containsMatchIn(raw)) { "仅支持 GET" }
    require(!raw.startsWith("http",true) || !hasStaticCredential(raw)) { "链接模板含静态凭据" }
    val getRemoved = getVariable.replace(raw, "")
    require(!getRemoved.contains("@get:", true)) { "未知变量格式" }
    require(!getRemoved.contains("@put:", true)) { "变量声明必须在规则末尾" }
    for(filter in selectionFilterMarker.findAll(raw)) {
        val finish=jsonBracketEnd(raw,filter.range.first)
        parseJsonFilter(raw.substring(filter.range.first+1,finish).trim())
    }
    // Java/jsoup matching accepts only literal alphanumeric attribute regex here.
    // All other selector regex remains disabled; use bounded RE2/J instead.
    val noLiteralAttrs=literalAttributeMatch.replace(raw,"")
    require(!forbiddenSelectorRegex.containsMatchIn(noLiteralAttrs)) {
        "选择器内嵌正则暂不支持，请使用独立替换规则"
    }
    // Validate the simple replacement syntax early; malformed regex never reaches composition.
    for (branch in splitOuter(raw.removePrefix("-"), listOf("||","|")))
        for (piece in splitOuter(branch, listOf("&&","&"))) {
            if (!piece.startsWith("http", true)) {
                val selector=replacement(piece.trim()).selector
                val path=selector.removePrefix("@json:")
                if(path.startsWith('$')&&!path.contains("{\$")&&!path.contains("@get:",true))
                    Rules.validateDataPath(path)
                if(selector.startsWith("@css:",true)&&!selector.contains("@get:",true)&&!selector.contains("{\$"))
                    validateExplicitCss(selector)
            }
        }
}

private fun headerValues(spec: RuleSpec, host: String, page: String): Map<String,String> =
    spec.headers.mapValues { (k,v) ->
        if (k == "Referer" && v.equals("host", true)) host
        else if (k == "Referer" && v.equals("thisPage", true)) page
        else v
    }.mapNotNull { (k,v) -> runCatching { safeHeader(k,v) }.getOrNull() }.toMap()

private fun withVariables(text: String, vars: Map<String,String>): String =
    getVariable.replace(text) { m ->
        val value = vars[m.groupValues[1]].orEmpty()
        require(value.isNotEmpty()) { "变量不存在" }
        encode(value)
    }

/** Access-state evidence for the specific JSON branch consumed as actual
 * picture data. Identity links preserve selected ancestors across explicit
 * pipeline stages, without scanning unrelated siblings or storing them.
 * Only active while extracting chapter pages; catalog/search may legitimately
 * enumerate locked titles. Never persist these links or source response values. */
private class SelectedPageAccess {
    val parents=java.util.IdentityHashMap<JsonElement,JsonElement>()
    var metadataDepth=0
}
private val selectedPageAccess=ThreadLocal<SelectedPageAccess>()
internal fun <T> withSelectedPageAccess(block:()->T):T {
    if(selectedPageAccess.get()!=null)return block()
    selectedPageAccess.set(SelectedPageAccess())
    return try{block()}finally{selectedPageAccess.remove()}
}
internal fun linkSelectedPageData(parent:Any,child:Any) {
    val scope=selectedPageAccess.get()?:return
    if(parent !is JsonElement||child !is JsonElement||parent===child||child.isJsonNull)return
    if(scope.parents.containsKey(child))return
    require(scope.parents.size<200_000){"画页数据来源关系超出安全边界"}
    scope.parents[child]=parent
}
/** A filter/sort/dedup selector is metadata, not a picture extraction;
 * defer the access check until the selected picture branch is consumed. */
internal fun <T> selectedPageMetadata(block:()->T):T {
    val scope=selectedPageAccess.get()?:return block()
    scope.metadataDepth++
    return try{block()}finally{scope.metadataDepth--}
}
internal fun checkSelectedPageAccess(node:Any) {
    val scope=selectedPageAccess.get()?:return
    if(scope.metadataDepth>0||node !is JsonElement)return
    var current:JsonElement?=node
    var steps=0
    while(current!=null){
        require(++steps<=128){"画页数据来源关系不明确"}
        detectSourcePageRestriction(current)?.let{throw SourceAccessException(it)}
        current=scope.parents[current]
    }
}

object Rules {
    private val plainResponses=java.util.Collections.synchronizedMap(java.util.WeakHashMap<Document,String>())
    fun root(text: String): Any {
        val first=text.trimStart().removePrefix("\uFEFF").trimStart()
        if(first.startsWith("{") || first.startsWith("["))return boundedResponseJson(first)
            ?: error("JSON 响应不完整、格式无效或超出安全边界")
        val doc=Jsoup.parse(text)
        // Only bounded non-HTML raw response text is retained for strict JSONP or
        // literal assignment decoding; it is never evaluated as code.
        if(!first.startsWith("<") && text.length<=2_000_000)plainResponses[doc]=text
        return doc
    }
    internal fun pipelineRawText(node:Any):String? {
        checkSelectedPageAccess(node)
        return when(node) {
            is Document -> plainResponses[node] ?: node.outerHtml()
            is Element -> node.outerHtml()
            is JsonPrimitive -> node.asString
            is JsonElement -> node.toString()
            is String -> node
            else -> null
        }
    }

    private data class JsonSlice(val start:Int?,val end:Int?,val stride:Int)
    private data class JsonPathKey(val key:String,val literal:Boolean=false)
    private data class JsonPathStep(val recursive:Boolean,val key:String="",val filter:JsonPredicate?=null,val slice:JsonSlice?=null,val union:List<JsonPathKey>?=null,val literal:Boolean=false)
    private fun jsonTokens(raw: String): List<JsonPathStep> {
        val path = raw.removePrefix("$")
        require(path.isEmpty()||path.startsWith(".")||path.startsWith("[")){"JSONPath 根后需要字段或索引"}
        val out = mutableListOf<JsonPathStep>()
        var i = 0
        var recursive = false
        while (i < path.length) {
            when {
                path.startsWith("..", i) -> {
                    require(!recursive&&i+2<path.length&&path[i+2]!='.'){"JSONPath 递归缺少字段"}
                    recursive = true; i += 2
                }
                path[i] == '.' -> {
                    require(i+1<path.length&&path[i+1]!='.'&&path[i+1]!='['){"JSONPath 缺少字段"}
                    i++
                }
                path[i] == '[' -> {
                    val end=jsonBracketEnd(path,i)
                    val key=path.substring(i+1,end).trim()
                    if(key.startsWith("?(")) {
                        require(!recursive) { "不支持递归过滤" }
                        out+=JsonPathStep(false,filter=parseJsonFilter(key))
                    } else if(key.matches(Regex("""(?:-?\d{1,6})?:(?:-?\d{1,6})?(?::-?\d{1,4})?"""))) {
                        require(!recursive) { "不支持递归切片" }
                        val parts=key.split(':')
                        val stride=parts.getOrNull(2)?.toInt()?:1
                        require(stride in -1000..1000&&stride!=0){"JSONPath 切片步长无效"}
                        out+=JsonPathStep(false,slice=JsonSlice(parts[0].toIntOrNull(),parts[1].toIntOrNull(),stride))
                    } else if(splitOuter(key,listOf(",")).size>1) {
                        require(!recursive) { "不支持递归联合索引" }
                        val keys=splitOuter(key,listOf(",")).map(String::trim)
                        require(keys.size<=32 && keys.all{it.matches(Regex("-?\\d{1,6}")) || it.length in 2..130 && it.first() in listOf('\'', '"') && it.last()==it.first()}) {"JSONPath 联合索引无效"}
                        out+=JsonPathStep(false,union=keys.map{JsonPathKey(unquote(it),it.first() in listOf('\'', '"'))})
                    } else {
                        require(key == "*" || key.matches(Regex("-?\\d{1,6}")) ||
                            (key.length >= 2 && key.first() in listOf('\'', '"') && key.last() == key.first())) { "不支持的 JSONPath 索引" }
                        out+=JsonPathStep(recursive,unquote(key),literal=key.first() in listOf('\'', '"'))
                    }
                    recursive = false
                    i = end + 1
                    require(i==path.length||path[i]=='.'||path[i]=='['){"JSONPath 索引后需要分隔符"}
                }
                else -> {
                    val start = i
                    while (i < path.length && path[i] != '.' && path[i] != '[') i++
                    val key = path.substring(start,i)
                    require(key.isNotBlank() && key.length <= 128 && key.none { it in "()]{}" }) { "不支持的 JSONPath 键" }
                    out += JsonPathStep(recursive,key)
                    recursive = false
                }
            }
            require(out.size <= 48) { "JSONPath 过深" }
        }
        require(!recursive) { "JSONPath 递归缺少字段" }
        return out
    }

    private fun children(j:JsonElement,strict:Boolean=false):List<JsonElement> {
        val count=when{
            j.isJsonArray->j.asJsonArray.size()
            j.isJsonObject->j.asJsonObject.size()
            else->0
        }
        if(strict)require(count<=MAX_NODES){"JSONPath 子项超过安全上限"}
        return when {
            j.isJsonArray -> j.asJsonArray.take(MAX_NODES)
            j.isJsonObject -> j.asJsonObject.entrySet().take(MAX_NODES).map { it.value }
            else -> emptyList()
        }
    }

    private fun select(j:JsonElement,key:String,literal:Boolean=false,strict:Boolean=false):List<JsonElement> = when {
        key=="*"&&!literal -> children(j,strict)
        j.isJsonObject -> listOfNotNull(j.asJsonObject.get(key))
        j.isJsonArray -> listOfNotNull(key.toIntOrNull()?.let {
            val i = if (it < 0) j.asJsonArray.size() + it else it
            if (i in 0 until j.asJsonArray.size()) j.asJsonArray[i] else null
        })
        else -> emptyList()
    }

    internal fun validateDataPath(path:String) { require(path.startsWith('$')); jsonTokens(path) }
    internal fun dataPath(root:JsonElement,path:String,strict:Boolean=false,checkMissingAccess:Boolean=false):List<JsonElement> =
        json(root,path,strict,checkMissingAccess)

    private fun json(root:JsonElement,path:String,strict:Boolean=false,checkMissingAccess:Boolean=false):List<JsonElement> {
        var nodes=listOf(root)
        for(step in jsonTokens(path)) {
            val next=ArrayList<JsonElement>()
            fun append(result:List<JsonElement>) {
                if(strict)require(result.size<=MAX_NODES-next.size){"JSONPath 选择器结果超出安全上限"}
                next+=result.take(MAX_NODES-next.size)
            }
            if(!step.recursive) {
                var missing=0
                for(node in nodes){
                    if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("JSONPath 已取消")
                    val result=step.filter?.let { filter ->
                        if(node.isJsonArray)children(node,strict).filter(filter::matches)
                        else listOf(node).filter(filter::matches)
                    } ?: step.slice?.let {(start,end,stride)->
                        if(!node.isJsonArray)emptyList() else {
                            val array=node.asJsonArray;val n=array.size()
                            val ascending=stride>0
                            fun index(i:Int?,default:Int)=if(i==null)default else
                                (if(i<0)n+i else i).coerceIn(if(ascending)0 else -1,if(ascending)n else n-1)
                            val first=index(start,if(ascending)0 else n-1)
                            val last=index(end,if(ascending)n else -1)
                            val selected=generateSequence(first){it+stride}.takeWhile{if(ascending)it<last else it>last}
                                .take(MAX_NODES+if(strict)1 else 0).map{array[it]}.toList()
                            if(strict)require(selected.size<=MAX_NODES){"JSONPath 切片结果超出安全上限"}
                            selected
                        }
                    } ?: step.union?.let{keys->
                        val selected=keys.map{select(node,it.key,it.literal,strict)}
                        if(strict)require(selected.all{it.isNotEmpty()}){"JSONPath 联合索引存在缺失项"}
                        selected.flatten()
                    } ?: select(node,step.key,step.literal,strict)
                    // Filters and slices explicitly choose subsets. Ordinary field
                    // projection over multiple records must not silently skip a
                    // missing required field or null and claim a complete chapter.
                    if(step.filter==null&&step.slice==null&&result.isEmpty())missing++
                    // A data owner can explicitly deny access while returning
                    // no page field. A selected necessary projection must not
                    // fall through to unrelated images on that denial.
                    if(checkMissingAccess&&step.filter==null&&step.slice==null&&
                        (result.isEmpty()||result.any{it.isJsonNull}))checkSelectedPageAccess(node)
                    result.forEach{linkSelectedPageData(node,it)}
                    append(result)
                    if(!strict&&next.size>=MAX_NODES)break
                }
                if(strict&&next.isNotEmpty())require(missing==0&&next.none{it.isJsonNull}){"JSONPath 必要字段存在缺失或空值"}
            }else {
                var visited=0
                fun walk(node:JsonElement,depth:Int){
                    if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("JSONPath 已取消")
                    if(depth>32||visited>=MAX_NODES||next.size>=MAX_NODES){
                        if(strict)error("JSONPath 递归达到安全上限，结果未确认完整")
                        return
                    }
                    visited++
                    val matches=select(node,step.key,step.literal,strict)
                    matches.forEach{linkSelectedPageData(node,it)}
                    append(matches)
                    for(child in children(node,strict)){
                        if(!strict&&(next.size>=MAX_NODES||visited>=MAX_NODES))break
                        linkSelectedPageData(node,child)
                        walk(child,depth+1)
                    }
                }
                for(node in nodes)walk(node,0)
            }
            nodes=next
        }
        val result=ArrayList<JsonElement>()
        for(n in nodes){
            val values=if(n.isJsonArray)children(n,strict) else listOf(n)
            if(checkMissingAccess&&values.isEmpty())checkSelectedPageAccess(n)
            values.forEach{linkSelectedPageData(n,it)}
            if(strict)require(values.size<=MAX_NODES-result.size&&values.none{it.isJsonNull}){"JSONPath 最终结果超限或含空值"}
            result.addAll(values.take(MAX_NODES-result.size))
            if(!strict&&result.size>=MAX_NODES)break
        }
        return result.filterNot { it.isJsonNull }
    }

    private fun attr(node: Element, raw: String): String = when (raw.lowercase()) {
        "text" -> node.text()
        "owntext", "textnodes" -> node.ownText()
        "html", "innerhtml" -> node.html()
        "outerhtml" -> node.outerHtml()
        else -> if (node.hasAttr(raw)) node.attr(raw) else node.selectFirst(raw)?.text().orEmpty()
    }

    private fun step(root: Any, raw: String, list: Boolean, pageUrl:String,strict:Boolean=false): List<Any> {
        val jsonHint=raw.startsWith("@json:", true)
        val xpathHint=raw.startsWith("@xpath:", true)
        val cssHint=raw.startsWith("@css:", true)
        var path=if (jsonHint || xpathHint || cssHint) raw.substringAfter(':').trim() else raw
        if(cssHint) {
            // Strict terminal extraction aliases only, not method calls.
            val normalized=normalizeCssTerminal(path)
            if(normalized!=path){if(list)return emptyList();path=normalized}
        }
        if (path.isBlank() || path in listOf("\"\"", "''")) return emptyList()
        if(path.equals("@pageUrl",true)) return if(list)emptyList() else
            listOfNotNull(absolute("",pageUrl).takeIf { it.isNotBlank() })
        if (path.contains("{\$")) { // braces escaped on ICU (Android)
            return listOf(interpolation.matchEntire(path)?.let { value(root,it.groupValues[1]) }
                ?: interpolation.replace(path) { encode(value(root,it.groupValues[1])) })
        }
        if (path.startsWith("http://",true) || path.startsWith("https://",true)) return listOf(path)
        if (path.startsWith("$") || jsonHint || (root is JsonElement && !cssHint && !xpathHint)) {
            if(root !is JsonElement) return emptyList()
            return json(root, if(path.startsWith("$")) path else "$."+path,strict,checkMissingAccess=true).also{values->
                if(!list)values.forEach(::checkSelectedPageAccess)
            }
        }
        if (root !is Element) return emptyList()
        if (xpathHint || path.startsWith("/") || path.startsWith("./")) {
            if(xpathHint&&path.matches(Regex("@[A-Za-z_][A-Za-z0-9_:-]{0,63}")))
                return if(list)emptyList() else listOf(root.attr(path.drop(1)))
            if(xpathHint&&path=="text()")return if(list)emptyList() else listOf(root.text())
            if(path.startsWith("normalize-space(")&&path.endsWith(")") || path.startsWith("string(")&&path.endsWith(")")){
                if(list)return emptyList()
                val inner=path.substringAfter('(').dropLast(1).trim()
                require(inner.startsWith('/')||inner.startsWith("./")||inner.startsWith('@')){"XPath 标量需要明确节点路径"}
                // Use the same node extractor and take the first value, matching
                // XPath scalar conversion semantics; no arbitrary scalar execution.
                val extracted=if(inner.startsWith('@'))root.attr(inner.drop(1))
                    else step(root,"@xpath:"+inner,false,pageUrl,strict).firstOrNull()?.toString().orEmpty()
                return listOf(if(path.startsWith("normalize-space("))
                    extracted.replace(Regex("\\s+")," ").trim() else extracted)
            }
            val tail = Regex("""/(?:@([\w:-]+)|text\(\))$""").find(path)
            val selector = path.removeSuffix(tail?.value.orEmpty())
            val result = if(selector.isBlank() || selector==".") listOf(root)
            else root.selectXpath(if(root !is Document && selector.startsWith("//")) ".$selector" else selector).let {
                if(strict)require(it.size<=MAX_NODES){"XPath 结果超限"}
                it.take(MAX_NODES)
            }
            if (tail == null) return if(list) result else result.map{it.text()}
            return result.map{if(tail.groupValues[1].isEmpty())it.text() else it.attr(tail.groupValues[1])}
        }
        val parts=splitOuter(path,listOf("@")).map{it.trim()}.filter{it.isNotEmpty()}.toMutableList()
        if (parts.isEmpty()) return emptyList()
        val attribute = when{
            list -> ""
            parts.size>1 -> parts.removeAt(parts.lastIndex)
            cssHint || parts.first().any { it in ".#[] >+:" } || parts.first().startsWith("tag.") -> "text"
            else -> return listOf(attr(root,parts.first()))
        }
        var nodes=listOf(root)
        for(p in parts) {
            // Legacy chained selectors use .N to select a single index and !N to
            // exclude that index. Work on each parent's bounded match set.
            val index=Regex("""([.!])(-?\d{1,6})$""").find(p)
            val q=p.removeSuffix(index?.value.orEmpty())
            val css=when{
                q.startsWith("class.") -> "."+q.drop(6).trim().replace(Regex("\\s+"),".")
                q.startsWith("id.") -> "#"+q.drop(3)
                q.startsWith("text.") -> ":containsOwn("+q.drop(5)+")"
                else -> q.removePrefix("tag.")
            }
            val selected=ArrayList<Element>()
            var missing=0
            for (n in nodes) {
                val hits=n.select(css)
                val a=hits.filterNot{it===n}.ifEmpty{hits.toList()}
                val i=index?.groupValues?.get(2)?.toIntOrNull()
                val resolved=i?.let{if(it<0)a.size+it else it}
                val batch=when {
                    resolved==null->a
                    index?.groupValues?.get(1)=="!"->a.filterIndexed{n,_->n!=resolved}
                    else->listOfNotNull(a.getOrNull(resolved))
                }
                if(batch.isEmpty())missing++
                if(strict)require(batch.size<=MAX_NODES-selected.size){"CSS 结果超限"}
                selected+=batch.take(MAX_NODES-selected.size)
                if(!strict&&selected.size>=MAX_NODES)break
            }
            if(strict&&selected.isNotEmpty())require(missing==0){"CSS 必要子项存在缺失"}
            nodes=selected
        }
        return if(list)nodes else nodes.map{attr(it,attribute)}
    }

    fun values(node: Any, rule: String, list: Boolean = false, variables: Map<String,String> = emptyMap(), pageUrl:String="",strict:Boolean=false): List<Any> {
        val spec=try{parseRule(rule)}catch(e:Exception){if(strict)throw e else return emptyList()}
        val r=spec.expression
        val reversed=r.startsWith("-")
        val expr=r.removePrefix("-")
        // Full URL templates contain literal & in their query string.
        val direct=expr.startsWith("http://",true)||expr.startsWith("https://",true)||
            (expr.startsWith("/") && expr.contains("{\$"))
        val branches=if(direct)listOf(expr)else splitOuter(expr,listOf("||","|"))
        var failed:Exception?=null
        for(branch in branches) {
            val pieces=if(direct)listOf(branch)else splitOuter(branch,listOf("&&","&"))
            val result=ArrayList<Any>()
            var incomplete=false
            for(piece in pieces) {
                try {
                    validateSelection(piece.trim())
                    val nativePiece=piece.trim().startsWith(NATIVE_VALUE_PREFIX,true)
                    val pipelinePiece=piece.trim().startsWith(PIPELINE_PREFIX,true)
                    if(list && nativePiece)continue
                    val rep=if(list || nativePiece || pipelinePiece || structuredRulePrefix(piece.trim()))Replacement(piece.trim())else replacement(piece.trim())
                    val path=if(nativePiece||pipelinePiece)rep.selector else withVariables(rep.selector,variables)
                    val values=if(pipelinePiece) {
                        parseNativePipeline(path).apply(node,list,variables,pageUrl,strict)
                    }else if(nativePiece) {
                        val native=parseNativeValueRule(path)
                        val selected=if(native.select=="@raw"){
                            checkSelectedPageAccess(node)
                            listOf(if(node is Element)node.outerHtml() else node.toString())
                        }else values(node,native.select,false,variables,pageUrl,strict).map{it.toString()}
                        native.apply(selected)
                    }else if(structuredRulePrefix(path))
                        applyStructuredSelection(node,parseStructuredSelection(path),list,variables,pageUrl,strict)
                    else step(node,path,list,pageUrl,strict)
                    if(strict){
                        require(values.size+result.size<MAX_NODES){"选择器达到安全上限，无法确认结果完整"}
                        require(pieces.size==1||values.isNotEmpty()){"合并选择器的一部分没有结果"}
                    }
                    if(list)result.addAll(values.take(MAX_NODES-result.size))
                    else for(item in values) {
                        var v=(if(item is JsonPrimitive)item.asString else item.toString()).trim()
                        if(rep.from!=null) {
                            if(rep.regex){
                                if(v.length>8192)continue
                                v=safeRegex(rep.from).matcher(v).replaceAll(rep.to)
                            } else v=v.replace(rep.from,rep.to)
                        }
                        if(v.isNotBlank() && v.length<=65536)result+=v
                        else if(strict)error("选择器返回空值或超限字段")
                        if(result.size>=MAX_NODES)break
                    }
                }catch(e:java.util.concurrent.CancellationException){throw e}
                catch(e:SourceAccessException){throw e}
                catch(e:Exception){
                    // In a required page/catalog rule, a broken union must not
                    // look complete. Explicit fallback branches remain available.
                    if(strict){failed=e;incomplete=true;break}
                }
                if(result.size>=MAX_NODES)break
            }
            if(!incomplete&&result.isNotEmpty())return if(reversed)result.asReversed()else result
        }
        if(strict&&failed!=null)throw IOException("必要选择器执行失败，结果未确认完整",failed)
        return emptyList()
    }

    fun value(n: Any, r: String, variables: Map<String,String> = emptyMap(), pageUrl:String="") =
        values(n,r,false,variables,pageUrl).firstOrNull()?.toString().orEmpty()

    fun variables(node: Any, rules: List<String>, initial: Map<String,String> = emptyMap()): Map<String,String> {
        val vars=initial.toMutableMap()
        for (rule in rules) {
            val put=try{parseRule(rule).put}catch(_:Exception){continue}
            for((k,selector) in put) {
                if(vars.size>=16 && k !in vars)break
                val v=value(node,selector,vars)
                if(v.isNotEmpty()&&v.length<=512) vars[k]=v
            }
        }
        return vars
    }
}

/** Serialized picture references can be kept in the library and download queue. The old
 * /img?url=...&ref=... representation remains valid; optional permitted headers are JSON. */
private fun checkedImageHeaders(headers: Map<String, String>): Map<String, String> =
    headers.entries.take(16).mapNotNull { (name, value) ->
        runCatching { safeHeader(name, value) }.getOrNull()
    }.filter { (name, _) -> name != "Accept-Encoding" }.toMap()

internal fun imagePath(url: String, referer: String, headers: Map<String, String> = emptyMap()): String {
    val safe = absolute("", url)
    if (safe.isEmpty()) return ""
    val filtered = checkedImageHeaders(mapOf("Referer" to referer) + headers)
    val ref = filtered["Referer"].orEmpty()
    val rest = filtered - "Referer"
    return "/img?url=" + encode(safe) + "&ref=" + encode(ref) +
        (if(rest.isEmpty()) "" else "&headers=" + encode(JsonObject().apply {
            rest.forEach { (key, value) -> addProperty(key, value) }
        }.toString()))
}

private data class PictureReference(val url: String, val ref: String, val headers: Map<String, String>)

private fun pictureReference(path: String): PictureReference {
    require(path.startsWith("/img?") && path.length <= 262144) { "图片地址无效" }
    val fields = linkedMapOf<String, String>()
    for (field in path.substringAfter('?').split('&', limit=16)) {
        val name = field.substringBefore('=')
        if (name in setOf("url", "ref", "headers") && name !in fields)
            fields[name] = URLDecoder.decode(field.substringAfter('=', ""), "UTF-8")
    }
    val url = absolute("", fields["url"].orEmpty())
    require(url.isNotEmpty()) { "图片地址无效" }
    // An imported or restored record is not trusted. Re-validate all values, even
    // when written by the application's picture() function originally.
    val headers = linkedMapOf<String, String>()
    val raw = fields["headers"].orEmpty()
    if (raw.length in 1..16384) {
        val parsed = runCatching { JsonParser.parseString(raw) }.getOrNull()
        if (parsed?.isJsonObject == true) {
            for ((name, value) in parsed.asJsonObject.entrySet().take(16))
                if(value.isJsonPrimitive && value.asJsonPrimitive.isString) headers[name] = value.asString
        }
    }
    val checked = checkedImageHeaders(mapOf("Referer" to fields["ref"].orEmpty()) + headers)
    return PictureReference(url, checked["Referer"].orEmpty(), checked - "Referer")
}

/** Streams are allowed to return fewer bytes than requested, even before EOF. */
internal fun readImagePrefix(input: InputStream): ByteArray {
    val prefix = ByteArray(256)
    var length = 0
    while (length < prefix.size) {
        val count = input.read(prefix, length, prefix.size - length)
        if (count < 0) break
        if (count == 0) {
            val next = input.read()
            if(next < 0) break
            prefix[length++] = next.toByte()
        } else length += count
    }
    return prefix.copyOf(length)
}

/** Header sniffing, not a full-image decode. MIME declarations alone are not proof. */
internal fun supportedImageHeader(bytes: ByteArray): Boolean {
    fun ascii(at: Int, value: String): Boolean = at >= 0 && at + value.length <= bytes.size &&
        value.indices.all { bytes[at + it] == value[it].code.toByte() }
    fun signature(vararg values: Int): Boolean = bytes.size >= values.size &&
        values.indices.all { (bytes[it].toInt() and 255) == values[it] }
    if (signature(0xff, 0xd8, 0xff)) return true // JPEG SOI followed by marker
    if (signature(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) return true // PNG
    if (ascii(0, "GIF87a") || ascii(0, "GIF89a")) return true
    if (ascii(0, "RIFF") && ascii(8, "WEBP") &&
        (ascii(12, "VP8 ") || ascii(12, "VP8L") || ascii(12, "VP8X"))) return true
    if (bytes.size >= 18 && ascii(0, "BM")) {
        // BMP's DIB header size distinguishes it from an arbitrary BM-prefixed response.
        val dib = (0..3).sumOf { (bytes[14 + it].toLong() and 255) shl (8 * it) }
        if (dib in listOf(12L, 40L, 52L, 56L, 64L, 108L, 124L)) return true
    }
    // AVIF / HEIF are ISO base media files, but an arbitrary ftyp (MP4 etc.) is not an image.
    if (bytes.size >= 16 && ascii(4, "ftyp")) {
        val size = (0..3).fold(0L) { acc, i -> (acc shl 8) or (bytes[i].toLong() and 255) }
        val (major, compatible) = if(size == 1L && bytes.size >= 24) {
            val extended = (8..15).fold(0L) { acc, i -> (acc shl 8) or (bytes[i].toLong() and 255) }
            if(extended < 24 || extended % 4 != 0L) return false
            16 to minOf(extended, bytes.size.toLong()).toInt()
        } else {
            if(size < 16 || size % 4 != 0L) return false
            8 to minOf(size, bytes.size.toLong()).toInt()
        }
        val imageBrands = listOf("avif", "avis", "heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")
        if(imageBrands.any { ascii(major, it) }) return true
        for (i in major + 8..compatible - 4 step 4)
            if (imageBrands.any { ascii(i, it) }) return true
    }
    return false
}

/** Some anti-bot CDNs respond with HTTP 200 rather than an error status. Such an
 * access challenge is inconclusive, not evidence that the image rule is broken. */
internal fun checkImageProbe(header: ByteArray, contentType: String) {
    if (supportedImageHeader(header)) return
    val type = contentType.lowercase()
    val text = header.toString(Charsets.UTF_8).trimStart().lowercase()
    if (type.startsWith("text/") || type.contains("json") ||
        text.startsWith('<') || text.startsWith('{') || text.startsWith('[')) {
        if (listOf("captcha", "cloudflare", "cf-chl", "just a moment", "access denied", "forbidden",
                "rate limit", "too many requests", "访问受限", "访问验证", "请求过于频繁", "验证码", "限流")
                .any { it in text })
            throw IOException("图片站点返回访问验证或限流，稍后重试")
    }
    throw IllegalArgumentException("响应不是图片")
}

/** Redirects are handled manually so every target is public and never inherits
 * credentials or origin-specific validators from another site. The Referer is a
 * validated public source page needed by anti-hotlink CDNs; drop it on TLS downgrade. */
internal fun redirectRequest(request: Request, next: HttpUrl): Request {
    val safe = absolute("", next.toString())
    if (safe.isEmpty()) throw IOException("拒绝向非公网或含凭据的地址跳转")
    val builder = request.newBuilder().url(safe)
        .removeHeader("Cookie").removeHeader("Cookie2").removeHeader("Authorization")
        .removeHeader("Proxy-Authorization").removeHeader("Host")
    val previous = request.url
    if (previous.scheme != next.scheme || previous.host != next.host || previous.port != next.port) {
        for (name in listOf("If-None-Match", "If-Match", "If-Modified-Since", "If-Unmodified-Since", "If-Range", "Origin"))
            builder.removeHeader(name)
    }
    if (previous.isHttps && !next.isHttps) builder.removeHeader("Referer")
    return builder.build()
}

object Network {
    private val registration=ThreadLocal<((Call)->Unit)?>()
    fun <T> trackCalls(register: (Call)->Unit, operation: ()->T):T {
        val previous=registration.get()
        registration.set(register)
        return try { operation() } finally {
            if(previous==null)registration.remove()else registration.set(previous)
        }
    }

    private fun execute(request:Request):Response {
        val call=client.newCall(request)
        registration.get()?.invoke(call)
        return try {
            call.execute().also { response ->
                SourceNetworkTrace.http(response.code, response.body?.contentType()?.toString(), response.request.url!=request.url)
            }
        } catch(e:IOException) {
            SourceNetworkTrace.failure(e)
            throw e
        }
    }

    val client = OkHttpClient.Builder()
        // A proxy may resolve a hostname to a private target outside our DNS guard.
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if(!publicHost(hostname))throw UnknownHostException("仅支持公网地址")
                val found=Dns.SYSTEM.lookup(hostname)
                val approved=approvedDnsAddresses(found,activeNat64Prefix())
                if(approved.isEmpty())throw UnknownHostException(
                    "DNS 未返回可用公网地址（IPv4 ${found.count{it.address.size == 4}} 条，IPv6 ${found.count{it.address.size == 16}} 条）")
                return approved
            }
        })
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(8,java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(25,java.util.concurrent.TimeUnit.SECONDS)
        .addInterceptor { chain ->
            var req=chain.request()
            val stripped=req.newBuilder()
                .removeHeader("Cookie").removeHeader("Cookie2").removeHeader("Authorization").removeHeader("Proxy-Authorization")
                .removeHeader("Host")
            val referer=req.header("Referer")
            if(referer!=null && runCatching { safeHeader("Referer", referer) }.isFailure)
                stripped.removeHeader("Referer")
            req=stripped.build()
            if(req.header("User-Agent")==null || req.header("User-Agent")?.startsWith("okhttp/")==true)
                req=req.newBuilder().header("User-Agent",DEFAULT_UA).build()
            // An unchecked policy error in an asynchronous OkHttp interceptor may escape
            // Coil's callback and crash the process. Network denials are IOExceptions.
            if(req.method!="GET" && req.method!="HEAD" && !(req.method=="POST" && req.tag(ApprovedSearchPost::class.java)!=null)) throw IOException("仅支持 GET/HEAD 或经验证的只读搜索 POST")
            var redirectCount=0
            while(true) {
                if(absolute("",req.url.toString()).isEmpty()) throw IOException("地址无效")
                val response=chain.proceed(req)
                if(!response.isRedirect || req.method=="POST")return@addInterceptor response
                val location=response.header("Location")
                val next=location?.let{req.url.resolve(it)}
                if(next==null || redirectCount++>=5) return@addInterceptor response
                if(req.tag(SameOriginPaging::class.java)!=null && (next.scheme!=req.url.scheme || next.host!=req.url.host || next.port!=req.url.port || hasStaticCredential(next.toString())))return@addInterceptor response
                req.tag(PublicPipelineRequest::class.java)?.let { policy->
                    if(guardedFlowAddress(policy.origin,next.toString())==null || policy.literalDom && runCatching{checkLiteralDomAddress(policy.origin,next.toString())}.isFailure)return@addInterceptor response
                }
                response.close()
                req=redirectRequest(req,next)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
        .build()

    fun request(url:String,ref:String=""):Request = request(url,ref,emptyMap())

    private fun request(url:String,ref:String,headers:Map<String,String>):Request {
        val safe=absolute("",url)
        require(safe.isNotEmpty()) { "地址无效" }
        return Request.Builder().url(safe).apply{
            if(runCatching { safeHeader("Referer", ref) }.isSuccess) header("Referer",ref)
            for((name,value) in headers) {
                val (n,v)=safeHeader(name,value)
                // OkHttp handles gzip itself if no explicit Accept-Encoding is attached.
                if (n != "Accept-Encoding") header(n,v)
            }
        }.build()
    }

    fun bytes(url:String,ref:String="",limit:Int=12000000) =
        execute(request(url,ref)).use{
            require(it.isSuccessful) { "HTTP ${it.code}" }
            readLimit(it.body!!.byteStream(),limit)
        }

    /** The same validated request is used by Coil, health checks, and downloads. */
    fun imageRequest(path: String): Request {
        val image = pictureReference(path)
        return request(image.url, image.ref, image.headers)
    }

    fun imageBytes(path: String, limit: Int = 32_000_000): ByteArray =
        execute(imageRequest(path)).use {
            require(it.isSuccessful) { "HTTP ${it.code}" }
            readLimit(requireNotNull(it.body).byteStream(), limit)
        }

    /** Bounded GET of actual reader bytes for a decoder-based health check.
     * A challenge/limit is an inconclusive result, not a broken selector. */
    fun imageBytesForProbe(path:String, limit:Int=12_000_000):ByteArray =
        execute(imageRequest(path)).use {
            require(it.isSuccessful) { "HTTP ${it.code}" }
            val bytes=readLimit(requireNotNull(it.body).byteStream(),limit)
            checkImageProbe(bytes.copyOf(minOf(bytes.size,8192)),it.header("Content-Type").orEmpty())
            bytes
        }

    fun testImage(path: String) {
        // Use the actual viewer's GET, not HEAD or a Range request that some public
        // CDNs reject. Only read a small prefix, then close; execute registers cancellation.
        execute(imageRequest(path)).use {
            require(it.isSuccessful) { "HTTP ${it.code}" }
            val header = readImagePrefix(requireNotNull(it.body).byteStream())
            checkImageProbe(header, it.header("Content-Type").orEmpty())
        }
    }

    private fun sourceHeaders(s:Provider,rule:String,page:String):Map<String,String> {
        val spec=parseRule(rule)
        val headers=linkedMapOf<String,String>()
        val agent=s["httpUserAgent"].trim()
        if(agent.isNotEmpty())try{
            val (k,v)=safeHeader("User-Agent",agent)
            headers[k]=v
        }catch(_:Exception){/* invalid optional user agent */}
        headers+=headerValues(spec,s.host,page)
        return headers
    }

    private fun fetch(url:String,ref:String,s:Provider,rule:String,stored:Map<String,String>?=null,search:Pair<String,Int>?=null,paging:Boolean=false,
        pipelineOrigin:String?=null,literalDomResponse:Boolean=false):Pair<Any,String> {
        if(pipelineOrigin!=null)require(guardedFlowAddress(pipelineOrigin,url)!=null){"公开后续请求地址不安全"}
        val spec=parseRule(rule)
        val headers=sourceHeaders(s,rule,ref)+stored.orEmpty()
        val baseRequest=if(search==null)request(url,ref,headers)else searchRequest(s,search.first,search.second,headers)
        val outgoing=baseRequest.newBuilder().apply {
            if(paging)tag(SameOriginPaging::class.java,SameOriginPaging())
            pipelineOrigin?.let { tag(PublicPipelineRequest::class.java,PublicPipelineRequest(it,literalDomResponse)) }
        }.build()
        return execute(outgoing).use {
            require(it.isSuccessful) { "HTTP ${it.code}" }
            val cs=spec.charset?.let{charset(it)} ?: it.body?.contentType()?.charset()
                ?: if(it.header("Content-Type").orEmpty().contains("gb",true))charset("GB18030")
                else spec.queryCharset?.let{charset(it)} ?: Charsets.UTF_8
            if(literalDomResponse)checkLiteralDomResponse(it.header("Content-Type"),listOf("Content-Security-Policy","Content-Security-Policy-Report-Only","X-WebKit-CSP","X-Content-Security-Policy").any{key->it.header(key)!=null},
                it.header("WWW-Authenticate")!=null,it.header("Content-Disposition"))
            val bytes=readLimit(it.body!!.byteStream(),if(literalDomResponse)LITERAL_DOM_INPUT_LIMIT else 12000000)
            val node=Rules.root(bytes.toString(cs).removePrefix("\uFEFF"))
            SourceNetworkTrace.body(bytes.size, node is JsonElement)
            node to it.request.url.toString()
        }
    }

    private fun flowResponse(first:Pair<Any,String>,s:Provider,raw:String,inherited:Map<String,String> = emptyMap()):PublicReadResponse {
        if(raw.isBlank())return PublicReadResponse(first.first,first.second,inherited)
        return runPublicReadSteps(first,s.host,parsePublicReadSteps(raw),inherited){next,ref->
            fetch(next,ref,s,"",paging=true,pipelineOrigin=s.host)
        }
    }

    internal fun picture(s:Provider,base:String,path:String,rule:String):String {
        val headers=try{sourceHeaders(s,rule,base)}catch(_:Exception){return ""}
        return picture(base,path,headers)
    }

    private fun picture(base:String,path:String,headers:Map<String,String>):String =
        imagePath(absolute(base,path),base,headers)

    fun search(s:Provider,q:String,page:Int):List<Book> = searchPage(s,q,page).books

    internal fun searchPage(s:Provider,q:String,page:Int):SearchPageResult {
        require(s.searchUsable){s.searchUnsupportedReason?:"原生搜索规则不支持"}
        val steps=s["ruleSearchRequestSteps"]; val structured=s["ruleSearchPaging"]
        if(steps.isNotBlank()||structured.isNotBlank()){
            if(page !in 1..10)return SearchPageResult(emptyList(),false)
            val nextRule=s["ruleSearchNextUrl"]
            val startPage=if(structured.isNotBlank()||nextRule.isNotBlank())1 else page
            val initial=guardedFlowAddress(s.host,s.query(q,startPage)) ?: error("公开搜索地址无效")
            val first=fetch(initial,s.host,s,s["ruleSearchUrl"],search=q to startPage,paging=true,pipelineOrigin=s.host)
            val flow=flowResponse(first,s,steps)
            val start=flow.node to flow.address
            val result=when {
                structured.isNotBlank()->publicStructuredResponse(start,s.host,parsePublicPaging(structured),page,flow.variables){next,ref->fetch(next,ref,s,"",paging=true,pipelineOrigin=s.host)}
                nextRule.isNotBlank()->cursorResponse(start,nextRule,page,flow.variables){next,ref->fetch(next,ref,s,nextRule,paging=true,pipelineOrigin=s.host)}
                else->start
            } ?: return SearchPageResult(emptyList(),false)
            val hasNext=when {
                structured.isNotBlank()->parsePublicPaging(structured).next(result.first,result.second,s.host,flow.variables)!=null
                nextRule.isNotBlank()->explicitSearchNext(s.host,result,nextRule,flow.variables)
                else->searchTemplateHasNext(s,q,page)
            }
            return SearchPageResult(searchBooks(s,result.first,result.second,q,flow.variables),page<10 && hasNext,page>=10 && hasNext)
        }
        if(s["ruleSearchNextUrl"].isNotBlank()) {
            if(page !in 1..10)return SearchPageResult(emptyList(),false)
            val initial=samePublicPipelineUrl(s.host,s.query(q,1)) ?: error("游标搜索地址无效")
            val first=fetch(initial,s.host,s,s["ruleSearchUrl"],search=q to 1,paging=true,pipelineOrigin=s.host)
            val (root,base)=cursorResponse(first,s["ruleSearchNextUrl"],page){next,ref->
                fetch(next,ref,s,s["ruleSearchNextUrl"],paging=true,pipelineOrigin=s.host)
            } ?: return SearchPageResult(emptyList(),false)
            val hasNext=explicitSearchNext(s.host,root to base,s["ruleSearchNextUrl"],emptyMap())
            return SearchPageResult(searchBooks(s,root,base,q),page<10 && hasNext,page>=10 && hasNext)
        }
        if(s["ruleSearchQueryMode"]!="publicIndex") {
            val (root,base)=fetch(s.query(q,page),s.host,s,s["ruleSearchUrl"],search=q to page)
            return SearchPageResult(searchBooks(s,root,base,q),searchTemplateHasNext(s,q,page))
        }
        if(page>1)return SearchPageResult(emptyList(),false)
        val found=linkedMapOf<String,Book>()
        for(index in 1..publicIndexPageCount(s)) {
            try {
                val (root,base)=fetch(s.query(q,index),s.host,s,s["ruleSearchUrl"],search=q to index,paging=true)
                searchBooks(s,root,base,q).forEach{found.putIfAbsent(it.url,it)}
            } catch(e:java.io.IOException) {
                // Keep already verified results when a later public index page fails.
                if(found.isEmpty() || Thread.currentThread().isInterrupted)throw e
                break
            }
            if(found.size>=80)break
        }
        return SearchPageResult(found.values.take(80),false)
    }

    /** The publicIndex mode filters only the fixed, publicly rendered index; no search endpoint is invented. */
    internal fun searchBooks(s:Provider,root:Any,base:String,q:String,inherited:Map<String,String> = emptyMap()):List<Book> {
        val selected=Rules.values(root,s["ruleSearchList"],true,inherited,base)
        val parsed=selected.take(80).mapNotNull{n->
            val vars=Rules.variables(n,listOf(s["ruleSearchName"],s["ruleSearchNoteUrl"],s["ruleSearchCoverUrl"],s["ruleSearchAuthor"]),inherited)
                .let { m -> if("comic_id" in m)m else m+("comic_id" to Rules.value(n,"$.comic_id")) }
            val title=Rules.value(n,s["ruleSearchName"],vars)
            val link=absolute(base,Rules.value(n,s["ruleSearchNoteUrl"],vars,base))
            if(title.isBlank()||unresolvedRuleTemplate(title)||link.isEmpty())null else Book(
                ownedBookId(s.id,link),title,s.name,
                picture(s,base,Rules.value(n,s["ruleSearchCoverUrl"],vars),s["ruleSearchCoverUrl"]),
                sid=s.id,url=link,author=Rules.value(n,s["ruleSearchAuthor"],vars),
                comicId=vars["comic_id"].orEmpty(),
                requestHeaders=sourceHeaders(s,s["ruleSearchNoteUrl"],base),
                variables=vars,
            )
        }
        val result=if(s["ruleSearchQueryMode"]=="publicIndex") {
            val query=normalizeIndexText(q)
            parsed.filter { query.isNotEmpty() && (normalizeIndexText(it.title).contains(query) ||
                normalizeIndexText(it.author).contains(query)) }.distinctBy { it.url }
        } else parsed
        SourceNetworkTrace.selection(selected.size,parsed.size,result.size)
        return result
    }

    /** Used by both network discovery and local fixture tests; preserve source order. */
    internal fun discoveryBooks(s:Provider,feed:DiscoveryFeedRule,node:Any,base:String,inherited:Map<String,String> = emptyMap()):List<Book> {
        val seen=mutableSetOf<String>()
        val selected=Rules.values(node,feed.list,true,inherited,base)
        return selected.asSequence().mapNotNull { n->
            val vars=Rules.variables(n,listOf(feed.titleRule,feed.detail,feed.cover,feed.author),inherited)
                .let { m->if("comic_id" in m)m else m+("comic_id" to Rules.value(n,"$.comic_id")) }
            val title=Rules.value(n,feed.titleRule,vars).take(200)
            val link=absolute(base,Rules.value(n,feed.detail,vars,base))
            if(title.isBlank() || unresolvedRuleTemplate(title) || link.isBlank() || !seen.add(link)) null else Book(
                ownedBookId(s.id,link),title,s.name,
                picture(s,base,Rules.value(n,feed.cover,vars),feed.cover),
                sid=s.id,url=link,author=Rules.value(n,feed.author,vars).take(200),
                comicId=vars["comic_id"].orEmpty(),
                requestHeaders=sourceHeaders(s,feed.detail,base),variables=vars,
            )
        }.take(80).toList().also { SourceNetworkTrace.selection(selected.size,it.size,it.size) }
    }

    internal fun discover(s:Provider,feed:DiscoveryFeedRule,page:Int=1):List<Book> {
        require(s.active && s.discoveryUsable) { "请先启用支持推荐栏目的图源" }
        if(feed.pagingRule.isNotBlank()||feed.requestSteps.isNotBlank()){
            if(page !in 1..10)return emptyList()
            val startPage=if(feed.pagingRule.isNotBlank()||feed.nextRule.isNotBlank())1 else page
            val initial=guardedFlowAddress(s.host,discoveryPageAddress(s,feed,startPage) ?: "") ?: error("公开栏目地址无效")
            val first=fetch(initial,s.host,s,feed.addressRule,paging=true,pipelineOrigin=s.host)
            val flow=flowResponse(first,s,feed.requestSteps)
            val start=flow.node to flow.address
            val result=when {
                feed.pagingRule.isNotBlank()->publicStructuredResponse(start,s.host,parsePublicPaging(feed.pagingRule),page,flow.variables){next,ref->fetch(next,ref,s,"",paging=true,pipelineOrigin=s.host)}
                feed.nextRule.isNotBlank()->cursorResponse(start,feed.nextRule,page,flow.variables){next,ref->fetch(next,ref,s,feed.nextRule,paging=true,pipelineOrigin=s.host)}
                else->start
            } ?: return emptyList()
            return discoveryBooks(s,feed,result.first,result.second,flow.variables)
        }
        if(feed.nextRule.isNotBlank()) {
            val initial=samePublicPipelineUrl(s.host,feed.address) ?: error("游标栏目地址无效")
            val first=fetch(initial,s.host,s,feed.addressRule,paging=true,pipelineOrigin=s.host)
            val (node,base)=cursorResponse(first,feed.nextRule,page){next,ref->
                fetch(next,ref,s,feed.nextRule,paging=true,pipelineOrigin=s.host)
            } ?: return emptyList()
            return discoveryBooks(s,feed,node,base)
        }
        val address=discoveryPageAddress(s,feed,page) ?: error("该栏目没有声明分页")
        val (node,base)=fetch(address,s.host,s,feed.addressRule,paging=page>1)
        return discoveryBooks(s,feed,node,base)
    }

    /** Shared by the live catalog route and bounded offline fixtures. */
    internal fun catalogEntries(s:Provider,pageNode:Any,pageAddress:String,vars:Map<String,String>,publicMode:Boolean):List<Chapter> {
        if(publicMode)detectSourcePageRestriction(pageNode)?.let{throw SourceAccessException(it)}
        val strict=publicMode||s["ruleChapterNextUrl"].isNotBlank()||listOf(PIPELINE_PREFIX,DATA_RULE_PREFIX,NODES_RULE_PREFIX).any{s["ruleChapterList"].contains(it,true)}
        val selected=Rules.values(pageNode,s["ruleChapterList"],true,vars,pageAddress,strict)
        return selected.mapIndexedNotNull{i,n->
            val cv=Rules.variables(n,listOf(s["ruleChapterName"],s.contentUrlRule),vars)
            val observed=Rules.value(n,s["ruleChapterName"],cv)
            val name=observed.ifBlank{"第 ${i+1} 话"}
            val url=if(strict){
                val links=Rules.values(n,s.contentUrlRule,false,cv,pageAddress,true)
                    .map{absolute(pageAddress,it.toString())}.distinct()
                require(links.size==1&&links.single().isNotBlank()){"公开目录章节地址缺失、无效或存在多个不同地址"}
                links.single()
            }else absolute(pageAddress,Rules.value(n,s.contentUrlRule,cv,pageAddress))
            if(url.isEmpty())null else Chapter(name,url,sourceHeaders(s,s.contentUrlRule,pageAddress),cv,syntheticName=observed.isBlank())
        }.also{chapters->
            if(strict)require(chapters.size==selected.size){"公开目录存在无效章节地址"}
            SourceNetworkTrace.selection(selected.size,chapters.size,chapters.size)
        }
    }

    fun catalog(s:Provider,b:Book):Pair<Book,List<Chapter>> {
        require(s.catalogUsable){s.catalogUnsupportedReason?:"图源不支持"}
        val steps=s["ruleChapterRequestSteps"]; val structured=s["ruleChapterPaging"]
        val publicMode=steps.isNotBlank()||structured.isNotBlank()
        val origin=s.host.takeIf{publicMode}
        val (root,base)=fetch(b.url,s.host,s,s["ruleSearchNoteUrl"],b.requestHeaders,pipelineOrigin=origin)
        val initialVars=Rules.variables(root,listOf(s["ruleChapterUrl"],s["ruleIntroduce"]), (if("comic_id" in b.variables.orEmpty())b.variables.orEmpty()else b.variables.orEmpty()+("comic_id" to b.comicId)))
        val flow=if(steps.isNotBlank())flowResponse(root to base,s,steps,initialVars) else {
            val other=absolute(base,Rules.value(root,s["ruleChapterUrl"],initialVars,base))
            val response=if(other.isNotEmpty())fetch(other,b.url,s,s["ruleChapterUrl"],pipelineOrigin=origin)else root to base
            PublicReadResponse(response.first,response.second,initialVars)
        }
        val vars=flow.variables
        fun parse(pageNode:Any,pageAddress:String):List<Chapter> =
            catalogEntries(s,pageNode,pageAddress,vars,publicMode)
        val first=flow.node to flow.address
        val chapters=(if(structured.isNotBlank()){
            publicStructuredPages(first,s.host,parsePublicPaging(structured),24,vars,
                {next,ref->fetch(next,ref,s,"",paging=true,pipelineOrigin=s.host)},::parse)
        }else boundedRulePages(first,s["ruleChapterNextUrl"],12,vars,true,
            { next,ref -> fetch(next,ref,s,s["ruleChapterNextUrl"],paging=true,pipelineOrigin=origin) },::parse))
            .let{rows->
                if(s["ruleChapterNextUrl"].isBlank()&&structured.isBlank())rows
                else rows.distinctBy{chapter->chapter.url to chapter.name}.also{distinct->
                    if(structured.isNotBlank()&&parsePublicPaging(structured).let{it.mode=="offset"||it.itemTotalRule.isNotBlank()})
                        require(distinct.size==rows.size){"公开分页目录出现重复条目，完整性未确认"}
                }
            }
        require(chapters.isNotEmpty()) { "未解析到章节，请检查图源" }
        return b.copy(intro=Rules.value(root,s["ruleIntroduce"],vars).take(350),variables=vars) to chapters
    }

    /** The actual page-extraction path, shared with synthetic fixtures. */
    internal fun pageReferences(s:Provider,pageNode:Any,pageAddress:String,inherited:Map<String,String>,publicMode:Boolean):List<Pair<String,String>> = withSelectedPageAccess {
        detectSourcePageRestriction(pageNode)?.let { throw SourceAccessException(it) }
        val vars=Rules.variables(pageNode,listOf(s["ruleBookContent"]),inherited)
        val strict=publicMode||s["ruleContentNextUrl"].isNotBlank()||listOf(PIPELINE_PREFIX,DATA_RULE_PREFIX,NODES_RULE_PREFIX).any{s["ruleBookContent"].contains(it,true)}
        val selected=if(isPublicDomProjection(s))selectLiteralDomPageValues(s,pageNode,pageAddress,vars)
            else Rules.values(pageNode,s["ruleBookContent"],false,vars,pageAddress,strict)
        val refs=selected.mapNotNull { value ->
            val raw=value.toString()
            absolute(pageAddress,raw).takeIf{it.isNotBlank()}?.let{raw to pageAddress}
        }
        if(strict)require(refs.size==selected.size && refs.isNotEmpty() && refs.size<MAX_NODES){"公开画页规则返回无效地址或未取得图片"}
        refs.also{SourceNetworkTrace.selection(selected.size,it.size,it.size)}
    }

    fun pages(s:Provider,b:Book,c:Chapter):List<String> {
        require(s.readUsable){s.readUnsupportedReason?:"图源不支持"}
        val inherited=b.variables.orEmpty()+c.variables.orEmpty()
        val resolve=s["ruleImageResolve"].takeIf{it.trim() !in missingRuleMarkers}
        val steps=s["ruleContentRequestSteps"];val structured=s["ruleContentPaging"]
        val publicMode=resolve!=null||steps.isNotBlank()||structured.isNotBlank()||isPublicDomProjection(s)
        val origin=s.host.takeIf{publicMode}
        if(isPublicDomProjection(s))checkLiteralDomAddress(s.host,c.url)
        val initial=fetch(c.url,b.url,s,s.contentUrlRule,c.requestHeaders,pipelineOrigin=origin,literalDomResponse=isPublicDomProjection(s))
        val flow=flowResponse(initial,s,steps,inherited)
        val first=flow.node to flow.address
        fun parse(pageNode:Any,pageAddress:String):List<Pair<String,String>> =
            pageReferences(s,pageNode,pageAddress,flow.variables,publicMode)
        val references=if(structured.isNotBlank()){
            publicStructuredPages(first,s.host,parsePublicPaging(structured),24,flow.variables,
                {next,ref->fetch(next,ref,s,"",paging=true,pipelineOrigin=s.host)},::parse)
        }else boundedRulePages(first,s["ruleContentNextUrl"],24,flow.variables,true,
            { next,ref -> fetch(next,ref,s,s["ruleContentNextUrl"],paging=true,pipelineOrigin=origin) },::parse)
        val base=flow.address
        val output=if(resolve!=null) {
            resolveIntermediatePages(references,base,{ intermediate,address -> withSelectedPageAccess {
                val vars=Rules.variables(intermediate,listOf(resolve),flow.variables)
                val headers=sourceHeaders(s,resolve,address)
                Rules.values(intermediate,resolve,false,vars,address,true).map{raw->
                    picture(address,raw.toString(),headers).also{require(it.isNotBlank()){"中间画页存在无效图片地址"}}
                }
            } }, { next,ref -> fetch(next,ref,s,s["ruleBookContent"],paging=true,pipelineOrigin=s.host) })
        }else references.map{(raw,address)->
            picture(address,raw,sourceHeaders(s,s["ruleBookContent"],address))
        }.filter{it.isNotBlank()}
        return (if(s["ruleContentNextUrl"].isBlank()&&structured.isBlank())output else output.distinct().also{distinct->
            if(structured.isNotBlank()&&parsePublicPaging(structured).let{it.mode=="offset"||it.itemTotalRule.isNotBlank()})
                require(distinct.size==output.size){"公开分页画页出现重复条目，完整性未确认"}
        }).also{require(it.isNotEmpty()){"没有可读图片"}}
    }
}
