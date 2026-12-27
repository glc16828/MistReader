package cn.mist.reader

import com.google.gson.*
import java.io.*
import java.net.*
import java.util.zip.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
)

data class Provider(val rules: Map<String, String>, val active: Boolean = false) {
    operator fun get(k: String) = rules[k].orEmpty()

    val name
        get() = this["bookSourceName"]

    val host
        get() = this["bookSourceUrl"]

    val id
        get() = listOf(name, host, this["ruleSearchUrl"]).joinToString("|")

    /** null means the declarative format is supported, not that the website is online. */
    val unsupportedReason: String?
        get() { return try {
            when {
                !name.isNotBlank() -> "缺少图源名称"
                absolute("", host).isEmpty() || hasStaticCredential(host) -> "仅支持不含凭据的公网 HTTP(S)"
                this["ruleBookContentDecoder"].isNotBlank() -> "图片需要专用解码器"
                else -> {
                    for (key in keys) {
                        if (this[key].trim() in listOf("", "\"\"", "''", "#", "-")) return "缺少必要规则：$key"
                        try {
                            val spec = parseRule(this[key])
                            if (key == "ruleSearchUrl") {
                                val url = searchTemplate(spec.expression, "test", 1)
                                require(absolute(host, url).isNotEmpty()) { "搜索地址无效或不安全" }
                                require(!hasStaticCredential(url)) { "搜索模板含静态凭据" }
                            } else {
                                validateSelection(spec.expression)
                            }
                        } catch (e: Exception) {
                            return "$key：${e.message ?: "不支持的规则"}"
                        }
                    }
                    // A separately scripted chapter URL can be omitted; the public detail page may still list chapters.
                    null
                }
            }
        } catch (_: Exception) { "规则格式无效" } }

    val usable: Boolean get() = unsupportedReason == null

    /** Safe compatibility omissions, e.g. credential headers that will never be sent. */
    val compatibilityWarnings: List<String>
        get() = (keys + listOf("ruleChapterUrl","ruleSearchCoverUrl","ruleSearchAuthor","ruleIntroduce","ruleChapterName"))
            .mapNotNull { key ->
                val raw = this[key]
                if (raw.isBlank()) null else try {
                    val spec = parseRule(raw)
                    if (key != "ruleSearchUrl") validateSelection(spec.expression)
                    spec.warnings.takeIf { it.isNotEmpty() }?.joinToString("、")?.let { "$key：$it" }
                } catch (_: Exception) {
                    if (key in keys) null else "$key：附加规则不支持，已忽略"
                }
            }.take(8)

    fun query(word: String, page: Int): String {
        return try {
            val raw = searchTemplate(parseRule(this["ruleSearchUrl"]).expression, word, page)
            if (hasStaticCredential(raw)) "" else absolute(host, raw)
        } catch (_: Exception) { "" }
    }

    companion object {
        val keys =
            "ruleSearchUrl ruleSearchList ruleSearchName ruleSearchNoteUrl ruleChapterList ruleContentUrl ruleBookContent"
                .split(" ")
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
                            (it.key in discoveryUrlKeys && (it.value.isJsonArray || it.value.isJsonObject)))
                    }
                    .associate { it.key to if (it.value.isJsonPrimitive) it.value.asString else it.value.toString().take(65536) }
            Provider(fields).takeIf { it.name.isNotBlank() }
        }
        .distinctBy { it.id }
        .also { require(it.isNotEmpty()) { "未识别到图源" } }
}

fun merge(old: List<Provider>, incoming: List<Provider>): List<Provider> {
    val byId = old.associateBy { it.id }.toMutableMap()
    incoming.forEach { byId[it.id] = it.copy(active = byId[it.id]?.active == true && it.usable) }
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

fun absolute(base: String, path: String): String {
    if (path.isBlank() || path.startsWith("#") || path.any { it.code < 32 }) return ""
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
    "sec-ch-ua" to "Sec-CH-UA",
    "sec-ch-ua-mobile" to "Sec-CH-UA-Mobile",
    "sec-ch-ua-platform" to "Sec-CH-UA-Platform",
    "platform" to "platform",
    "version" to "version",
)
private const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/128.0 Mobile Safari/537.36"
private const val MAX_NODES = 4000

private data class RuleSpec(
    val expression: String,
    val headers: Map<String, String> = emptyMap(),
    val charset: String? = null,
    val put: Map<String, String> = emptyMap(),
    val warnings: List<String> = emptyList(),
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

private fun safeHeader(name: String, value: String, allowContext: Boolean = false): Pair<String,String> {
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
        "platform", "version" -> require(value.matches(Regex("[0-9A-Za-z._-]{1,32}"))) { "版本请求头无效" }
    }
    return canonical to value
}

private fun parseRule(raw: String): RuleSpec {
    require(raw.length <= 65536) { "规则过长" }
    val markers = metadata.findAll(raw).toList()
    val expression = raw.substring(0, markers.firstOrNull()?.range?.first ?: raw.length).trim()
    if (Regex(":_\\w+_").containsMatchIn(expression)) error("专用编码规则暂不支持")
    if (Provider.unsafe.containsMatchIn(expression)) error("需要外部脚本或专用桥接，暂不支持")
    require(expression.length <= 4096) { "选择器或 URL 模板过长" }
    val headers = linkedMapOf<String,String>()
    val put = linkedMapOf<String,String>()
    val warnings = mutableListOf<String>()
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
                if(normalized in listOf("UTF-8", "GB18030", "GBK", "BIG5", "SHIFT_JIS", "EUC-KR")) cs = normalized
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
    return RuleSpec(expression, headers, cs, put, warnings.distinct())
}

private fun searchTemplate(raw: String, word: String, page: Int): String {
    require(raw.isNotBlank() && !explicitMethod.containsMatchIn(raw)) { "仅支持 GET 搜索" }
    require(page in 1..10000) { "页码越界" }
    val result = template.replace(raw) {
        val token = it.groupValues[1].ifEmpty { it.value }.filterNot(Char::isWhitespace)
        when (token) {
            "searchKey", "key" -> encode(word)
            "searchPage", "page" -> page.toString()
            else -> {
                val n = Regex("""\(searchPage-1\)\*(\d{1,4})""").matchEntire(token)?.groupValues?.get(1)
                    ?: Regex("""(\d{1,4})\*\(searchPage-1\)""").matchEntire(token)?.groupValues?.get(1)
                val limit = n?.toIntOrNull() ?: error("搜索模板需要专用脚本")
                require(limit in 1..1000) { "分页参数过大" }
                ((page - 1) * limit).toString()
            }
        }
    }
    require(!result.contains("{{") && !result.contains("}}")) { "未知的动态模板" }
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
                else obj.entrySet().take(16).mapNotNull { (name,value)->
                    val label=discoveryLabel(name)
                    if(label.isNotBlank() && value.isJsonPrimitive && value.asJsonPrimitive.isString)
                        NamedDiscovery(label,value.asString) else null
                }
            }
        }.take(16)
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
    }.take(16)
}

private fun selectionForDiscovery(raw:String):Boolean = runCatching {
    val spec=parseRule(raw)
    require(spec.expression.isNotBlank())
    validateSelection(spec.expression)
}.isSuccess

/** No discovery is synthesized from a search template. Every endpoint is explicit and
 * separately validated; unsupported optional discovery rules cannot disable ordinary search. */
internal fun discoveryFeeds(s: Provider): List<DiscoveryFeedRule> {
    if(!s.active) return emptyList()
    val result=mutableListOf<DiscoveryFeedRule>()
    for(family in discoveryFamilies) {
        val keys=family.keys.filter { s[it].isNotBlank() }
        for(key in keys) {
            val prefixes=(listOf(key.removeSuffix("Url"))+family.prefixes).distinct()
            fun field(suffixes:List<String>, fallback:String=""):String {
                val candidates=prefixes.flatMap { prefix->suffixes.map { s[prefix+it] } }.filter { it.isNotBlank() }
                // An explicitly configured invalid selector is not silently substituted for a required rule.
                if(candidates.isNotEmpty()) return candidates.first().takeIf(::selectionForDiscovery).orEmpty()
                if(fallback.isNotBlank() && selectionForDiscovery(fallback)) return fallback
                return ""
            }
            val list=field(listOf("List","BookList"),s["ruleSearchList"])
            val titleRule=field(listOf("Name","BookName","BookTitle"),s["ruleSearchName"])
            val detail=field(listOf("NoteUrl","BookUrl","DetailUrl","InfoUrl","BookNoteUrl","BookDetailUrl"),s["ruleSearchNoteUrl"])
            if(list.isBlank() || titleRule.isBlank() || detail.isBlank()) continue
            val cover=field(listOf("CoverUrl","Cover","BookCoverUrl"),s["ruleSearchCoverUrl"])
            val author=field(listOf("Author","BookAuthor"),s["ruleSearchAuthor"])
            for(entry in namedDiscoveryRules(s[key])) {
                if(result.size>=16) return result
                val address=runCatching {
                    val spec=parseRule(entry.rule)
                    require(!Regex("(?i)searchKey|\\{\\{\\s*key\\s*}}") .containsMatchIn(spec.expression))
                    val resolved=searchTemplate(spec.expression,"",1)
                    require(!hasStaticCredential(resolved))
                    absolute(s.host,resolved).also { require(it.isNotBlank()) }
                }.getOrNull() ?: continue
                val title=entry.title.ifBlank { family.title }
                val kind=discoveryKind(title,family,entry.kind)
                val identity=stableRulesFingerprint(mapOf("provider" to s.id,"key" to key,"title" to title,"address" to address))
                if(result.none { it.address==address && it.title==title })
                    result+=DiscoveryFeedRule(identity,title,kind,address,entry.rule,list,titleRule,detail,cover,author)
            }
        }
    }
    return result
}

/** Canonical and length-framed to prevent collisions when values contain separators. */
internal fun stableRulesFingerprint(rules: Map<String,String>):String {
    val digest=java.security.MessageDigest.getInstance("SHA-256")
    fun field(text:String) {
        val bytes=text.toByteArray(Charsets.UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());digest.update(bytes)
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
    val hash = rule.indexOf('#', offset)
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
private fun safeRegex(pattern: String): com.google.re2j.Pattern {
    require(pattern.length in 1..160 && !pattern.contains("(?") &&
        !Regex("""\\[1-9]""").containsMatchIn(pattern) &&
        !Regex("""\)\s*[*+?\{]""").containsMatchIn(pattern) &&
        !Regex("""\{\d{4,}""").containsMatchIn(pattern) &&
        pattern.count { it in "*+?" } <= 6
    ) { "复杂正则替换暂不支持" }
    return try { com.google.re2j.Pattern.compile(pattern) }
    catch (_: Exception) { error("正则替换语法不支持") }
}

private fun validateSelection(raw: String) {
    if (raw.isBlank() || raw.trim() in listOf("\"\"", "''")) return
    require(raw.length <= 4096 && !Provider.unsafe.containsMatchIn(raw)) { "不支持专用规则" }
    require(!raw.contains("{{") && !raw.contains("}}")) { "动态选择器需脚本" }
    require(!raw.startsWith("http", true) || !explicitMethod.containsMatchIn(raw)) { "仅支持 GET" }
    require(!raw.startsWith("http",true) || !hasStaticCredential(raw)) { "链接模板含静态凭据" }
    val getRemoved = getVariable.replace(raw, "")
    require(!getRemoved.contains("@get:", true)) { "未知变量格式" }
    require(!getRemoved.contains("@put:", true)) { "变量声明必须在规则末尾" }
    require(!Regex("""\[\?\(""").containsMatchIn(raw)) { "JSONPath 过滤表达式暂不支持" }
    require(!Regex("(?i):matches(?:Own|WholeText|WholeOwnText)?\\s*\\(|\\[.*?~=").containsMatchIn(raw)) {
        "选择器内嵌正则暂不支持，请使用独立替换规则"
    }
    // Validate the simple replacement syntax early; malformed regex never reaches composition.
    for (branch in splitOuter(raw.removePrefix("-"), listOf("||","|")))
        for (piece in splitOuter(branch, listOf("&&","&"))) {
            if (!piece.startsWith("http", true)) replacement(piece.trim())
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

object Rules {
    fun root(text: String): Any =
        if (text.trimStart().startsWith("{") || text.trimStart().startsWith("["))
            JsonParser.parseString(text)
        else Jsoup.parse(text)

    private fun jsonTokens(raw: String): List<Pair<Boolean,String>> {
        val path = raw.removePrefix("$")
        val out = mutableListOf<Pair<Boolean,String>>()
        var i = 0
        var recursive = false
        while (i < path.length) {
            when {
                path.startsWith("..", i) -> { recursive = true; i += 2 }
                path[i] == '.' -> i++
                path[i] == '[' -> {
                    val end = path.indexOf(']', i + 1)
                    require(end >= 0) { "JSONPath 括号不匹配" }
                    val key = path.substring(i + 1, end).trim()
                    require(key == "*" || key.matches(Regex("-?\\d{1,6}")) ||
                        (key.length >= 2 && key.first() in listOf('\'', '"') && key.last() == key.first())) { "不支持的 JSONPath 索引" }
                    out += recursive to unquote(key)
                    recursive = false
                    i = end + 1
                }
                else -> {
                    val start = i
                    while (i < path.length && path[i] != '.' && path[i] != '[') i++
                    val key = path.substring(start,i)
                    require(key.isNotBlank() && key.length <= 128 && key.none { it in "()]{}" }) { "不支持的 JSONPath 键" }
                    out += recursive to key
                    recursive = false
                }
            }
            require(out.size <= 48) { "JSONPath 过深" }
        }
        require(!recursive) { "JSONPath 递归缺少字段" }
        return out
    }

    private fun children(j: JsonElement): List<JsonElement> = when {
        j.isJsonArray -> j.asJsonArray.take(MAX_NODES)
        j.isJsonObject -> j.asJsonObject.entrySet().take(MAX_NODES).map { it.value }
        else -> emptyList()
    }

    private fun select(j: JsonElement, key: String): List<JsonElement> = when {
        key == "*" -> children(j)
        j.isJsonObject -> listOfNotNull(j.asJsonObject.get(key))
        j.isJsonArray -> listOfNotNull(key.toIntOrNull()?.let {
            val i = if (it < 0) j.asJsonArray.size() + it else it
            if (i in 0 until j.asJsonArray.size()) j.asJsonArray[i] else null
        })
        else -> emptyList()
    }

    private fun json(root: JsonElement, path: String): List<JsonElement> {
        var nodes = listOf(root)
        for ((recursive,key) in jsonTokens(path)) {
            val next = ArrayList<JsonElement>()
            if (!recursive) {
                for (node in nodes) {
                    next += select(node,key).take(MAX_NODES-next.size)
                    if (next.size >= MAX_NODES) break
                }
            } else {
                var visited=0
                fun walk(node: JsonElement, depth: Int) {
                    if (depth > 32 || next.size >= MAX_NODES || visited++ >= MAX_NODES) return
                    next += select(node,key).take(MAX_NODES-next.size)
                    for (child in children(node)) {
                        if(next.size >= MAX_NODES || visited >= MAX_NODES) break
                        walk(child,depth+1)
                    }
                }
                for (node in nodes) walk(node,0)
            }
            nodes = next
        }
        val result = ArrayList<JsonElement>()
        for (n in nodes) {
            if (n.isJsonArray) result.addAll(n.asJsonArray.take(MAX_NODES-result.size))
            else result.add(n)
            if (result.size >= MAX_NODES) break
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

    private fun step(root: Any, raw: String, list: Boolean): List<Any> {
        val jsonHint=raw.startsWith("@json:", true)
        val xpathHint=raw.startsWith("@xpath:", true)
        val cssHint=raw.startsWith("@css:", true)
        val path=if (jsonHint || xpathHint || cssHint) raw.substringAfter(':').trim() else raw
        if (path.isBlank() || path in listOf("\"\"", "''")) return emptyList()
        if (path.contains("{\$")) { // braces escaped on ICU (Android)
            return listOf(interpolation.matchEntire(path)?.let { value(root,it.groupValues[1]) }
                ?: interpolation.replace(path) { encode(value(root,it.groupValues[1])) })
        }
        if (path.startsWith("http://",true) || path.startsWith("https://",true)) return listOf(path)
        if (path.startsWith("$") || jsonHint || (root is JsonElement && !cssHint && !xpathHint)) {
            if(root !is JsonElement) return emptyList()
            return json(root, if(path.startsWith("$")) path else "$."+path)
        }
        if (root !is Element) return emptyList()
        if (xpathHint || path.startsWith("/") || path.startsWith("./")) {
            val tail = Regex("""/(?:@([\w:-]+)|text\(\))$""").find(path)
            val selector = path.removeSuffix(tail?.value.orEmpty())
            val result = if(selector.isBlank() || selector==".") listOf(root)
            else root.selectXpath(if(root !is Document && selector.startsWith("//")) ".$selector" else selector).take(MAX_NODES)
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
            val index=Regex("""\.(-?\d+)$""").find(p)
            val q=p.removeSuffix(index?.value.orEmpty())
            val css=when{
                q.startsWith("class.") -> "."+q.drop(6).trim().replace(Regex("\\s+"),".")
                q.startsWith("id.") -> "#"+q.drop(3)
                q.startsWith("text.") -> ":containsOwn("+q.drop(5)+")"
                else -> q.removePrefix("tag.")
            }
            val selected=ArrayList<Element>()
            for (n in nodes) {
                val hits=n.select(css)
                val a=hits.filterNot{it===n}.ifEmpty{hits.toList()}
                val i=index?.groupValues?.get(1)?.toIntOrNull()
                val batch=if(i==null)a else listOfNotNull(a.getOrNull(if(i<0)a.size+i else i))
                selected+=batch.take(MAX_NODES-selected.size)
                if(selected.size>=MAX_NODES)break
            }
            nodes=selected
        }
        return if(list)nodes else nodes.map{attr(it,attribute)}
    }

    fun values(node: Any, rule: String, list: Boolean = false, variables: Map<String,String> = emptyMap()): List<Any> {
        val spec=try{parseRule(rule)}catch(_:Exception){return emptyList()}
        val r=spec.expression
        val reversed=r.startsWith("-")
        val expr=r.removePrefix("-")
        // Full URL templates contain literal & in their query string.
        val direct=expr.startsWith("http://",true)||expr.startsWith("https://",true)||
            (expr.startsWith("/") && expr.contains("{\$"))
        val branches=if(direct)listOf(expr)else splitOuter(expr,listOf("||","|"))
        for(branch in branches) {
            val pieces=if(direct)listOf(branch)else splitOuter(branch,listOf("&&","&"))
            val result=ArrayList<Any>()
            for(piece in pieces) {
                try {
                    validateSelection(piece.trim())
                    val rep=if(list)Replacement(piece.trim())else replacement(piece.trim())
                    val path=withVariables(rep.selector,variables)
                    val values=step(node,path,list)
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
                        if(result.size>=MAX_NODES)break
                    }
                }catch(_:Exception){ /* unsupported optional branch is omitted, never executed */ }
                if(result.size>=MAX_NODES)break
            }
            if(result.isNotEmpty())return if(reversed)result.asReversed()else result
        }
        return emptyList()
    }

    fun value(n: Any, r: String, variables: Map<String,String> = emptyMap()) =
        values(n,r,false,variables).firstOrNull()?.toString().orEmpty()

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
        return call.execute()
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
            if(req.method!="GET" && req.method!="HEAD") throw IOException("仅支持 GET/HEAD")
            var redirectCount=0
            while(true) {
                if(absolute("",req.url.toString()).isEmpty()) throw IOException("地址无效")
                val response=chain.proceed(req)
                if(!response.isRedirect)return@addInterceptor response
                val location=response.header("Location")
                val next=location?.let{req.url.resolve(it)}
                if(next==null || redirectCount++>=5) return@addInterceptor response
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

    private fun fetch(url:String,ref:String,s:Provider,rule:String,stored:Map<String,String>?=null):Pair<Any,String> {
        val spec=parseRule(rule)
        val headers=sourceHeaders(s,rule,ref)+stored.orEmpty()
        return execute(request(url,ref,headers)).use {
            require(it.isSuccessful) { "HTTP ${it.code}" }
            val cs=spec.charset?.let{charset(it)} ?: it.body?.contentType()?.charset()
                ?: if(it.header("Content-Type").orEmpty().contains("gb",true))charset("GB18030")else Charsets.UTF_8
            Rules.root(readLimit(it.body!!.byteStream(),12000000).toString(cs).removePrefix("\uFEFF")) to it.request.url.toString()
        }
    }

    internal fun picture(s:Provider,base:String,path:String,rule:String):String {
        val headers=try{sourceHeaders(s,rule,base)}catch(_:Exception){return ""}
        return picture(base,path,headers)
    }

    private fun picture(base:String,path:String,headers:Map<String,String>):String =
        imagePath(absolute(base,path),base,headers)

    fun search(s:Provider,q:String,page:Int):List<Book> {
        require(s.usable){s.unsupportedReason?:"图源不支持"}
        val (root,base)=fetch(s.query(q,page),s.host,s,s["ruleSearchUrl"])
        return Rules.values(root,s["ruleSearchList"],true).take(80).mapNotNull{n->
            val vars=Rules.variables(n,listOf(s["ruleSearchName"],s["ruleSearchNoteUrl"],s["ruleSearchCoverUrl"],s["ruleSearchAuthor"]))
                .let { m -> if("comic_id" in m)m else m+("comic_id" to Rules.value(n,"$.comic_id")) }
            val title=Rules.value(n,s["ruleSearchName"],vars)
            val link=absolute(base,Rules.value(n,s["ruleSearchNoteUrl"],vars))
            if(title.isEmpty()||link.isEmpty())null else Book(
                s.name+"|"+link,title,s.name,
                picture(s,base,Rules.value(n,s["ruleSearchCoverUrl"],vars),s["ruleSearchCoverUrl"]),
                sid=s.id,url=link,author=Rules.value(n,s["ruleSearchAuthor"],vars),
                comicId=vars["comic_id"].orEmpty(),
                requestHeaders=sourceHeaders(s,s["ruleSearchNoteUrl"],base),
                variables=vars,
            )
        }
    }

    /** Used by both network discovery and local fixture tests; preserve source order. */
    internal fun discoveryBooks(s:Provider,feed:DiscoveryFeedRule,node:Any,base:String):List<Book> {
        val seen=mutableSetOf<String>()
        return Rules.values(node,feed.list,true).asSequence().mapNotNull { n->
            val vars=Rules.variables(n,listOf(feed.titleRule,feed.detail,feed.cover,feed.author))
                .let { m->if("comic_id" in m)m else m+("comic_id" to Rules.value(n,"$.comic_id")) }
            val title=Rules.value(n,feed.titleRule,vars).take(200)
            val link=absolute(base,Rules.value(n,feed.detail,vars))
            if(title.isBlank() || link.isBlank() || !seen.add(link)) null else Book(
                s.name+"|"+link,title,s.name,
                picture(s,base,Rules.value(n,feed.cover,vars),feed.cover),
                sid=s.id,url=link,author=Rules.value(n,feed.author,vars).take(200),
                comicId=vars["comic_id"].orEmpty(),
                requestHeaders=sourceHeaders(s,feed.detail,base),variables=vars,
            )
        }.take(24).toList()
    }

    internal fun discover(s:Provider,feed:DiscoveryFeedRule):List<Book> {
        require(s.active && s.usable) { "请先启用兼容图源" }
        val (node,base)=fetch(feed.address,s.host,s,feed.addressRule)
        return discoveryBooks(s,feed,node,base)
    }

    fun catalog(s:Provider,b:Book):Pair<Book,List<Chapter>> {
        require(s.usable){s.unsupportedReason?:"图源不支持"}
        val (root,base)=fetch(b.url,s.host,s,s["ruleSearchNoteUrl"],b.requestHeaders)
        val vars=Rules.variables(root,listOf(s["ruleChapterUrl"],s["ruleIntroduce"]), (if("comic_id" in b.variables.orEmpty())b.variables.orEmpty()else b.variables.orEmpty()+("comic_id" to b.comicId)))
        val other=absolute(base,Rules.value(root,s["ruleChapterUrl"],vars))
        val (node,address)=if(other.isNotEmpty())fetch(other,b.url,s,s["ruleChapterUrl"])else root to base
        val chapters=Rules.values(node,s["ruleChapterList"],true,vars).mapIndexedNotNull{i,n->
            val cv=Rules.variables(n,listOf(s["ruleChapterName"],s["ruleContentUrl"]),vars)
            val name=Rules.value(n,s["ruleChapterName"],cv).ifBlank{"第 ${i+1} 话"}
            val url=absolute(address,Rules.value(n,s["ruleContentUrl"],cv))
            if(url.isEmpty())null else Chapter(name,url,sourceHeaders(s,s["ruleContentUrl"],address),cv)
        }
        require(chapters.isNotEmpty()) { "未解析到章节，请检查图源" }
        return b.copy(intro=Rules.value(root,s["ruleIntroduce"],vars).take(350),variables=vars) to chapters
    }

    fun pages(s:Provider,b:Book,c:Chapter):List<String> {
        require(s.usable){s.unsupportedReason?:"图源不支持"}
        val (node,base)=fetch(c.url,b.url,s,s["ruleContentUrl"],c.requestHeaders)
        val vars=Rules.variables(node,listOf(s["ruleBookContent"]),b.variables.orEmpty()+c.variables.orEmpty())
        val headers=sourceHeaders(s,s["ruleBookContent"],base)
        return Rules.values(node,s["ruleBookContent"],false,vars)
            .map{picture(base,it.toString(),headers)}
            .filter{it.isNotBlank()}
            .also{require(it.isNotEmpty()){"没有可读图片"}}
    }
}
