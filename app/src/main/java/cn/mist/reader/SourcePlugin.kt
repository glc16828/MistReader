package cn.mist.reader

import com.google.gson.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Declarative, versioned plugin format. This is not an executable app or JavaScript bundle. */
internal enum class SourceCapability(val wireName: String) {
    SEARCH("search"), DISCOVER("discover"), CATALOG("catalog"), PAGES("pages"), ACCOUNT("account");

    companion object {
        fun fromWireName(value: String): SourceCapability =
            entries.firstOrNull { it.wireName == value } ?: throw IllegalArgumentException("不支持的插件能力：${value.take(40)}")
    }
}

internal data class MistPluginManifest(
    val id: String,
    val version: String,
    val capabilities: Set<SourceCapability>,
    val apiVersion: Int = 1,
) {
    companion object {
        private const val FORMAT = "mistplugin"
        private const val API = "mistPluginApiVersion"
        private const val ID = "mistPluginId"
        private const val VERSION = "mistPluginVersion"
        private const val CAPABILITIES = "mistPluginCapabilities"
        private val reserved = setOf(API, ID, VERSION, CAPABILITIES)
        private val allowedManifest = setOf("format", "apiVersion", "id", "version", "capabilities", "rules")
        private val validId = Regex("[a-z][a-z0-9]*(?:[._-][a-z0-9]+)*")
        private val validVersion = Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[a-zA-Z0-9.-]+)?")

        private fun metadataPresent(p: Provider) = p.rules.keys.any { it.startsWith("mistPlugin", true) }

        private fun parseMetadata(p: Provider): MistPluginManifest {
            require(p.rules.keys.filter { it.startsWith("mistPlugin", true) }.toSet() == reserved) {
                "插件清单字段不完整或不受支持"
            }
            require(p.rules[API] == "1") { "不支持的插件 API 版本" }
            val id = p.rules.getValue(ID)
            val version = p.rules.getValue(VERSION)
            require(id.length in 1..100 && validId.matches(id)) { "插件 ID 无效" }
            require(version.length in 1..64 && validVersion.matches(version)) { "插件版本无效" }
            val raw = p.rules.getValue(CAPABILITIES).split(',')
            require(raw.isNotEmpty() && raw.size <= SourceCapability.entries.size && raw.distinct().size == raw.size) {
                "插件能力重复或为空"
            }
            val capabilities = raw.map(SourceCapability::fromWireName).toSet()
            require(capabilities.any { it == SourceCapability.SEARCH || it == SourceCapability.DISCOVER }) {
                "插件须声明搜索或发现能力"
            }
            require(SourceCapability.PAGES !in capabilities || SourceCapability.CATALOG in capabilities) {
                "画页能力需要目录能力"
            }
            return MistPluginManifest(id, version, capabilities)
        }

        /**
         * Read descriptor only. Do not call Provider.id/usability here: those getters depend on
         * this descriptor. Invalid reserved metadata is fail-closed, never a legacy fallback.
         */
        fun ofProvider(p: Provider): MistPluginManifest? =
            if (metadataPresent(p)) runCatching { parseMetadata(p) }.getOrNull() else null

        fun permits(p: Provider, capability: SourceCapability): Boolean =
            if (!metadataPresent(p)) true else ofProvider(p)?.capabilities?.contains(capability) == true

        /**
         * Converts a plugin v1 manifest into the same persisted Provider format as legacy
         * sources. No URL is fetched and no import-time code runs. Reserved metadata is generated
         * here, not accepted from nested rules; any extra manifest field is rejected.
         */
        fun parse(json: JsonObject): Provider? {
            val format = json.get("format")
            if (format?.isJsonPrimitive != true || !format.asJsonPrimitive.isString || format.asString != FORMAT) return null
            require(json.keySet() == allowedManifest) { "插件清单缺少字段或包含不支持的字段" }
            val api = json.get("apiVersion")
            require(api.isJsonPrimitive && api.asJsonPrimitive.isNumber && api.toString() == "1") {
                "不支持的插件 API 版本"
            }
            fun string(key: String): String {
                val value = json.get(key)
                require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "插件字段 $key 必须为字符串" }
                return value.asString
            }
            val cap = json.get("capabilities")
            require(cap.isJsonArray && cap.asJsonArray.size() in 1..SourceCapability.entries.size) { "插件能力格式无效" }
            val capStrings = cap.asJsonArray.map {
                require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "插件能力必须为字符串" }
                it.asString.also { name -> SourceCapability.fromWireName(name) }
            }
            val rulesJson = json.get("rules")
            require(rulesJson.isJsonObject && rulesJson.asJsonObject.size() in 1..256) { "插件规则格式无效" }
            val rules = rulesJson.asJsonObject.entrySet().associate { (k, v) ->
                require(k.length in 1..100 && !k.startsWith("mistPlugin", true) &&
                    k !in setOf("id", "active", "enable", "stableId")) { "不支持的插件规则字段" }
                require(v.isJsonPrimitive && v.asJsonPrimitive.isString && v.asString.length <= 65_536) {
                    "插件规则必须为声明式字符串"
                }
                k to v.asString
            }
            return validateFlat(Provider(rules + mapOf(
                API to "1", ID to string("id"), VERSION to string("version"), CAPABILITIES to capStrings.joinToString(","),
            )))
        }

        /** Accepts both normal persisted providers and the export/backup form of a plugin. */
        fun validateFlat(p: Provider): Provider {
            if (!metadataPresent(p)) return p
            val manifest = parseMetadata(p)
            require(p.name.isNotBlank() && publicSourceWebsite(p) != null) { "插件须提供名称和不含凭据的公网网站" }
            return upgradeKnownPublicIndexDemo(p.copy(rules = p.rules + (CAPABILITIES to SourceCapability.entries
                .filter { it in manifest.capabilities }.joinToString(",") { it.wireName })))
        }

        // Compatibility fix for the exact previously distributed 0.1.0 sample only.
        // There is no source bundled here: even its endpoint is copied from the user's existing rules.
        private const val OLD_DEMO_FINGERPRINT = "26531c80643a6f098c232fc83bba6dab294c824cbd8a746a21dc35de7f15140c"
        private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        fun upgradeKnownPublicIndexDemo(p: Provider): Provider =
            if(ofProvider(p)?.id=="cn.mistreader.demo.kuaikan.publicfirst")
                upgradeExactPublicIndexDemo(p,OLD_DEMO_FINGERPRINT)
            else p

        /** Fingerprint match is mandatory; any user edits leave all rules untouched.
         * Test seam supplies a fingerprint for a fictional local fixture. */
        internal fun upgradeExactPublicIndexDemo(p:Provider,expectedFingerprint:String):Provider {
            val manifest=ofProvider(p) ?: return p
            if(manifest.version!="0.1.0" ||
                manifest.capabilities!=setOf(SourceCapability.DISCOVER,SourceCapability.CATALOG,SourceCapability.PAGES) ||
                stableRulesFingerprint(p.rules)!=expectedFingerprint)return p
            val feed=discoveryFeeds(p.copy(active=true)).singleOrNull() ?: return p
            // The original sample had one fixed, same-origin public page, not a search API.
            val origin=p.host.toHttpUrlOrNull() ?: return p
            val address=feed.address.toHttpUrlOrNull() ?: return p
            if(origin.scheme!=address.scheme || origin.host!=address.host || origin.port!=address.port)return p
            val next=p.copy(rules=p.rules+mapOf(
                VERSION to "0.2.0", CAPABILITIES to "search,discover,catalog,pages",
                "httpUserAgent" to DESKTOP_UA,
                "sourceRemark" to "非官方公开首话验证；搜索仅筛选已有公开样本，不是全站搜索；不支持登录、会员或付费内容。",
                "ruleSearchUrl" to feed.address, "ruleSearchQueryMode" to "publicIndex",
                "ruleSearchList" to feed.list, "ruleSearchName" to feed.titleRule,
                "ruleSearchNoteUrl" to feed.detail, "ruleSearchCoverUrl" to feed.cover,
                "ruleSearchAuthor" to feed.author,
            ))
            return if(next.id==p.id && next.searchUsable && next.discoveryUsable && next.readUsable)next else p
        }
    }
}

/** Account access is separate from source parsing; no local credentials are persisted with rules. */
internal sealed interface SourceAccountStatus {
    data object Unsupported : SourceAccountStatus
    data object SignedOut : SourceAccountStatus
    data object SignedIn : SourceAccountStatus
}

/** A locked chapter is a normal typed state, never interpreted as a missing page to bypass. */
internal sealed interface SourcePageResult {
    data class Pages(val values: List<String>) : SourcePageResult
    data object AccountRequired : SourcePageResult
    data object Locked : SourcePageResult
}

internal class SourceAccessException(val state: SourcePageResult) : IllegalStateException(
    when (state) {
        SourcePageResult.AccountRequired -> "本话需要官方账号登录"
        SourcePageResult.Locked -> "此章节需官方授权，当前无法阅读"
        is SourcePageResult.Pages -> "没有可读图片"
    }
)

/** Internal backend seam for verified native adapters and offline fixture tests only. */
internal interface NativeSourceBackend {
    fun search(p: Provider, query: String, page: Int): List<Book>
    fun discover(p: Provider, feed: DiscoveryFeedRule): List<Book>
    fun discoverPage(p:Provider,feed:DiscoveryFeedRule,page:Int):List<Book> =
        if(page==1) discover(p,feed) else emptyList()
    fun catalog(p: Provider, b: Book): Pair<Book, List<Chapter>>
    fun pages(p: Provider, b: Book, c: Chapter): SourcePageResult
    fun accountStatus(p: Provider): SourceAccountStatus = SourceAccountStatus.Unsupported
}

/** All real HTTP goes through the existing restricted Network layer. There is no account backend
 * in v1: declaring "account" grants no privilege and cannot provide/reuse user credentials. */
private object LegacyNetworkBackend : NativeSourceBackend {
    override fun search(p: Provider, query: String, page: Int) = Network.search(p, query, page)
    override fun discover(p: Provider, feed: DiscoveryFeedRule) = Network.discover(p, feed)
    override fun discoverPage(p:Provider,feed:DiscoveryFeedRule,page:Int) = Network.discover(p,feed,page)
    override fun catalog(p: Provider, b: Book) = Network.catalog(p, b)
    override fun pages(p: Provider, b: Book, c: Chapter) = SourcePageResult.Pages(Network.pages(p, b, c))
}

internal class SourceDispatcher(private val backend: NativeSourceBackend) {
    private fun gate(p: Provider, cap: SourceCapability, allowDisabled: Boolean): Provider {
        require(p.active || allowDisabled) { "请先启用对应图源" }
        require(MistPluginManifest.permits(p, cap)) { "插件未声明 ${cap.wireName} 能力，或清单版本不支持" }
        return if (allowDisabled && !p.active) p.copy(active = true) else p
    }

    private fun identity(p: Provider, b: Book) {
        require(b.sid == p.id) { "漫画与图源不匹配" }
    }

    fun search(p: Provider, query: String, page: Int, allowDisabled: Boolean = false): List<Book> {
        val source = gate(p, SourceCapability.SEARCH, allowDisabled)
        require(page >= 1) { "页码无效" }
        return backend.search(source, query, page).onEach { identity(source, it) }
    }

    fun discover(p: Provider, feed: DiscoveryFeedRule, allowDisabled: Boolean = false, page:Int=1): List<Book> {
        val source = gate(p, SourceCapability.DISCOVER, allowDisabled)
        // Only feeds actually advertised by this source may be dispatched, not arbitrary endpoints.
        require(feed in discoveryFeeds(source)) { "该发现列表不属于当前图源" }
        require(discoveryPageAddress(source,feed,page)!=null) { "该栏目没有声明分页" }
        return backend.discoverPage(source, feed,page).onEach { identity(source, it) }
    }

    fun catalog(p: Provider, b: Book, allowDisabled: Boolean = false): Pair<Book, List<Chapter>> {
        val source = gate(p, SourceCapability.CATALOG, allowDisabled)
        identity(source, b)
        return backend.catalog(source, b).also { identity(source, it.first) }
    }

    fun accountStatus(p: Provider): SourceAccountStatus =
        if (!p.active || MistPluginManifest.ofProvider(p)?.capabilities?.contains(SourceCapability.ACCOUNT) != true)
            SourceAccountStatus.Unsupported else backend.accountStatus(p)

    fun read(p: Provider, b: Book, c: Chapter, allowDisabled: Boolean = false): SourcePageResult {
        val source = gate(p, SourceCapability.PAGES, allowDisabled)
        identity(source, b)
        return backend.pages(source, b, c)
    }

    fun pages(p: Provider, b: Book, c: Chapter, allowDisabled: Boolean = false): List<String> =
        when (val result = read(p, b, c, allowDisabled)) {
            is SourcePageResult.Pages -> result.values
            else -> throw SourceAccessException(result)
        }
}

/** Central native source entry point for both versioned plugins and existing sources. */
internal object SourceRouter {
    private val dispatcher = SourceDispatcher(LegacyNetworkBackend)

    fun capabilities(p: Provider): Set<SourceCapability> = buildSet {
        if (p.searchUsable) add(SourceCapability.SEARCH)
        if (p.discoveryUsable) add(SourceCapability.DISCOVER)
        if (p.catalogUsable) add(SourceCapability.CATALOG)
        if (p.readUsable) add(SourceCapability.PAGES)
        if (MistPluginManifest.ofProvider(p)?.capabilities?.contains(SourceCapability.ACCOUNT) == true)
            add(SourceCapability.ACCOUNT) // Reserved capability, status remains Unsupported in v1.
    }.filterTo(mutableSetOf()) { MistPluginManifest.permits(p, it) }

    fun search(p: Provider, query: String, page: Int, allowDisabled: Boolean = false) =
        dispatcher.search(p, query, page, allowDisabled)
    fun discover(p: Provider, feed: DiscoveryFeedRule, allowDisabled: Boolean = false,page:Int=1) =
        dispatcher.discover(p, feed, allowDisabled,page)
    fun catalog(p: Provider, b: Book, allowDisabled: Boolean = false) =
        dispatcher.catalog(p, b, allowDisabled)
    fun pages(p: Provider, b: Book, c: Chapter, allowDisabled: Boolean = false) =
        dispatcher.pages(p, b, c, allowDisabled)
    fun accountStatus(p: Provider) = dispatcher.accountStatus(p)
}
