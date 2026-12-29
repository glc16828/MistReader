package cn.mist.reader

import androidx.compose.runtime.*
import kotlinx.coroutines.*

private const val DISCOVERY_BATCH = 12
private const val DISCOVERY_VISIBLE_LIMIT = 72
private const val DISCOVERY_RESULT_LIMIT = 24
private const val DISCOVERY_WORKERS = 3
private const val DISCOVERY_TTL = 20 * 60 * 1000L
private const val DISCOVERY_ERROR_TTL = 2 * 60 * 1000L

internal data class DiscoveryTask(val provider: Provider, val rule: DiscoveryFeedRule?, val query:String?=null,val page:Int=1) {
    val id: String = rule?.id ?: stableRulesFingerprint(mapOf("fallback" to provider.id,"query" to query.orEmpty()))
    fun section() = DiscoverySection(id, provider.id, provider.name,
        rule?.title?.let(::cleanSectionTitle) ?: "搜索发现 · ${query ?: "漫画"}", rule?.kind ?: DiscoveryKind.Other, searchFallback = rule == null)
}

internal data class DiscoveryPlan(val tasks: List<DiscoveryTask>, val capableSources: Int, val totalSections: Int)

/** Only enabled, compatible sources are supplied by Library. Each source has a fair chance
 * to contribute before we fill another slot from the same source. Explicit recommended
 * sections come first, and any search fallback is labelled separately from site data. */
internal suspend fun buildDiscoveryPlan(enabled: List<Provider>): DiscoveryPlan {
    val sourceGroups=mutableListOf<List<DiscoveryTask>>()
    for(p in enabled) {
        currentCoroutineContext().ensureActive()
        if(!p.active) continue
        val rules=discoveryFeeds(p)
        if(rules.isNotEmpty()) sourceGroups+=rules.sortedBy { if(it.kind==DiscoveryKind.Recommendation) 0 else 1 }
            .map { DiscoveryTask(p,it) }
    }
    val explicitRec=sourceGroups.any { group->group.any { it.rule?.kind==DiscoveryKind.Recommendation } }
    val fallback=if(!explicitRec) enabled.filter { it.active }.take(3).map { DiscoveryTask(it,null) } else emptyList()
    val total=sourceGroups.sumOf { it.size } + fallback.size
    val plan=mutableListOf<DiscoveryTask>()
    val plannedIds=mutableSetOf<String>()
    fun add(task:DiscoveryTask):Boolean {
        if(plan.size>=DISCOVERY_VISIBLE_LIMIT || !plannedIds.add(task.id))return false
        plan+=task;return true
    }
    // Keep recommendations at the start, but reserve first-batch slots for real rank,
    // category, update and other entries. Hundreds of recommendation sources must not
    // crowd out every other type before the global cap is reached.
    fun reserve(kind:DiscoveryKind,limit:Int) {
        var count=0
        for(group in sourceGroups) {
            if(count>=limit)break
            val task=group.firstOrNull { it.rule?.kind==kind && it.id !in plannedIds } ?: continue
            if(add(task))count++
        }
        // If only one source exposes this type, its additional named sections can fill
        // the unused reserved slots without preventing other types from appearing.
        if(count<limit)for(group in sourceGroups)for(task in group) {
            if(count>=limit) break
            if(task.rule?.kind==kind && add(task))count++
        }
    }
    reserve(DiscoveryKind.Recommendation,4)
    for(task in fallback)add(task)
    reserve(DiscoveryKind.Ranking,3)
    reserve(DiscoveryKind.Category,3)
    reserve(DiscoveryKind.Updates,1)
    reserve(DiscoveryKind.Other,1)
    for(i in 0 until (sourceGroups.maxOfOrNull { it.size } ?: 0)) {
        for(group in sourceGroups) {
            if(plan.size>=DISCOVERY_VISIBLE_LIMIT)break
            group.getOrNull(i)?.let(::add)
        }
        if(plan.size>=DISCOVERY_VISIBLE_LIMIT)break
    }
    return DiscoveryPlan(plan,sourceGroups.size,total)
}


// The source tab is independent of Home: recommendation work only starts when Home is visible.
internal const val HOME_RECOMMENDATION_TARGET = 4
internal const val HOME_REQUEST_LIMIT = 16
internal const val HOME_EXPLICIT_LIMIT = 8
internal const val HOME_BOOK_LIMIT = 12
internal const val HOME_CACHE_ENTRIES = 12
internal const val HOME_CACHE_MAX_AGE = 48 * 60 * 60 * 1000L
private const val HOME_CACHE_FRESH = 30 * 60 * 1000L
private const val HOME_FAILURE_COOLDOWN = 3 * 60 * 1000L
private const val HOME_HARD_FAILURE_COOLDOWN = 30 * 60 * 1000L
private const val HOME_REFRESH_INTERVAL = 15 * 1000L
private const val HOME_REQUEST_TIMEOUT = 12 * 1000L

/** Return localized transport diagnostics without echoing raw server URLs, credentials or stack traces. */
internal fun sourceDiagnostic(message: String?): String {
    val text = message.orEmpty()
    val lower = text.lowercase()
    return when {
        "certificate" in lower || "certpath" in lower || "chain validation" in lower ||
            "sslhandshake" in lower || "pkix" in lower || "trust anchor" in lower || "hostname" in lower && "verified" in lower ->
            "HTTPS 证书验证失败"
        "timed out" in lower || "timeout" in lower -> "连接超时"
        "unable to resolve host" in lower || "unknownhost" in lower || "no address associated" in lower ->
            "域名无法解析"
        "http 403" in lower || "http 401" in lower -> "网站拒绝访问"
        "http 429" in lower -> "网站请求限流"
        "http 404" in lower || "http 410" in lower -> "网页不存在"
        Regex("http 5[0-9]{2}").containsMatchIn(lower) -> "网站服务异常"
        "stream was reset" in lower || "protocol_error" in lower || "connection reset" in lower ||
            "unexpected end" in lower || "broken pipe" in lower -> "网络连接中断"
        "failed to connect" in lower || "connection refused" in lower || "network is unreachable" in lower ->
            "网络不可达"
        // Locally generated rule messages are short CJK strings. Do not reflect arbitrary response
        // bodies or addresses in a diagnostic displayed in the management list.
        text.length in 1..120 && text.any { it in '一'..'鿿' } &&
            !text.contains("://") && !text.contains("www.") -> text
        else -> "请求或解析失败"
    }
}

/** Suppress explicitly marked adult sources/works from the default public-facing feed.
 * This is metadata filtering, not image classification or an age-rating guarantee. */
private val adultLabel=Regex("""(?i)18\s*\+|r[ -]?18|nsfw|hentai|adult[ -]?manga|成人|色情|污漫|色漫|限制级|限制級|十八禁|🔞|成人向""")
private fun normalizedMetadata(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
/** Source labels may include a purely decorative leading bullet. */
internal fun cleanSectionTitle(title:String):String =
    displayComicText(title).replace(Regex("^[○◯〇●◎◉•·]+\\s*"), "").trim()
private val unresolvedTemplate = Regex("""\{\{[^{}]{1,128}\}\}|%7b%7b[^?#]{1,256}%7d%7d""",RegexOption.IGNORE_CASE)
private fun hasUnresolvedTemplate(value:String)=unresolvedTemplate.containsMatchIn(value)
internal fun homeSafeSectionLabel(title:String):Boolean=
    cleanSectionTitle(title).isNotBlank() && !hasUnresolvedTemplate(title) &&
        !adultLabel.containsMatchIn(normalizedMetadata(title))
internal fun homeSafeSource(p:Provider):Boolean = !adultLabel.containsMatchIn(normalizedMetadata(
    listOf(p.name,p["bookSourceGroup"],p["bookSourceType"],p["sourceRemark"]).joinToString(" ")))
internal fun homeSafeBook(book:Book):Boolean = normalizedComicBook(book)?.let(::homeSafeNormalizedBook)==true
internal fun homeSafeNormalizedBook(book:Book):Boolean =
    book.url.isNotBlank() && book.sid.isNotBlank() && book.id !in setOf("s0","s1","s2") &&
        !adultLabel.containsMatchIn(normalizedMetadata(listOf(book.title,book.source,book.intro).joinToString(" ")))

internal data class HomeFeedBook(val key:String, val book:Book, val alternatives:List<Book>, val kind:DiscoveryKind, val searchFallback:Boolean=false, val localCatalog:Boolean=false)

/** Normalize visible labels, not request URLs or rule values. Do not guess missing
 * author, title or cover; preserve punctuation and meaningful title suffixes. */
internal fun displayComicText(raw:String):String {
    val decoded=if(raw.contains('&') || Regex("<[A-Za-z/][^>]*>").containsMatchIn(raw))
        org.jsoup.Jsoup.parseBodyFragment(raw).text() else raw
    return decoded.replace(Regex("[\\p{Cc}\\p{Cf}]+")," ").replace(Regex("[\\s\\u00A0]+")," ").trim()
}
private val navigationTitle=Regex("(?i)^(首页|上一页|下一页|上一话|下一话|更多|加载更多|查看更多|点击阅读|立即阅读|开始阅读|返回|最新章节|章节列表|目录|漫画列表|登录|注册|next|previous|home|more|第[0-9一二三四五六七八九十百零]+[话章回集])$")
internal fun normalizedComicBook(book:Book):Book? {
    val title=displayComicText(book.title)
    if(title.isBlank() || navigationTitle.matches(title) || hasUnresolvedTemplate(title) ||
        title.startsWith("http://",true) || title.startsWith("https://",true)) return null
    if(!book.local && book.pages==null && book.sid.isNotBlank() &&
        (hasUnresolvedTemplate(book.url) || absolute("",book.url).isBlank())) return null
    return canonicalOwnedBook(book).copy(title=title,author=displayComicText(book.author),intro=displayComicText(book.intro),
        cover=book.cover.takeUnless(::hasUnresolvedTemplate).orEmpty())
}
internal fun searchGroups(input:List<Book>):List<List<Book>> {
    val groups=linkedMapOf<String,MutableList<Book>>()
    val seen=mutableSetOf<Pair<String,String>>()
    for(raw in input) {
        val b=normalizedComicBook(raw) ?: continue
        val identity=b.sid to b.url.ifBlank{b.id}
        if(!seen.add(identity))continue
        val key=searchGroupKey(b)
        groups.getOrPut(key){mutableListOf()}.add(b)
    }
    return groups.values.map { books->books.sortedByDescending{it.cover.isNotBlank()} }
}
private fun canonicalWorkField(s:String)=normalizedMetadata(s).trim().replace(Regex("""\s+""")," ").lowercase(java.util.Locale.ROOT)
private fun exactWorkKey(book:Book):String? {
    val title=canonicalWorkField(book.title)
    val author=canonicalWorkField(book.author)
    return if(title.isNotBlank() && author.isNotBlank() && author !in setOf("未知","佚名","unknown","匿名","-","无","n/a"))
        stableRulesFingerprint(mapOf("title" to title,"author" to author)) else null
}
internal fun searchGroupKey(b:Book):String =
    exactWorkKey(b) ?: stableRulesFingerprint(mapOf("sid" to b.sid,"url" to b.url.ifBlank{b.id}))
private fun kindPriority(kind:DiscoveryKind)=when(kind){
    DiscoveryKind.Recommendation->0
    DiscoveryKind.Ranking->1
    DiscoveryKind.Updates->2
    else->3
}

/** Stable, conservative identity. Same URL is a duplicate; cross-source works merge
 * only when nonempty normalized title AND author agree. No fuzzy same-title matching. */
internal fun aggregateHomeBooks(sections:List<DiscoverySection>):List<HomeFeedBook>{
    data class Cluster(val key:String,val books:MutableList<Book>,var kind:DiscoveryKind,var searchFallback:Boolean,var localCatalog:Boolean)
    val byWork=mutableMapOf<String,Cluster>()
    val byUrl=mutableMapOf<Pair<String,String>,Cluster>()
    val ordered=mutableListOf<Cluster>()
    for(section in sections) {
        if(section.loading || section.error!=null || (section.searchFallback && !section.title.startsWith("搜索发现 · ")) || adultLabel.containsMatchIn(normalizedMetadata(section.title)))continue
        for(raw in section.books) {
            val book=normalizedComicBook(raw) ?: continue
            if(book.sid!=section.providerId || !homeSafeNormalizedBook(book))continue
            val urlKey=book.sid to book.url
            val workKey=exactWorkKey(book)
            val existing=byUrl[urlKey] ?: workKey?.let{byWork[it]}
            val group=existing ?: Cluster(workKey ?: stableRulesFingerprint(mapOf("sid" to book.sid,"url" to book.url)),
                mutableListOf(),section.kind,section.searchFallback,section.title=="最近浏览").also{ordered+=it}
            // Preserve the first real representative, prefer an actual cover if it was absent.
            val previous=group.books.indexOfFirst{it.sid==book.sid && it.url==book.url}
            if(previous<0)group.books+=book
            else if(group.books[previous].cover.isBlank()&&book.cover.isNotBlank())group.books[previous]=book
            byUrl[urlKey]=group
            workKey?.let{byWork.putIfAbsent(it,group)}
            val origin=if(section.title=="最近浏览")3 else if(section.searchFallback)2 else 0
            val previousOrigin=if(group.localCatalog)3 else if(group.searchFallback)2 else 0
            if(origin<previousOrigin || origin==previousOrigin && kindPriority(section.kind)<kindPriority(group.kind)){
                group.kind=section.kind
                group.searchFallback=section.searchFallback
                group.localCatalog=section.title=="最近浏览"
            }
        }
    }
    return ordered.mapNotNull{group->
        val primary=group.books.firstOrNull{it.cover.isNotBlank()} ?: group.books.firstOrNull() ?: return@mapNotNull null
        HomeFeedBook(group.key,primary,group.books.filter{it.sid!=primary.sid||it.url!=primary.url},group.kind,group.searchFallback,group.localCatalog)
    }
}

/** Prepared from an immutable, selected-source snapshot by the controller on
 * Dispatchers.Default. Composables only consume these stable rows while scrolling. */
internal data class HomePresentationRow(
    val section:DiscoverySection,
    val entries:List<HomeFeedBook>,
    val grid:List<List<HomeFeedBook>>,
)
internal data class HomePresentation(
    val sourceId:String="",
    val rows:List<HomePresentationRow> = emptyList(),
    val featured:List<HomeFeedBook> = emptyList(),
    val hero:Book?=null,
)
internal fun buildHomePresentation(sourceId:String,sections:List<DiscoverySection>,previousHero:Book?,
    previousRows:List<HomePresentationRow> = emptyList()):HomePresentation {
    val selected=sections.filter{it.providerId==sourceId&&!it.loading&&it.error==null&&!it.searchFallback}
    val previous=previousRows.associateBy{it.section.id}
    val rows=selected.mapNotNull{section->
        // Append-page or category refresh only rebuilds changed rows.
        previous[section.id]?.takeIf{it.section==section}?.let{return@mapNotNull it}
        val books=section.books.asSequence().mapNotNull(::normalizedComicBook)
            .filter{it.sid==sourceId&&homeSafeNormalizedBook(it)}.distinctBy{it.url}.toList()
        if(books.isEmpty())null else {
            val entries=books.map{b->HomeFeedBook(section.id+"|"+b.url,b,emptyList(),section.kind)}
            HomePresentationRow(section.copy(books=books),entries,entries.chunked(3))
        }
    }
    // Only five covers are displayed. Bound candidate clustering even when a
    // long-running session has loaded thousands of books in many other rails.
    val featureInput=rows.sortedBy{kindPriority(it.section.kind)}.mapNotNull{row->
        val books=row.section.books.asSequence().filter{it.cover.isNotBlank()}.take(20).toList()
        row.section.copy(books=books).takeIf{books.isNotEmpty()}
    }.take(8)
    val featureCandidates=aggregateHomeBooks(featureInput).filter{it.book.cover.isNotBlank()}.sortedBy{kindPriority(it.kind)}
    val hero=previousHero?.takeIf{old->rows.any{row->row.section.books.any{it.id==old.id&&it.cover==old.cover&&it.sid==sourceId}}}
        ?:featureCandidates.firstOrNull()?.book
    return HomePresentation(sourceId,rows,featureCandidates.take(5),hero)
}

/** No first-layout or short-rail fetch. A real scroll gesture must advance the
 * list before reaching the threshold; one request per gesture is handled in UI. */
internal fun homePageNearEnd(active:Boolean,first:Int,offset:Int,last:Int,count:Int):Boolean =
    active&&count>0&&last>=0&&last>=count-2&&(first>0||offset>0)

internal data class RecommendationCacheEntry(
    val fingerprint: String,
    val section: DiscoverySection,
)

/** Old 3.4 keyword-search snapshots are deliberately invalidated. */
internal fun decodeRecommendationCache(raw: String,bookLimit:Int=HOME_BOOK_LIMIT,entryLimit:Int=HOME_CACHE_ENTRIES): List<RecommendationCacheEntry> {
    if (raw.length > 800_000) return emptyList()
    return runCatching {
        val parsed = com.google.gson.Gson().fromJson(raw,
            Array<RecommendationCacheEntry>::class.java).orEmpty()
        parsed.filter { row ->
            runCatching { row.fingerprint.length == 64 && row.section.books.isNotEmpty() &&
                row.section.books.size <= bookLimit && row.section.providerId.isNotBlank() &&
                (!row.section.searchFallback || row.section.title.startsWith("搜索发现 · ")) && homeSafeSectionLabel(row.section.title) && row.section.kind in DiscoveryKind.entries }.getOrDefault(false)
        }.mapNotNull { row ->
            val books=row.section.books.mapNotNull(::normalizedComicBook).filter(::homeSafeNormalizedBook)
                .distinctBy { it.sid to it.url }
            val own=books.filter{it.sid==row.section.providerId}
            if(own.isEmpty())null else row.copy(section=row.section.copy(books=own,title=cleanSectionTitle(row.section.title)))
        }.take(entryLimit)
    }.getOrDefault(emptyList())
}

internal fun encodeRecommendationCache(entries: List<RecommendationCacheEntry>,bookLimit:Int=HOME_BOOK_LIMIT,entryLimit:Int=HOME_CACHE_ENTRIES): String {
    // Encode each row at most once. Previous implementation repeatedly encoded
    // the entire list while removing the last entry until the size limit fit.
    // Preserve prefix order and the same bound, without quadratic serialization.
    val gson=com.google.gson.Gson()
    val out=StringBuilder("[")
    var count=0
    for(row in entries.asSequence().filter{!it.section.searchFallback || it.section.title.startsWith("搜索发现 · ")}.take(entryLimit)){
        val books=row.section.books.asSequence().mapNotNull(::normalizedComicBook)
            .filter{homeSafeNormalizedBook(it)&&it.sid==row.section.providerId}
            .distinctBy{it.sid to it.url}.take(bookLimit).toList()
        if(books.isEmpty())continue
        val json=gson.toJson(row.copy(section=row.section.copy(books=books,title=cleanSectionTitle(row.section.title),loading=false,error=null)))
        if(out.length+json.length+(if(count>0)1 else 0)+1>800_000)break
        if(count>0)out.append(',')
        out.append(json)
        count++
    }
    return out.append(']').toString()
}

internal data class HomeRecommendationPlan(val explicit: List<DiscoveryTask>, val fallback: List<DiscoveryTask>, val search:List<DiscoveryTask> = emptyList())

/** Candidate tasks correspond to actual declared feed endpoints. The fallback is
 * explicitly provided browse/category data; never a fixed keyword or fake ranking. */
internal suspend fun buildHomeRecommendationPlan(
    enabled: List<Provider>, priority: Map<String,Int> = emptyMap(),
): HomeRecommendationPlan {
    val sorted = enabled.filter { it.active && it.readUsable && homeSafeSource(it) }.distinctBy { it.id }
        .sortedByDescending { priority[it.id] ?: 0 }
    val explicit=mutableListOf<DiscoveryTask>()
    val fallback=mutableListOf<DiscoveryTask>()
    val secondary=mutableListOf<DiscoveryTask>()
    for(provider in sorted) {
        currentCoroutineContext().ensureActive()
        val rules=discoveryFeeds(provider).filter{!adultLabel.containsMatchIn(normalizedMetadata(it.title))}
        val primary=rules.filter{kindPriority(it.kind)<3}.distinctBy{it.kind}.sortedBy{kindPriority(it.kind)}
        primary.forEach{explicit+=DiscoveryTask(provider,it)}
        val browse=rules.firstOrNull{kindPriority(it.kind)==3}
        browse?.let{fallback+=DiscoveryTask(provider,it)}
        // Rotate through independently configured feeds when the first of a kind fails.
        rules.filter{it !in primary && it!=browse}.forEach{secondary+=DiscoveryTask(provider,it)}
    }
    // A bounded, real search supplements a feed only if site sections yield too few works.
    // This is explicitly labeled 搜索发现, never a site's editorial or popularity data.
    val searches=sorted.filter{it.searchUsable}.map{DiscoveryTask(it,null,"漫画")}
    return HomeRecommendationPlan(explicit,fallback+secondary,searches)
}

internal data class HomeFeedDiagnostic(val title:String,val result:String,val updatedAt:Long)

/** All writes happen on the caller's Main scope. A cold start commits real
 * results as soon as each feed succeeds; warm refreshes keep existing rows stable. */
internal class DiscoveryController(
    private val scope: CoroutineScope,
    private val fetch: suspend (DiscoveryTask) -> List<Book>,
    private val now: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = 450L,
    private val readCache: () -> String = { "[]" },
    private val writeCache: (String) -> Unit = {},
    private val healthPriority: (String) -> Int = { 0 },
) {
    private var sourceSnapshot=emptyList<Provider>()
    private val fingerprints=mutableMapOf<String,String>()
    private val cache=linkedMapOf<String,RecommendationCacheEntry>()
    private val cooldown=mutableMapOf<String,Long>()
    // Least-recently-attempted rotation across refreshes, by feed capability (not entire source).
    private val lastAttempt=mutableMapOf<String,Long>()
    private var attemptSequence=0L
    private var cacheLoaded=false
    private var homeVisible=true
    private var needsLoad=true
    private var generation=0
    private var job:Job?=null
    private var lastRefresh:Long?=null
    private var retryTarget:String?=null
    private val diagnosticsByFeed=linkedMapOf<String,Pair<String,HomeFeedDiagnostic>>()
    var diagnostics by mutableStateOf<Map<String,List<HomeFeedDiagnostic>>>(emptyMap())
        private set

    private fun publishDiagnostics(){
        diagnostics=diagnosticsByFeed.values.groupBy({it.first},{it.second})
    }
    private fun diagnostic(task:DiscoveryTask,result:String){
        diagnosticsByFeed[task.id]=task.provider.id to HomeFeedDiagnostic(task.section().title,result,now())
        publishDiagnostics()
    }
    var sections by mutableStateOf<List<DiscoverySection>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var capableSources by mutableIntStateOf(0)
        private set
    var status by mutableStateOf("请先导入并启用图源。")
        private set
    val hasMore:Boolean get()=false

    private fun valid(row:RecommendationCacheEntry, clock:Long):Boolean =
        fingerprints[row.section.providerId]==row.fingerprint &&
            clock>=row.section.updatedAt && clock-row.section.updatedAt<=HOME_CACHE_MAX_AGE &&
            (!row.section.searchFallback || row.section.title.startsWith("搜索发现 · ")) && row.section.books.any(::homeSafeBook) &&
            !adultLabel.containsMatchIn(normalizedMetadata(row.section.title))

    private fun persist() {
        runCatching { writeCache(encodeRecommendationCache(cache.values.toList())) }
    }

    private fun publish() {
        cache.entries.removeAll { !valid(it.value,now()) }
        // Linked insertion order is retained across successful refreshes and restarts.
        // Never sort cards by the request that happened to finish last.
        sections=cache.values.map { it.section.copy(books=it.section.books.filter(::homeSafeBook),loading=false,error=null) }
        status = when {
            sourceSnapshot.isEmpty() -> "请先导入并启用图源。"
            sections.isEmpty() && loading -> "正在寻找可用图源…"
            sections.isEmpty() -> "暂无可展示的图源推荐，试试搜索或浏览图源。"
            loading -> "正在后台更新…"
            else -> ""
        }
    }

    fun sourcesChanged(providers:List<Provider>) {
        val enabled=providers.filter { it.active && it.readUsable && homeSafeSource(it) }.distinctBy { it.id }
        if(enabled==sourceSnapshot && cacheLoaded)return
        if(!homeVisible && loading){generation++;job?.cancel();retryTarget=null;loading=false}
        val previous=sourceSnapshot.associateBy { it.id }
        val current=enabled.associateBy { it.id }
        fingerprints.keys.retainAll(current.keys)
        for(p in enabled) if(previous[p.id]?.rules != p.rules)
            fingerprints[p.id]=effectiveSourceFingerprint(p.rules)
        sourceSnapshot=enabled
        if(!cacheLoaded){
            cacheLoaded=true
            for(row in decodeRecommendationCache(runCatching(readCache).getOrDefault("[]"))) {
                if(valid(row,now())) cache[row.section.id]=row
            }
        }
        cache.entries.removeAll{!valid(it.value,now())}
        cooldown.clear()
        lastAttempt.clear()
        diagnosticsByFeed.entries.removeAll { (_,entry)-> previous[entry.first]?.rules!=current[entry.first]?.rules || entry.first !in current }
        publishDiagnostics()
        persist()
        needsLoad=true
        publish()
        if(homeVisible) restart(force=false,debounce=true)
    }

    fun setHomeVisible(visible:Boolean) {
        if(homeVisible==visible)return
        homeVisible=visible
        if(!visible) {
            if(loading)needsLoad=true
            generation++
            job?.cancel()
            retryTarget=null
            loading=false
            publish()
            persist()
        } else if(retryTarget==null && (needsLoad || sections.any{now()-it.updatedAt>=HOME_CACHE_FRESH} ||
            (sections.isEmpty() && sourceSnapshot.isNotEmpty()))) {
            restart(force=false,debounce=true)
        }
    }

    fun refresh() {
        if(!homeVisible || sourceSnapshot.isEmpty() || loading) return
        val clock=now()
        val last=lastRefresh
        if(last!=null && clock>=last && clock-last<HOME_REFRESH_INTERVAL) return
        lastRefresh=clock
        restart(force=true,debounce=false)
    }

    /** Explicit source-management action can run while the Home tab is hidden. */
    fun retry(providerId:String){
        if(sourceSnapshot.none{it.id==providerId}) return
        restart(force=true,debounce=false,providerId=providerId)
    }

    fun loadMore() = Unit

    private fun restart(force:Boolean,debounce:Boolean,providerId:String?=null) {
        val gen=++generation
        job?.cancel()
        retryTarget=providerId
        if(sourceSnapshot.isEmpty()){
            cache.clear();loading=false;capableSources=0;publish();persist();return
        }
        loading=true
        needsLoad=providerId!=null
        publish()
        val input=sourceSnapshot.filter{providerId==null || it.id==providerId}
        val priority=input.associate { p ->
            p.id to (if(cache.values.any { it.section.providerId==p.id }) 100 else 0) + healthPriority(p.id)
        }
        job=scope.launch {
            try {
                if(debounce && debounceMs>0)delay(debounceMs)
                val plan=withContext(Dispatchers.Default){buildHomeRecommendationPlan(input,priority)}
                ensureActive()
                if(gen!=generation)return@launch
                if(providerId==null) capableSources=(plan.explicit+plan.fallback+plan.search).map{it.provider.id}.distinct().size
                val plannedIds=(plan.explicit+plan.fallback).map{it.provider.id}.toSet()
                input.filter { it.id !in plannedIds }.forEach { p->
                    diagnosticsByFeed["none:${p.id}"]=p.id to HomeFeedDiagnostic("推荐栏目","该图源未提供可用独立推荐或浏览规则",now())
                }
                publishDiagnostics()
                load(plan,force,gen,providerId!=null)
            } catch(e:CancellationException){throw e}
            catch(_:Exception){ /* retain last successful data */ }
            finally {
                if(gen==generation){
                    retryTarget=null
                    loading=false;publish();persist()
                    if(providerId!=null && homeVisible && needsLoad) restart(force=false,debounce=true)
                }
            }
        }
    }

    private suspend fun load(plan:HomeRecommendationPlan,force:Boolean,gen:Int,targeted:Boolean) {
        var budget=HOME_REQUEST_LIMIT
        val all=plan.explicit+plan.fallback+plan.search
        val ids=all.map{it.id}.toSet()
        if(!targeted){ cooldown.keys.retainAll(ids);lastAttempt.keys.retainAll(ids) }
        val cold=cache.isEmpty()
        val originalOrder=cache.keys.toList()
        val attemptOrder=mutableListOf<String>()
        fun store(task:DiscoveryTask,books:List<Book>) {
            if(gen!=generation)return
            val fingerprint=fingerprints[task.provider.id] ?: return
            cache[task.id]=RecommendationCacheEntry(fingerprint,task.section().copy(books=books,updatedAt=now()))
            cooldown.remove(task.id)
            // Keep old rows and request-plan ordering, never order by response timing.
            val ordered=(originalOrder+attemptOrder).distinct().mapNotNull{cache[it]}
            cache.clear()
            ordered.forEach{cache[it.section.id]=it}
            val keep=cache.values.sortedByDescending{it.section.updatedAt}.take(HOME_CACHE_ENTRIES).map{it.section.id}.toSet()
            cache.keys.retainAll(keep)
            // Persist each success before a navigation cancellation can discard it.
            if(cold)publish()
            persist()
        }
        fun fresh(task:DiscoveryTask):Boolean {
            val cached=cache[task.id] ?: return false
            return valid(cached,now()) && now()-cached.section.updatedAt<HOME_CACHE_FRESH
        }
        fun eligible(task:DiscoveryTask):Boolean =
            force || ((cooldown[task.id]?.let{now()<it}!=true) && !fresh(task))
        suspend fun phase(tasks:List<DiscoveryTask>,limit:Int) {
            val pending=tasks.filter(::eligible).sortedBy{lastAttempt[it.id] ?: -1L}.toMutableList()
            var remaining=minOf(budget,limit)
            while(pending.isNotEmpty() && remaining>0) {
                currentCoroutineContext().ensureActive()
                val batch=pending.distinctBy{it.provider.id}.take(minOf(DISCOVERY_WORKERS,remaining))
                pending.removeAll(batch.toSet())
                remaining-=batch.size;budget-=batch.size
                for(task in batch){lastAttempt[task.id]=++attemptSequence;attemptOrder+=task.id}
                coroutineScope{
                    batch.map{task->async{
                        try {
                            val response=withTimeoutOrNull(HOME_REQUEST_TIMEOUT){fetch(task)}
                                ?: throw java.io.IOException("Read timed out")
                            ensureActive()
                            if(gen!=generation)return@async
                            val already=if(task.query!=null)cache.values.filter{!it.section.searchFallback}
                                .flatMap{it.section.books}.map{it.sid to it.url}.toSet() else emptySet()
                            val books=response.mapNotNull(::normalizedComicBook).filter{it.sid==task.provider.id&&homeSafeBook(it)}
                                .filter{(it.sid to it.url) !in already}.distinctBy{it.sid to it.url}.take(HOME_BOOK_LIMIT)
                            if(books.isNotEmpty()){
                                store(task,books)
                                diagnostic(task,"成功 · ${books.size} 部漫画")
                            }else{
                                diagnostic(task,if(response.isEmpty())"网站返回空栏目；请检查解析规则" else if(task.query!=null && already.isNotEmpty())"未找到新增的可展示漫画" else "没有符合展示条件的漫画")
                                cooldown[task.id]=now()+HOME_FAILURE_COOLDOWN
                            }
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){
                            if(gen==generation){
                                val message=sourceDiagnostic(e.message)
                                diagnostic(task,message)
                                val hard=message=="HTTPS 证书验证失败" || message=="网站拒绝访问"
                                cooldown[task.id]=now()+if(hard)HOME_HARD_FAILURE_COOLDOWN else HOME_FAILURE_COOLDOWN
                            }
                        }
                    }}.awaitAll()
                }
                if(cold && !targeted && aggregateHomeBooks(cache.values.map{it.section}).size>=12)return
            }
        }
        val nativeFeedBudget=if(plan.search.isNotEmpty()) (budget-4).coerceAtLeast(1) else budget
        phase(plan.explicit,if(plan.fallback.isEmpty())nativeFeedBudget else minOf(HOME_EXPLICIT_LIMIT,nativeFeedBudget))
        if(targeted || aggregateHomeBooks(cache.values.map{it.section}).count{!it.searchFallback}<12)
            phase(plan.fallback,(budget-if(plan.search.isNotEmpty())4 else 0).coerceAtLeast(0))
        if(targeted || aggregateHomeBooks(cache.values.map{it.section}).count{!it.searchFallback}<12)
            phase(plan.search,minOf(budget,4))
    }
}

