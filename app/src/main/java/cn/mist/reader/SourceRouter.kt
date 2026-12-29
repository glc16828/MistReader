package cn.mist.reader

internal enum class SourceCapability { SEARCH, DISCOVER, CATALOG, PAGES }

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
}

/** All native requests go through the restricted Network layer. No account backend. */
private object LegacyNetworkBackend : NativeSourceBackend {
    override fun search(p: Provider, query: String, page: Int) = Network.search(p, query, page)
    override fun discover(p: Provider, feed: DiscoveryFeedRule) = Network.discover(p, feed)
    override fun discoverPage(p:Provider,feed:DiscoveryFeedRule,page:Int) = Network.discover(p,feed,page)
    override fun catalog(p: Provider, b: Book) = Network.catalog(p, b)
    override fun pages(p: Provider, b: Book, c: Chapter) = SourcePageResult.Pages(Network.pages(p, b, c))
}

internal class SourceDispatcher(private val backend: NativeSourceBackend) {
    private fun gate(p: Provider, allowDisabled: Boolean): Provider {
        require(p.active || allowDisabled) { "请先启用对应图源" }
        require(!isRetiredPlugin(p)) { "旧格式已停用；仅支持原生声明式规则" }
        return if (allowDisabled && !p.active) p.copy(active = true) else p
    }

    private fun identity(p: Provider, b: Book) {
        require(b.sid == p.id) { "漫画与图源不匹配" }
    }

    fun search(p: Provider, query: String, page: Int, allowDisabled: Boolean = false): List<Book> {
        val source = gate(p, allowDisabled)
        require(page >= 1) { "页码无效" }
        return backend.search(source, query, page).onEach { identity(source, it) }
    }

    fun discover(p: Provider, feed: DiscoveryFeedRule, allowDisabled: Boolean = false, page:Int=1): List<Book> {
        val source = gate(p, allowDisabled)
        // Only feeds actually advertised by this source may be dispatched, not arbitrary endpoints.
        require(feed in discoveryFeeds(source)) { "该发现列表不属于当前图源" }
        require(discoveryCanRequestPage(source,feed,page)) { "该栏目没有声明分页" }
        return backend.discoverPage(source, feed,page).onEach { identity(source, it) }
    }

    fun catalog(p: Provider, b: Book, allowDisabled: Boolean = false): Pair<Book, List<Chapter>> {
        val source = gate(p, allowDisabled)
        identity(source, b)
        return backend.catalog(source, b).also { identity(source, it.first) }
    }


    fun read(p: Provider, b: Book, c: Chapter, allowDisabled: Boolean = false): SourcePageResult {
        val source = gate(p, allowDisabled)
        identity(source, b)
        return backend.pages(source, b, c)
    }

    fun pages(p: Provider, b: Book, c: Chapter, allowDisabled: Boolean = false): List<String> =
        when (val result = read(p, b, c, allowDisabled)) {
            is SourcePageResult.Pages -> result.values
            else -> throw SourceAccessException(result)
        }
}

/** Central native source entry point. */
internal object SourceRouter {
    private val dispatcher = SourceDispatcher(LegacyNetworkBackend)

    fun capabilities(p: Provider): Set<SourceCapability> = buildSet {
        if (p.searchUsable) add(SourceCapability.SEARCH)
        if (p.discoveryUsable) add(SourceCapability.DISCOVER)
        if (p.catalogUsable) add(SourceCapability.CATALOG)
        if (p.readUsable) add(SourceCapability.PAGES)
    }.takeUnless { isRetiredPlugin(p) }.orEmpty()

    fun search(p: Provider, query: String, page: Int, allowDisabled: Boolean = false) =
        dispatcher.search(p, query, page, allowDisabled)
    fun searchPage(p:Provider,query:String,page:Int):SearchPageResult {
        require(p.active && !isRetiredPlugin(p)){"请先启用对应图源"}
        return Network.searchPage(p,query,page).also{result->require(result.books.all{it.sid==p.id}){"漫画与图源不匹配"}}
    }
    fun discover(p: Provider, feed: DiscoveryFeedRule, allowDisabled: Boolean = false,page:Int=1) =
        dispatcher.discover(p, feed, allowDisabled,page)
    fun catalog(p: Provider, b: Book, allowDisabled: Boolean = false) =
        dispatcher.catalog(p, b, allowDisabled)
    fun pages(p: Provider, b: Book, c: Chapter, allowDisabled: Boolean = false) =
        dispatcher.pages(p, b, c, allowDisabled)
}
